"""Sessions with known lap and sector times for the app's live timer test: live_data.py DIR"""
import json, os, subprocess, sys
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from track import Track
from sim import simulate
from sensors import sense
from recording import write, track_json
from laps import crossings
from evaluate_core import BIN
from survey_sim import record

D = sys.argv[1]


def run(seed):
    tr = Track(); T = simulate(tr, seed, 8); d = tr.unwrap(T["prog"]); L = tr.length
    open(f"{D}/{seed}.walk", "wb").write(record(tr, seed)); walked = subprocess.run([BIN, "--survey", f"{D}/{seed}.walk", "W"], capture_output=True, text=True, check=True).stdout; os.remove(f"{D}/{seed}.walk")
    k = np.floor(d[0] / L) + 1; rows = []
    while (k + 1) * L < d[-1] - 30:
        c = [np.interp((k + q / 3) * L, np.maximum.accumulate(d), T["t"]) for q in range(4)]; rows.append([c[3] - c[0], *np.diff(c)]); k += 1
    for name, gps in (("phone", "pocket"), ("fast", "rx25")):
        b = write(sense(T, tr, seed, "pocket", gps), T, tr, seed)
        for m, j in (("perfect", track_json(tr)), ("walked", walked)):
            p = f"{D}/{seed}-{name}-{m}"; open(p + ".trk", "wb").write(b); open(p + ".json", "w").write(j); np.savetxt(p + ".txt", rows, "%.5f")


if __name__ == "__main__":
    with ProcessPoolExecutor(5) as ex: list(ex.map(run, range(71, 81)))
