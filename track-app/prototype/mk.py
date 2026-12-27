"""Write one demo recording and track file: mk.py SEED OUT_PREFIX [laps]"""
import sys
from track import Track; from sim import simulate; from sensors import sense; from recording import write, track_json
seed, out, laps = int(sys.argv[1]), sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 6
tr = Track(); T = simulate(tr, seed, laps); b = write(sense(T, tr, seed), T, tr, seed)
open(out + ".trk", "wb").write(b); open(out + ".json", "w").write(track_json(tr)); print(len(b) / 1e6, "MB", T["t"][-1], "s")
