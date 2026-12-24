# Navodila za zaganjanje `run_experiments.py`

Skripta poganja eksperimente iz `scripts/experiments.csv` (M1–M144 = MDE, P1–P24 = primerjalni algoritmi).
Za vsak eksperiment naredi zagon (10 ponovitev), analizo, grafe (gnuplot) in stiskanje (gzip), na koncu pa
zapiše `DONE` v mapo eksperimenta in vrstico v `done.csv`.

## Predpogoji

- Java 17 (Gradle jo najde sam), Python 3.9 ali novejši, gnuplot v `PATH`.
- Ista različica kode iz gita na obeh računalnikih.
- Ukazi se poganjajo iz mape EARS:
  - Mac: `cd /Users/jurehribar/Dev/EARS`
  - Windows: `cd C:\dev\EARS` (oz. kjer je EARS)
- Na Macu je ukaz `python3`, na Windowsu `python`. Ostalo je enako.

## Računalnik brez repozitorija in Gradla (`--jar`)

Na računalniku brez repozitorija (npr. sposojen Windows) zadošča ena mapa (paket) s temi datotekami:

| datoteka | od kod |
|---|---|
| `EARS.jar` | na Macu `./gradlew jar` → `build/libs/ears.jar` (vsa prevedena koda in podatki CEC za F03, F10, F20) |
| `run_experiments.py` | `EARS/scripts/` |
| `experiments.csv` | `EARS/scripts/` |
| `config.properties` | `EARS/` |
| `navodila_skripta.md` | `EARS/scripts/` |

Koraki na novem računalniku:

1. Namesti **Javo 17 ali novejšo** (zadošča JRE, npr. Temurin 17 ali 21), **Python 3.9+** (python.org,
   brez dodatnih paketov) in **gnuplot**. Pri Pythonu in gnuplotu med namestitvijo obkljukaj dodajanje v `PATH`.
   Skripta vzame javo iz `JAVA_HOME`, sicer `java` iz `PATH`. Brez gnuplota uporabi `--no-gnuplot`.
2. Mapo paketa (`IRD 2/EARS-paket`) prekopiraj na računalnik, npr. v `C:\dev\EARS-paket`.
3. V PowerShellu preveri namestitve; vsak ukaz mora izpisati verzijo:
   ```
   java -version
   py --version
   gnuplot --version
   ```
4. Najprej poženi **en sam** eksperiment:
   ```
   cd C:\dev\EARS-paket
   py run_experiments.py --jar EARS.jar --ids M49 --root C:/dev/TestEARS
   ```
5. Če se konča z `done`, poženi še ostale, npr.:
   ```
   py run_experiments.py --jar EARS.jar --ids M50-M72,P9-P11 --parallel 5 --root C:/dev/TestEARS
   ```
   Pri manj kot 16 GB RAM-a uporabi `--parallel 3` ali manj.

Od običajnega zagona se razlikuje samo `--jar EARS.jar`. Rezultati gredo v mapo iz `--root`.
Na Windowsu je ukaz `py` (ali `python`), na Macu `python3`.

- Brez `--parallel` teče en eksperiment naenkrat; `--memory` deluje tudi tu.
- Ukazi `java` so enaki kot pri Gradlu (preverjeno za MDE in vse štiri primerjalne algoritme). Če se v
  `build.gradle` spremenijo argumenti nalog, je treba popraviti tudi `jar_commands` v skripti.
- Po spremembi kode je treba jar zgraditi znova, sicer teče stara koda.
- Ko je končano, mapo z rezultati (oz. podmape eksperimentov) prekopiraj na Mac.

## Trajanje po problemih (pozor)

| problem | ID-ji | ocena na eksperiment (Mac) |
|---|---|---|
| Ackley | M1–M24, P1–P4 | ~18 min (izmerjeno) |
| Griewank | M25–M48, P5–P8 | ~6,5 h |
| Rastrigin | M49–M72, P9–P12 | ~10 min |
| F03 | M73–M96, P13–P16 | ~14 h |
| F10 | M97–M120, P17–P20 | ~19 h |
| F20 | M121–M144, P21–P24 | ~19 h |

Razen Ackleyja so to ocene iz enega zagona v oblaku (24. 12.). Čas gre skoraj ves v analizo (lokalno iskanje
atraktorja). Griewank, F03, F10 in F20 zaenkrat ne poganjaj – lokalno iskanje pri njih pogosto doseže mejo
100.000 evalvacij (F03, F10 vedno), odločitev o tem še čaka. jDElscop (P4, P8, P12, …) počaka na odločitev o mutaciji.

## Mapa z rezultati

| | privzeta mapa |
|---|---|
| Mac | `/Users/jurehribar/Dev/TestEARS` |
| Windows | `C:/dev/TestEARS` |

Drugo mapo nastaviš z `--root <mapa>`. Vsak eksperiment ima svojo podmapo (npr. `M001_MDE_Ackley_k1_q1_steps10_start0`)
z `History/`, `Analysis/`, `config.properties`, `run.log` in na koncu `DONE`.

## Pregled stanja

```
python3 scripts/run_experiments.py
```
Brez `--ids` / `--next` samo izpiše seznam eksperimentov in kateri so končani (`DONE`).

## Zagon

```
# izbrani eksperimenti, eden za drugim (kot doslej, prek Gradla)
python3 scripts/run_experiments.py --ids M1-M12,P3

# naslednjih N nedokončanih
python3 scripts/run_experiments.py --next 10

# vzporedno: 3 hkrati
python3 scripts/run_experiments.py --ids M1-M24 --parallel 3
```

Priporočilo: Mac (16 GB) `--parallel 3`, Windows (32 GB, 8 jeder) `--parallel 5`.
Pri prvem zagonu na novem računalniku najprej poženi en sam eksperiment in preveri `run.log`.

### Možnosti

| možnost | pomen |
|---|---|
| `--ids M1-M12,P3` | izbrani eksperimenti (razponi in posamezni, ločeni z vejico) |
| `--next N` | naslednjih N nedokončanih |
| `--problem Ackley` | samo ta problem (npr. z `--next 5 --problem Ackley`) |
| `--algorithm MDE` | samo ta algoritem (`MDE`, `DE/rand/1/bin`, `JADE`, `L-SHADE`, `jDElscop`) |
| `--parallel N` | N eksperimentov hkrati; koda se prevede enkrat, nato vsak teče kot svoj proces `java` |
| `--memory 4g` | največ pomnilnika za javo na eksperiment (z `--parallel` ali `--jar`, privzeto `3g`) |
| `--jar EARS.jar` | zagon iz jara, brez Gradla in repozitorija (glej zgoraj) |
| `--allow-sleep` | ne preprečuj spanja računalnika |
| `--no-gnuplot` | brez risanja grafov |
| `--root <mapa>` | druga mapa z rezultati |

## Dva računalnika hkrati

Mac in Windows ne vesta drug za drugega (vsak ima svojo mapo z rezultati). Z `--next` bi oba poganjala
iste eksperimente, zato jih razdeli z `--ids`, npr.:

```
# Mac
python3 scripts/run_experiments.py --ids M1-M24,P1-P3 --parallel 3
# Windows
python scripts/run_experiments.py --ids M49-M72,P9-P11 --parallel 5
```

Po koncu zabeleži končane v Excel (skripta jih izpiše na koncu: `Mark in Excel (Pognano = Da): ...`).

## Spanje računalnika

Dokler skripta teče, računalnik ne zaspi (Mac: `caffeinate`, Windows: `SetThreadExecutionState`), zaslon se
lahko ugasne. Pokrova prenosnika ne zapiraj. `caffeinate` ročno ni več potreben.

## Med tekom

- **EARS ne prevajaj in ne spreminjaj kode** (tudi ne v IDE), dokler skripta teče. Vzporedni eksperimenti
  uporabljajo prevedene razrede iz `build/`.
- Napredek: konzola (`[M7] done in 19.3 min (..., peak memory 1.10 GB / 1.25 GB)`) in `run.log` posameznega eksperimenta.
- Pri `--parallel` se v `run.log` zapiše največja poraba pomnilnika vsakega koraka (zagon / analiza).
- Prostor na disku: med tekom je vsak eksperiment nestisnjen (~1,5 GB); skripta opozori, če je prostora premalo.

## Prekinitev in napake

- **Ctrl+C** ustavi vse eksperimente, ki tečejo. Končani ostanejo, prekinjeni nimajo `DONE` in se ob naslednjem
  zagonu začnejo znova od začetka (mapi `History/` in `Analysis/` se pobrišeta).
- Če eksperiment pade, je označen kot `FAILED` (razlog v `run.log`), ostali tečejo naprej.
  Pogost razlog pri `--parallel`: `OutOfMemoryError` → poženi ga znova z večjim `--memory`.
- Na koncu skripta izpiše povzetek: `done`, `skipped` (že končani), `failed`, `interrupted`.

## Ponovni zagon že končanega eksperimenta

Končani eksperimenti (`DONE`) se preskočijo. Za ponovni zagon v mapi eksperimenta izbriši datoteko `DONE`
in ga poženi z `--ids`:

```
rm "/Users/jurehribar/Dev/TestEARS/M001_MDE_Ackley_k1_q1_steps10_start0/DONE"
python3 scripts/run_experiments.py --ids M1
```
Na Windowsu: `del C:\dev\TestEARS\M001_MDE_Ackley_k1_q1_steps10_start0\DONE`.
Stari rezultati v tej mapi se ob zagonu pobrišejo, v `done.csv` pa se doda nova vrstica (stara ostane).
