#!/usr/bin/env python3
"""Run the MDE / baseline E/E experiments one by one.

Specification: "navodila_za_skripto.md" (IRD 2 folder).

For every selected experiment the script
  1. writes its own config.properties into the experiment folder,
  2. runs the matching Gradle run-and-analyze task with -PconfigFile=<that config>,
  3. runs gnuplot for every *.plt file (in the folder of the .plt file),
  4. gzips the history CSVs and the analysis .dat files and deletes the originals
     once each archive has been verified,
  5. writes DONE into the experiment folder and a line into done.csv.

Experiments run sequentially. Finished experiments (DONE present) are skipped.
Only the Python 3 standard library is used; works on macOS, Linux and Windows.

Examples
  python scripts/run_experiments.py                    # list experiments and their status
  python scripts/run_experiments.py --ids M1-M12,P3    # run selected experiments
  python scripts/run_experiments.py --next 10          # run the next 10 unfinished experiments
  python scripts/run_experiments.py --next 5 --problem Ackley --algorithm MDE
"""

import argparse
import csv
import datetime
import gzip
import hashlib
import itertools
import platform
import shutil
import subprocess
import sys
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
EXPERIMENTS_CSV = SCRIPT_DIR / "experiments.csv"
CSV_FIELDS = ["id", "algorithm", "problem", "k", "q", "steps", "start_fe", "task", "name"]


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
    for line in (EARS_DIR / "config.properties").read_text(encoding="utf-8").splitlines():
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
    log.write(f"\n$ {' '.join(str(c) for c in cmd)}   (in {cwd})\n")
    log.flush()
    return subprocess.run([str(c) for c in cmd], cwd=str(cwd), stdout=log,
                          stderr=subprocess.STDOUT).returncode


def run_gnuplot(analysis_dir, log):
    plts = sorted(analysis_dir.rglob("*.plt"))
    for plt in plts:
        if run_logged(["gnuplot", plt.name], plt.parent, log) != 0:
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
        gzip_and_verify(f)
    return len(files)


def run_experiment(exp, root, gradlew, args):
    exp_dir = root / exp["name"]
    if (exp_dir / "DONE").exists():
        print(f"[{exp['id']}] already done, skipping")
        return "skipped"

    # Start (or restart after an interruption) from clean History/Analysis folders.
    for sub in ("History", "Analysis"):
        shutil.rmtree(exp_dir / sub, ignore_errors=True)
        (exp_dir / sub).mkdir(parents=True, exist_ok=True)

    free_gb = shutil.disk_usage(exp_dir).free / 1e9
    if free_gb < 3:
        print(f"[{exp['id']}] WARNING: only {free_gb:.1f} GB free on disk")

    config = write_config(exp, exp_dir, args.evaluations)
    started = time.time()
    print(f"[{exp['id']}] {exp['name']}: {exp['task']} ...", flush=True)
    with (exp_dir / "run.log").open("a", encoding="utf-8") as log:
        log.write(f"=== {exp['id']} {exp['name']} {datetime.datetime.now().isoformat(timespec='seconds')} ===\n")
        try:
            rc = run_logged([gradlew, exp["task"], f"-PconfigFile={config}", "--console=plain"],
                            EARS_DIR, log)
            if rc != 0:
                raise RuntimeError(f"Gradle exited with code {rc}")
            plots = 0 if args.no_gnuplot else run_gnuplot(exp_dir / "Analysis", log)
            compressed = compress_outputs(exp_dir)
        except Exception as e:  # noqa: BLE001 - report and continue with the next experiment
            log.write(f"\nFAILED: {e}\n")
            print(f"[{exp['id']}] FAILED: {e} (see {exp_dir / 'run.log'})")
            return "failed"
        minutes = (time.time() - started) / 60
        log.write(f"\nOK: {plots} plots, {compressed} files compressed, {minutes:.1f} min\n")

    finished = datetime.datetime.now().isoformat(timespec="seconds")
    (exp_dir / "DONE").write_text(f"{finished}\n{platform.node()}\n", encoding="utf-8")
    done_csv = root / "done.csv"
    new_file = not done_csv.exists()
    with done_csv.open("a", newline="", encoding="utf-8") as f:
        writer = csv.writer(f)
        if new_file:
            writer.writerow(["id", "name", "finished", "computer", "minutes"])
        writer.writerow([exp["id"], exp["name"], finished, platform.node(), f"{minutes:.1f}"])
    print(f"[{exp['id']}] done in {minutes:.1f} min ({plots} plots, {compressed} files compressed)")
    return "done"


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------
def main():
    parser = argparse.ArgumentParser(description="Run MDE / baseline E/E experiments one by one.")
    sel = parser.add_argument_group("selection (without any of these the experiments are only listed)")
    sel.add_argument("--ids", help="ids or ranges from experiments.csv, e.g. M1-M12,P3")
    sel.add_argument("--next", type=int, metavar="N", help="run the next N unfinished experiments")
    parser.add_argument("--problem", help="only this problem (e.g. Ackley)")
    parser.add_argument("--algorithm", help="only this algorithm (MDE, DE/rand/1/bin, JADE, L-SHADE, jDElscop)")
    parser.add_argument("--root", help="results folder (default: %s)" %
                        ", ".join(f"{k}: {v}" for k, v in DEFAULT_ROOTS.items()))
    parser.add_argument("--no-gnuplot", action="store_true", help="skip gnuplot")
    parser.add_argument("--evaluations", type=int, help=argparse.SUPPRESS)  # quick tests only
    args = parser.parse_args()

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

    print(f"Running {len(selected)} experiment(s) into {root}")
    results = {"done": [], "failed": [], "skipped": []}
    for exp in selected:
        results[run_experiment(exp, root, gradlew, args)].append(exp["id"])

    print("\nSummary")
    for status in ("done", "skipped", "failed"):
        print(f"  {status:8} {len(results[status]):3}  {', '.join(results[status])}")
    if results["done"]:
        print(f"\nMark in Excel (Pognano = Da): {', '.join(results['done'])}")
    sys.exit(1 if results["failed"] else 0)


if __name__ == "__main__":
    main()
