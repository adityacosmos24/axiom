"""How good is a map made by walking the edges, and what does it do to the lap times?
"moved" is how far the whole map sits from its true place; that does not matter for racing, so session positions are scored relative to the map."""
import json, os, subprocess, tempfile, time
os.environ["OPENBLAS_NUM_THREADS"] = os.environ["VECLIB_MAXIMUM_THREADS"] = "1"
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from track import Track
from sim import simulate
from sensors import sense
from recording import write, track_json, to_geo, ORIGIN
from evaluate_core import BIN, score
from survey_sim import record, width

SEEDS = range(61, 71)
CASES = {"1 lap per edge": dict(loops=1), "2 laps per edge": dict(loops=2), "2 laps, uneven width": dict(loops=2, uneven=.5), "1 lap, finish elsewhere": dict(loops=1, finish=200.0)}


def geometry(j, tr, c):
    k = 6378137 * np.pi / 180; o = np.array(to_geo(0, 0)); d = np.array(j["origin"]) - o
    s2 = np.sin(np.radians(ORIGIN[0])) ** 2; w = 1 - .00669437999014 * s2; rn, rm = 6378137 / np.sqrt(w), 6378137 * (1 - .00669437999014) / w ** 1.5
    zero = np.array([np.radians(d[1]) * rn * np.cos(np.radians(ORIGIN[0])), np.radians(d[0]) * rm]); xy = np.array(j["centre"]) + zero
    s, n = tr.project(xy); h = tr.heading(s); nn = np.stack([-np.sin(h), np.cos(h)], 1)
    off = np.linalg.lstsq(nn, n, rcond=None)[0]; f = c.get("finish", 0.0); df = (s[0] - f + tr.length / 2) % tr.length - tr.length / 2
    W = 2 * width(s - f, tr.length, c.get("uneven", 0)); return dict(move=zero - off, whole=np.hypot(*off), shape=np.sqrt(np.mean((n - nn @ off) ** 2)), wid=np.sqrt(np.mean((2 * np.array(j["half_width"]) - W) ** 2)), finish=abs(df))


def run(seed):
    tr = Track(); T = simulate(tr, seed); out = {}
    with tempfile.TemporaryDirectory() as d:
        open(d + "/s.trk", "wb").write(write(sense(T, tr, seed), T, tr, seed))
        def drive(text, move=(0, 0)):
            open(d + "/t.json", "w").write(text); p = subprocess.run([BIN, d + "/s.trk", d + "/t.json"], capture_output=True, text=True, timeout=30); return score(json.loads(p.stdout), T, tr, move=move) if p.returncode == 0 else p.stderr
        out["Perfect map"] = (None, drive(track_json(tr)))
        for name, c in CASES.items():
            open(d + "/w.trk", "wb").write(record(tr, seed, **c)); p = subprocess.run([BIN, "--survey", d + "/w.trk", "Test"], capture_output=True, text=True, timeout=60)
            if p.returncode: out[name] = p.stderr.strip(); continue
            j = json.loads(p.stdout); g = geometry(j, tr, c)
            if c.get("finish"): out[name] = (g, None); continue
            out[name] = (g, drive(p.stdout, g["move"]))
            if c["loops"] == 2 and not c.get("uneven"): j.pop("height"); out[name + ", no heights"] = (g, drive(json.dumps(j), g["move"]))
    return out


if __name__ == "__main__":
    t0 = time.time()
    with ProcessPoolExecutor(5) as ex: R = list(ex.map(run, SEEDS))
    print(f"{'':28}{'map: moved':>11}{'shape':>7}{'width':>7}{'finish':>8}   | on the map: m{'p95':>6}{'lap ms':>8}{'p95':>6}{'laps':>8}{'thr':>6}{'off hit':>9}{'false':>6}")
    for n in dict.fromkeys(k for r in R for k in r):
        r = [x[n] for x in R if n in x]; bad = [x for x in r if isinstance(x, str)] + [x[1] for x in r if not isinstance(x, str) and isinstance(x[1], str)]
        if bad: print(n, "FAILED", len(bad), bad[0])
        g = [x[0] for x in r if not isinstance(x, str) and x[0]]; q = [x[1] for x in r if not isinstance(x, str) and isinstance(x[1], dict)]
        a = "".join(f"{np.mean([x[k] for x in g]):{w}.2f}" for k, w in (("whole", 11), ("shape", 7), ("wid", 7), ("finish", 8))) if g else " " * 33
        if q: lap = np.concatenate([x["lap"] for x in q]); a += f"   | {np.mean([x['pos'] for x in q]):14.2f}{np.mean([x['p95'] for x in q]):6.2f}{lap.mean():8.1f}{np.percentile(lap, 95):6.0f}{sum(x['laps'] for x in q):5d}/{sum(x['want'] for x in q)}{np.mean([x['thr'] for x in q]):6.1f}{np.nansum([x['offhit'] for x in q]):5.0f}/{np.nansum([x['offn'] for x in q]):.0f}{np.nansum([x['offfalse'] for x in q]):6.0f}"
        print(f"{n:28}" + a)
    print("total", round(time.time() - t0, 1), "s")
