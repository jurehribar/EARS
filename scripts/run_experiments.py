#!/usr/bin/env python3
"""Run the MDE / baseline E/E experiments, one by one or several at once (--parallel N).

Specification: "navodila_za_skripto.md" (IRD 2 folder).

For every selected experiment the script
  1. writes its own config.properties into the experiment folder,
  2. runs the matching Gradle run-and-analyze task with -PconfigFile=<that config>,
  3. runs gnuplot for every *.plt file (in the folder of the .plt file),
  4. gzips the history CSVs and the analysis .dat files and deletes the originals
     once each archive has been verified,
  5. writes DONE into the experiment folder and a line into done.csv.

Without --parallel the experiments run one by one through Gradle (step 2 above).
With --parallel N the project is compiled once, Gradle only prints the java commands of each
experiment (task printEECommands), and N experiments run at the same time as plain java processes
with -Xmx from --memory (default 3g). The peak memory of each java process goes into run.log.
While experiments run, the computer is kept awake (macOS: caffeinate, Windows:
SetThreadExecutionState); use --allow-sleep to turn this off.
With --jar EARS.jar the script needs neither Gradle nor the repository: it builds the same java
commands itself (see jar_commands) and runs them from the jar (one at a time, or N with --parallel).
For a computer without the repository, copy one folder with the jar, this script, experiments.csv
and config.properties (see navodila_skripta.md).
Ctrl+C stops all running experiments; they have no DONE and start again from scratch next time.
Finished experiments (DONE present) are skipped.
Only the Python 3 standard library is used; works on macOS, Linux and Windows.

Examples
  python scripts/run_experiments.py                    # list experiments and their status
  python scripts/run_experiments.py --ids M1-M12,P3    # run selected experiments
  python scripts/run_experiments.py --next 10          # run the next 10 unfinished experiments
  python scripts/run_experiments.py --next 5 --problem Ackley --algorithm MDE
  python scripts/run_experiments.py --ids M1-M60 --parallel 3            # 3 at once
  python scripts/run_experiments.py --ids M1-M60 --parallel 3 --memory 4g
  python run_experiments.py --jar EARS.jar --ids M61-M80 --parallel 5    # without Gradle
"""

import argparse
import concurrent.futures
import contextlib
import csv
import datetime
import gzip
import hashlib
import itertools
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

# ---------------------------------------------------------------------------
# Experiment parameters (from "Navodila za eksperiment.md")
# ---------------------------------------------------------------------------
PROBLEMS = ["Ackley", "Griewank", "Rastrigin", "F03", "F10", "F20"]
ELITE_SIZES = [1, 5]                       # k
LS_FREQUENCIES = [1, 10]                   # q
LS_STEPS = [10, 20]                        # number of local-search steps
LS_START_FE = [0, 10000, 20000]            # local-search delay (FEs)
BASELINES = [                              # (name in Excel, Gradle task, analysis subfolder)
    ("DE/rand/1/bin", "runAndAnalyzeDeEEExperiment", "DE-rand-1-binOldNew"),
    ("JADE", "runAndAnalyzeJadeEEExperiment", "JADEOldNew"),
    ("L-SHADE", "runAndAnalyzeLshadeEEExperiment", "LSHADEOldNew"),
    ("jDElscop", "runAndAnalyzeJDElscopEEExperiment", "jDElscopOldNew"),
]
COMMON = {
    "mde.strategy": "rand",                # DE/rand/1/bin only
    "mde.dimension": "30",
    "mde.population": "50",
    "mde.evaluations": "250000",
    "mde.run": "all",                      # 10 independent runs
    "mde.F": "0.5",
    "mde.CR": "0.9",
}
MDE_TASK = "runAndAnalyzeMdeEEExperiment"

DEFAULT_ROOTS = {"Windows": "C:/dev/TestEARS", "Darwin": "/Users/jurehribar/Dev/TestEARS"}

SCRIPT_DIR = Path(__file__).resolve().parent
EARS_DIR = SCRIPT_DIR.parent


def base_config_file():
    """EARS/config.properties in the repository, or config.properties next to this script (--jar package)."""
    for candidate in (EARS_DIR / "config.properties", SCRIPT_DIR / "config.properties"):
        if candidate.exists():
            return candidate
    raise SystemExit(f"config.properties not found in {EARS_DIR} or {SCRIPT_DIR}")
EXPERIMENTS_CSV = SCRIPT_DIR / "experiments.csv"
CSV_FIELDS = ["id", "algorithm", "problem", "k", "q", "steps", "start_fe", "task", "name"]
FREE_GB_PER_EXPERIMENT = 3                 # disk space warning threshold per running experiment

# Shared state for --parallel: console output, done.csv, the Gradle calls and the running processes.
PRINT_LOCK = threading.Lock()
DONE_CSV_LOCK = threading.Lock()
GRADLE_LOCK = threading.Lock()
PROCESSES_LOCK = threading.Lock()
PROCESSES = set()
STOP = threading.Event()                   # set by Ctrl+C: no new steps, running processes are killed


def say(message):
    with PRINT_LOCK:
        print(message, flush=True)


class Interrupted(Exception):
    pass


# ---------------------------------------------------------------------------
# Experiment list
# ---------------------------------------------------------------------------
def generate_experiments():
    """All combinations, numbered in the same order as the Excel tracker.

    M<n> = sheet "MDE", row #n; P<n> = sheet "Primerjalni", row #n.
    """
    rows = []
    for n, (problem, k, q, steps, start) in enumerate(
            itertools.product(PROBLEMS, ELITE_SIZES, LS_FREQUENCIES, LS_STEPS, LS_START_FE), 1):
        rows.append({
            "id": f"M{n}", "algorithm": "MDE", "problem": problem, "k": k, "q": q,
            "steps": steps, "start_fe": start, "task": MDE_TASK,
            "name": f"M{n:03d}_MDE_{problem}_k{k}_q{q}_steps{steps}_start{start}",
        })
    for n, (problem, (alg, task, _)) in enumerate(itertools.product(PROBLEMS, BASELINES), 1):
        short = alg.split("/")[0].replace("-", "")
        rows.append({
            "id": f"P{n}", "algorithm": alg, "problem": problem, "k": "", "q": "",
            "steps": "", "start_fe": "", "task": task,
            "name": f"P{n:02d}_{short}_{problem}",
        })
    return rows


def load_experiments():
    """Read experiments.csv; create it once if it does not exist yet."""
    if not EXPERIMENTS_CSV.exists():
        with EXPERIMENTS_CSV.open("w", newline="", encoding="utf-8") as f:
            writer = csv.DictWriter(f, fieldnames=CSV_FIELDS)
            writer.writeheader()
            writer.writerows(generate_experiments())
        print(f"Created {EXPERIMENTS_CSV}")
    with EXPERIMENTS_CSV.open(newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def parse_ids(spec, experiments):
    """'M1-M12,P3' -> list of ids in experiments.csv order."""
    wanted = set()
    for part in spec.split(","):
        part = part.strip().upper()
        if not part:
            continue
        if "-" in part:
            a, b = part.split("-", 1)
            if a[0] != b[0]:
                raise SystemExit(f"Range {part}: both ends must have the same prefix (M or P)")
            for n in range(int(a[1:]), int(b[1:]) + 1):
                wanted.add(f"{a[0]}{n}")
        else:
            wanted.add(part)
    known = {e["id"] for e in experiments}
    unknown = sorted(wanted - known)
    if unknown:
        raise SystemExit(f"Unknown experiment ids: {', '.join(unknown)}")
    return [e for e in experiments if e["id"] in wanted]


# ---------------------------------------------------------------------------
# One experiment
# ---------------------------------------------------------------------------
def write_config(exp, exp_dir, evaluations_override):
    """Copy EARS/config.properties with this experiment's values replaced."""
    values = dict(COMMON)
    values["mde.problem"] = exp["problem"]
    values["mde.historyDir"] = (exp_dir / "History").as_posix()   # forward slashes: safe in .properties
    values["mde.analysisDir"] = (exp_dir / "Analysis").as_posix()
    if exp["algorithm"] == "MDE":
        values["mde.eliteSize"] = exp["k"]
        values["mde.localSearchFrequency"] = exp["q"]
        values["mde.localSearchSteps"] = exp["steps"]
        values["mde.localSearchStartFE"] = exp["start_fe"]
    if evaluations_override:
        values["mde.evaluations"] = str(evaluations_override)

    lines, seen = [], set()
    for line in base_config_file().read_text(encoding="utf-8").splitlines():
        key = line.split("=", 1)[0].strip()
        if "=" in line and not line.lstrip().startswith("#") and key in values:
            lines.append(f"{key}={values[key]}")
            seen.add(key)
        else:
            lines.append(line)
    missing = [k for k in values if k not in seen]
    if missing:
        lines.append("")
        lines.append(f"# Added by run_experiments.py for {exp['id']}")
        lines += [f"{k}={values[k]}" for k in missing]
    header = [f"# Generated by run_experiments.py for {exp['id']} ({exp['name']})",
              f"# {datetime.datetime.now().isoformat(timespec='seconds')} on {platform.node()}", ""]
    config = exp_dir / "config.properties"
    config.write_text("\n".join(header + lines) + "\n", encoding="utf-8")
    return config


def run_logged(cmd, cwd, log):
    """Run cmd with output into log. Returns (exit code, peak memory in bytes or None)."""
    if STOP.is_set():
        raise Interrupted()
    log.write(f"\n$ {' '.join(str(c) for c in cmd)}   (in {cwd})\n")
    log.flush()
    proc = subprocess.Popen([str(c) for c in cmd], cwd=str(cwd), stdout=log, stderr=subprocess.STDOUT)
    with PROCESSES_LOCK:
        PROCESSES.add(proc)
    try:
        rc, peak = wait_with_peak_memory(proc)
    finally:
        with PROCESSES_LOCK:
            PROCESSES.discard(proc)
    if STOP.is_set():
        raise Interrupted()
    return rc, peak


def wait_with_peak_memory(proc):
    """Wait for proc; also return its peak resident memory in bytes (None if unknown)."""
    if hasattr(os, "wait4"):  # macOS, Linux
        while True:
            try:
                _, status, usage = os.wait4(proc.pid, 0)
                break
            except InterruptedError:
                continue
            except ChildProcessError:  # already reaped
                return proc.wait(), None
        proc.returncode = os.waitstatus_to_exitcode(status)
        scale = 1 if platform.system() == "Darwin" else 1024  # ru_maxrss: bytes on macOS, KiB on Linux
        return proc.returncode, usage.ru_maxrss * scale
    rc = proc.wait()
    return rc, windows_peak_memory(proc)


def windows_peak_memory(proc):
    try:
        import ctypes
        from ctypes import wintypes

        class Counters(ctypes.Structure):
            _fields_ = [("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD),
                        ("PeakWorkingSetSize", ctypes.c_size_t), ("WorkingSetSize", ctypes.c_size_t),
                        ("QuotaPeakPagedPoolUsage", ctypes.c_size_t), ("QuotaPagedPoolUsage", ctypes.c_size_t),
                        ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
                        ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                        ("PagefileUsage", ctypes.c_size_t), ("PeakPagefileUsage", ctypes.c_size_t)]

        counters = Counters()
        counters.cb = ctypes.sizeof(Counters)
        get_info = ctypes.windll.kernel32.K32GetProcessMemoryInfo
        get_info.argtypes = [wintypes.HANDLE, ctypes.POINTER(Counters), wintypes.DWORD]
        if get_info(int(proc._handle), ctypes.byref(counters), counters.cb):
            return counters.PeakWorkingSetSize
    except Exception:  # noqa: BLE001 - memory report is optional
        pass
    return None


def gb(n):
    return "?" if n is None else f"{n / 1e9:.2f} GB"


def stop_all_processes():
    STOP.set()
    with PROCESSES_LOCK:
        procs = list(PROCESSES)
    for p in procs:
        with contextlib.suppress(Exception):
            p.terminate()
    deadline = time.time() + 10
    for p in procs:
        with contextlib.suppress(Exception):
            p.wait(timeout=max(0.1, deadline - time.time()))
        if p.poll() is None:
            with contextlib.suppress(Exception):
                p.kill()


@contextlib.contextmanager
def keep_awake(enabled):
    """Keep the computer from sleeping while experiments run (the display may still turn off)."""
    if not enabled:
        yield
        return
    system = platform.system()
    if system == "Darwin" and shutil.which("caffeinate"):
        # -i: no idle sleep; -w: caffeinate also ends by itself if this script dies.
        proc = subprocess.Popen(["caffeinate", "-i", "-w", str(os.getpid())])
        try:
            yield
        finally:
            proc.terminate()
    elif system == "Windows":
        import ctypes
        es_continuous, es_system_required = 0x80000000, 0x00000001
        ctypes.windll.kernel32.SetThreadExecutionState(es_continuous | es_system_required)
        try:
            yield
        finally:
            ctypes.windll.kernel32.SetThreadExecutionState(es_continuous)
    else:
        yield


def run_gnuplot(analysis_dir, log):
    plts = sorted(analysis_dir.rglob("*.plt"))
    for plt in plts:
        if run_logged(["gnuplot", plt.name], plt.parent, log)[0] != 0:
            raise RuntimeError(f"gnuplot failed for {plt}")
    return len(plts)


def sha256_of(path, opener=open):
    h = hashlib.sha256()
    with opener(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def gzip_and_verify(path):
    """Write path.gz, check it decompresses to identical bytes, then delete path."""
    gz = path.with_name(path.name + ".gz")
    with path.open("rb") as src, gzip.open(gz, "wb", compresslevel=6) as dst:
        shutil.copyfileobj(src, dst, 1 << 20)
    if sha256_of(path) != sha256_of(gz, gzip.open):
        gz.unlink()
        raise RuntimeError(f"Verification of {gz} failed; original kept")
    path.unlink()


def compress_outputs(exp_dir):
    files = sorted((exp_dir / "History").glob("*.csv")) + sorted((exp_dir / "Analysis").rglob("*.dat"))
    for f in files:
        if STOP.is_set():
            raise Interrupted()
        gzip_and_verify(f)
    return len(files)


def java_commands(exp, config, exp_dir, gradlew, memory, log):
    """Ask Gradle for the java commands of this experiment and write one @argfile per command."""
    with GRADLE_LOCK:  # one Gradle at a time; -x classes: compiled once in main(), never again
        cmd = [gradlew, "-q", "--console=plain", "printEECommands", "-x", "classes",
               f"-PeeTask={exp['task']}", f"-PconfigFile={config}"]
        log.write(f"\n$ {' '.join(str(c) for c in cmd)}   (in {EARS_DIR})\n")
        log.flush()
        out = subprocess.run([str(c) for c in cmd], cwd=str(EARS_DIR), capture_output=True, text=True)
    lines = [ln for ln in out.stdout.splitlines() if ln.startswith("EE_COMMANDS ")]
    if out.returncode != 0 or not lines:
        log.write(out.stdout + out.stderr)
        raise RuntimeError(f"printEECommands failed (exit code {out.returncode})")
    spec = json.loads(lines[-1][len("EE_COMMANDS "):])
    classpath = os.pathsep.join(Path(p).as_posix() for p in spec["classpath"])
    commands = [(c["mainClass"], c["jvmArgs"], c["args"]) for c in spec["commands"]]
    java = spec["commands"][0]["java"]
    return write_argfiles(exp_dir, memory, classpath, commands, java)


# Without Gradle (--jar): the same java commands as the tasks in build.gradle, built from the
# experiment's config.properties. Keep in step with build.gradle (defaults included); the commands can
# be compared with Gradle's: gradlew -q printEECommands -PeeTask=<task> -PconfigFile=<config>.
RUNNER = "org.um.feri.ears.experiment.ee.EEExperimentRunner"
ANALYZER = "org.um.feri.ears.experiment.ee.EEAnalysisRunner"
BASELINE_LABELS = {
    "runAndAnalyzeJadeEEExperiment": "JADEOldNew",
    "runAndAnalyzeLshadeEEExperiment": "LSHADEOldNew",
    "runAndAnalyzeJDElscopEEExperiment": "jDElscopOldNew",
}


def read_properties(path):
    props = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith(("#", "!")) and "=" in line:
            key, value = line.split("=", 1)
            props[key.strip()] = value.strip()
    return props


def jar_commands(task, config):
    """[(main class, args), ...] for one runAndAnalyze task, as build.gradle would run them."""
    p = read_properties(config)

    def get(key, default):
        return p.get(key, default).strip()

    strategy = get("mde.strategy", "rand")
    if strategy.lower() in ("best", "mde-best-1-bin"):
        mde, de = "MDE-best-1-bin", "DE-best-1-binOldNew"
    elif strategy.lower() in ("rand", "mde-rand-1-bin"):
        mde, de = "MDE-rand-1-bin", "DE-rand-1-binOldNew"
    else:
        raise RuntimeError(f"Unsupported mde.strategy '{strategy}'. Use rand or best.")
    history = get("mde.historyDir", "History/MDE")
    analysis = get("mde.analysisDir", "EEAnalysis/MDE")
    problem = get("mde.problem", "Rastrigin")
    dimension = get("mde.dimension", "10")
    population = get("mde.population", "30")
    evaluations = get("mde.evaluations", "20000")
    run = get("mde.run", "all")
    elite = get("mde.eliteSize", "1")
    frequency = get("mde.localSearchFrequency", "1")
    start_fe = get("mde.localSearchStartFE", "0")
    steps = get("mde.localSearchSteps", "10")
    f, cr = get("mde.F", "0.5"), get("mde.CR", "0.9")
    if run.lower() != "all":
        raise RuntimeError(f"{task} requires mde.run=all")

    common = [problem, dimension, population, evaluations, "K"]
    if task == "runAndAnalyzeMdeEEExperiment":
        return [(RUNNER, [mde, history, *common, run, elite, frequency, f, cr, start_fe, steps]),
                (ANALYZER, [mde, history, analysis, *common, elite, frequency, f, cr, start_fe, steps])]
    if task == "runAndAnalyzeDeEEExperiment":
        return [(RUNNER, [de, history, *common, run, elite, frequency, f, cr]),
                (ANALYZER, [de, history, f"{analysis}/{de}", *common])]
    if task in BASELINE_LABELS:
        label = BASELINE_LABELS[task]
        return [(RUNNER, [label, history, *common, run]),
                (ANALYZER, [label, history, f"{analysis}/{label}", *common])]
    raise RuntimeError(f"Unknown task {task}")


def java_executable():
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        exe = Path(java_home) / "bin" / ("java.exe" if platform.system() == "Windows" else "java")
        if exe.exists():
            return str(exe)
    found = shutil.which("java")
    if not found:
        raise SystemExit("java was not found (install Java 17 or newer, or set JAVA_HOME)")
    return found


def write_argfiles(exp_dir, memory, classpath, commands, java):
    """One @argfile per command; returns the java commands."""
    result = []
    for i, (main_class, jvm_args, args) in enumerate(commands, 1):
        # An argument file avoids the Windows command line length limit (long classpath).
        argfile = exp_dir / f"java-{i}.args"
        words = [f"-Xmx{memory}", *jvm_args, "-cp", classpath, main_class, *args]
        argfile.write_text("\n".join(java_quote(w) for w in words) + "\n", encoding="utf-8")
        result.append([java, f"@{argfile.as_posix()}"])
    return result


def java_quote(word):
    """Quote one word for a java @argfile (backslash is an escape character there)."""
    return '"' + word.replace("\\", "\\\\").replace('"', '\\"') + '"'


def run_experiment(exp, root, gradlew, args):
    exp_dir = root / exp["name"]
    if (exp_dir / "DONE").exists():
        say(f"[{exp['id']}] already done, skipping")
        return "skipped"
    if STOP.is_set():
        return "interrupted"

    # Start (or restart after an interruption) from clean History/Analysis folders.
    for sub in ("History", "Analysis"):
        shutil.rmtree(exp_dir / sub, ignore_errors=True)
        (exp_dir / sub).mkdir(parents=True, exist_ok=True)

    free_gb = shutil.disk_usage(exp_dir).free / 1e9
    if free_gb < FREE_GB_PER_EXPERIMENT * (args.parallel or 1):
        say(f"[{exp['id']}] WARNING: only {free_gb:.1f} GB free on disk")

    config = write_config(exp, exp_dir, args.evaluations)
    started = time.time()
    say(f"[{exp['id']}] {exp['name']}: {exp['task']} ...")
    peaks = []
    with (exp_dir / "run.log").open("a", encoding="utf-8") as log:
        log.write(f"=== {exp['id']} {exp['name']} {datetime.datetime.now().isoformat(timespec='seconds')} ===\n")
        try:
            if args.parallel:
                if args.jar:
                    commands = [(main, [], a) for main, a in jar_commands(exp["task"], config)]
                    java_cmds = write_argfiles(exp_dir, args.memory, args.jar.as_posix(), commands, args.java)
                else:
                    java_cmds = java_commands(exp, config, exp_dir, gradlew, args.memory, log)
                for cmd in java_cmds:
                    rc, peak = run_logged(cmd, exp_dir if args.jar else EARS_DIR, log)
                    peaks.append(peak)
                    log.write(f"\nPeak memory: {gb(peak)} (-Xmx{args.memory})\n")
                    if rc != 0:
                        raise RuntimeError(f"java exited with code {rc}")
            else:
                rc, _ = run_logged([gradlew, exp["task"], f"-PconfigFile={config}", "--console=plain"],
                                   EARS_DIR, log)
                if rc != 0:
                    raise RuntimeError(f"Gradle exited with code {rc}")
            plots = 0 if args.no_gnuplot else run_gnuplot(exp_dir / "Analysis", log)
            compressed = compress_outputs(exp_dir)
        except Interrupted:
            log.write("\nINTERRUPTED (Ctrl+C)\n")
            return "interrupted"
        except Exception as e:  # noqa: BLE001 - report and continue with the next experiment
            log.write(f"\nFAILED: {e}\n")
            say(f"[{exp['id']}] FAILED: {e} (see {exp_dir / 'run.log'})")
            return "failed"
        minutes = (time.time() - started) / 60
        log.write(f"\nOK: {plots} plots, {compressed} files compressed, {minutes:.1f} min\n")

    finished = datetime.datetime.now().isoformat(timespec="seconds")
    (exp_dir / "DONE").write_text(f"{finished}\n{platform.node()}\n", encoding="utf-8")
    done_csv = root / "done.csv"
    with DONE_CSV_LOCK:
        new_file = not done_csv.exists()
        with done_csv.open("a", newline="", encoding="utf-8") as f:
            writer = csv.writer(f)
            if new_file:
                writer.writerow(["id", "name", "finished", "computer", "minutes"])
            writer.writerow([exp["id"], exp["name"], finished, platform.node(), f"{minutes:.1f}"])
    memory = f", peak memory {' / '.join(gb(p) for p in peaks)}" if peaks else ""
    say(f"[{exp['id']}] done in {minutes:.1f} min ({plots} plots, {compressed} files compressed{memory})")
    return "done"


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------
def main():
    parser = argparse.ArgumentParser(description="Run MDE / baseline E/E experiments.")
    sel = parser.add_argument_group("selection (without any of these the experiments are only listed)")
    sel.add_argument("--ids", help="ids or ranges from experiments.csv, e.g. M1-M12,P3")
    sel.add_argument("--next", type=int, metavar="N", help="run the next N unfinished experiments")
    parser.add_argument("--problem", help="only this problem (e.g. Ackley)")
    parser.add_argument("--algorithm", help="only this algorithm (MDE, DE/rand/1/bin, JADE, L-SHADE, jDElscop)")
    parser.add_argument("--root", help="results folder (default: %s)" %
                        ", ".join(f"{k}: {v}" for k, v in DEFAULT_ROOTS.items()))
    parser.add_argument("--no-gnuplot", action="store_true", help="skip gnuplot")
    parser.add_argument("--parallel", type=int, metavar="N",
                        help="run N experiments at once as plain java processes (compiled once)")
    parser.add_argument("--memory", default="3g", metavar="SIZE",
                        help="java -Xmx per experiment with --parallel or --jar (default: 3g)")
    parser.add_argument("--jar", metavar="EARS.jar",
                        help="run from this jar (built with gradlew jar), without Gradle and the repository")
    parser.add_argument("--allow-sleep", action="store_true",
                        help="do not keep the computer awake while experiments run")
    parser.add_argument("--evaluations", type=int, help=argparse.SUPPRESS)  # quick tests only
    args = parser.parse_args()
    if args.parallel is not None and args.parallel < 1:
        parser.error("--parallel must be at least 1")
    if not re.fullmatch(r"[1-9][0-9]*[mMgG]", args.memory):
        parser.error("--memory must look like 3g or 3072m")
    if args.memory != "3g" and not (args.parallel or args.jar):
        parser.error("--memory works only with --parallel or --jar")
    if args.jar:
        args.jar = Path(args.jar).resolve()
        if not args.jar.is_file():
            parser.error(f"--jar: {args.jar} does not exist")
        args.parallel = args.parallel or 1   # the java path; 1 = one experiment at a time

    root = Path(args.root or DEFAULT_ROOTS.get(platform.system(), str(Path.home() / "TestEARS")))
    experiments = load_experiments()
    if args.problem:
        experiments = [e for e in experiments if e["problem"].lower() == args.problem.lower()]
    if args.algorithm:
        experiments = [e for e in experiments if e["algorithm"].lower() == args.algorithm.lower()]

    def is_done(e):
        return (root / e["name"] / "DONE").exists()

    if args.ids:
        selected = parse_ids(args.ids, experiments)
    elif args.next:
        selected = [e for e in experiments if not is_done(e)][:args.next]
    else:
        for e in experiments:
            print(f"{e['id']:>5}  {'DONE' if is_done(e) else '    '}  {e['name']}")
        done = sum(is_done(e) for e in experiments)
        print(f"\n{done}/{len(experiments)} done. Results folder: {root}")
        print("Run with --ids or --next to start experiments (see --help).")
        return

    if not selected:
        print("Nothing to run.")
        return
    if not args.no_gnuplot and shutil.which("gnuplot") is None:
        raise SystemExit("gnuplot was not found in PATH (install it or use --no-gnuplot)")
    gradlew = EARS_DIR / ("gradlew.bat" if platform.system() == "Windows" else "gradlew")
    root.mkdir(parents=True, exist_ok=True)
    args.java = java_executable() if args.jar else None

    results = {"done": [], "failed": [], "skipped": [], "interrupted": []}
    with keep_awake(not args.allow_sleep):
        if args.parallel:
            run_parallel(selected, root, gradlew, args, results)
        else:
            print(f"Running {len(selected)} experiment(s) into {root}")
            try:
                for exp in selected:
                    results[run_experiment(exp, root, gradlew, args)].append(exp["id"])
            except KeyboardInterrupt:
                stop_all_processes()
                print("\nInterrupted (Ctrl+C).")

    done_ids = set(results["done"]) | set(results["failed"]) | set(results["skipped"])
    results["interrupted"] = [e["id"] for e in selected if e["id"] not in done_ids]
    print("\nSummary")
    for status in ("done", "skipped", "failed", "interrupted"):
        if results[status] or status != "interrupted":
            print(f"  {status:11} {len(results[status]):3}  {', '.join(results[status])}")
    if results["done"]:
        print(f"\nMark in Excel (Pognano = Da): {', '.join(results['done'])}")
    sys.exit(1 if results["failed"] or results["interrupted"] else 0)


def run_parallel(selected, root, gradlew, args, results):
    if args.jar:
        print(f"Using {args.jar} and {args.java} (no Gradle)", flush=True)
    else:
        print(f"Compiling once ({gradlew.name} classes) ...", flush=True)
        if subprocess.run([str(gradlew), "classes", "-q", "--console=plain"],
                          cwd=str(EARS_DIR)).returncode != 0:
            raise SystemExit("Compilation failed")
    free_gb = shutil.disk_usage(root).free / 1e9
    if free_gb < FREE_GB_PER_EXPERIMENT * args.parallel:
        print(f"WARNING: only {free_gb:.1f} GB free on disk for {args.parallel} experiments at once")
    print(f"Running {len(selected)} experiment(s) into {root}, {args.parallel} at once, -Xmx{args.memory}")
    pool = concurrent.futures.ThreadPoolExecutor(max_workers=args.parallel)
    futures = {pool.submit(run_experiment, exp, root, gradlew, args): exp for exp in selected}
    try:
        pending = set(futures)
        while pending:
            # Short timeout: on Windows, Ctrl+C is only noticed when the wait returns.
            finished, pending = concurrent.futures.wait(pending, timeout=1)
            for f in finished:
                status = f.result() if not f.exception() else "failed"
                if status != "interrupted":
                    results[status].append(futures[f]["id"])
    except KeyboardInterrupt:
        print("\nCtrl+C: stopping all running experiments ...", flush=True)
        stop_all_processes()
        pool.shutdown(wait=True, cancel_futures=True)
        for f, exp in futures.items():
            if f.done() and not f.cancelled() and not f.exception() and f.result() in ("done", "failed", "skipped"):
                if exp["id"] not in results[f.result()]:
                    results[f.result()].append(exp["id"])
        return
    pool.shutdown(wait=True)
    order = {e["id"]: i for i, e in enumerate(selected)}
    for status in results:
        results[status].sort(key=order.get)


if __name__ == "__main__":
    main()
