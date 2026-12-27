"""Score the production engine on fresh simulated recordings: normal use, then things that go wrong."""
import json, os, subprocess, sys, tempfile, time
os.environ["OPENBLAS_NUM_THREADS"] = os.environ["VECLIB_MAXIMUM_THREADS"] = "1"
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from track import Track
from sim import simulate
from sensors import sense
from recording import write, track_json
from laps import crossings
from controls import onsets

BIN = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../core/target/release/track-core")
SEEDS = range(51, 61)
CASES = {
    "Pocket phone": {}, "Pocket phone, map 0.7 m off": dict(off=.7), "Pocket + 25 Hz GPS": dict(gps="rx25"), "Bolted phone": dict(place="mount"),
    "No barometer": dict(w=dict(baro=False)), "Recording starts while driving": dict(w=dict(start=30.0)),
    "GPS lost for 10 s": dict(w=dict(gps_gap=(120, 130))), "Motion sensors lost for 1 s": dict(w=dict(imu_gap=(140, 141))), "Phone died, file cut": dict(cut=.6),
}


def score(J, T, tr, first=0.0, move=(0, 0)):
    """Compare one engine report with the simulator's truth. `move`: where this map's zero point sits on the true map."""
    q = J["trace"]
    t = np.array(q["t"]) + first - .0002; g = {k: np.interp(t, T["t"], v) for k, v in T.items()}   # recording time -> simulator time
    ok = (t > max(12, first + 3)) & (t < t[-1] - 1.5)
    e = np.hypot(np.array(q["x"]) + move[0] - g["x"], np.array(q["y"]) + move[1] - g["y"])
    true = np.diff(crossings(T["t"], T["prog"], tr)); starts = crossings(T["t"], T["prog"], tr)
    lap = [1000 * abs(l["time"] - true[np.argmin(np.abs(starts[:-1] - (l["start"] + first)))]) for l in J["laps"]]
    tb = np.clip(g["brake"] / np.percentile(g["brake"][ok], 99.5), 0, 1); A, B = onsets(t[ok], tb[ok]), onsets(t[ok], np.array(q["brake_est"])[ok])
    sd = np.array(q["position_sd"]); two = (e / np.sqrt(2) / sd)[ok]
    offl = [np.abs(T["n"])[(T["t"] >= a_) & (T["t"] < b_)].max() > 4.3 for a_, b_ in zip(starts[:-1], starts[1:])]
    return dict(pos=np.sqrt(np.mean(e[ok] ** 2)), p95=np.percentile(e[ok], 95), worst=e[ok].max(), speed=3.6 * np.sqrt(np.mean((np.array(q["speed"]) - g["vx"])[ok] ** 2)), lap=lap, laps=len(lap), want=len(true),
                     thr=100 * np.mean(np.abs(np.array(q["throttle_est"]) - g["throttle"])[ok]), steer=np.degrees(np.mean(np.abs(np.array(q["steer_est"]) - g["delta"])[ok])),
                     brk=np.mean([np.min(np.abs(B - x)) < .6 for x in A]) * 100, honest=np.sqrt(np.mean(two ** 2)), conv=J["quality"]["converged"],
                     offhit=sum(l["off_track"] and o for l, o in zip(J["laps"], offl)) if len(lap) == len(offl) else np.nan, offn=sum(offl), offfalse=sum(l["off_track"] and not o for l, o in zip(J["laps"], offl)) if len(lap) == len(offl) else np.nan)


def run(seed):
    tr = Track(); T = simulate(tr, seed); out = {}
    with tempfile.TemporaryDirectory() as d:
        for name, c in CASES.items():
            S = sense(T, tr, seed, c.get("place", "pocket"), c.get("gps"))
            b = write(S, T, tr, seed, **c.get("w", {}))
            if "cut" in c: b = b[:int(len(b) * c["cut"])]
            a = np.random.default_rng(seed).uniform(0, 6.28); off = c.get("off", 0)
            open(d + "/s.trk", "wb").write(b); open(d + "/t.json", "w").write(track_json(tr, off * np.cos(a), off * np.sin(a)))
            t0 = time.time(); p = subprocess.run([BIN, d + "/s.trk", d + "/t.json"], capture_output=True, text=True, timeout=20); took = time.time() - t0
            if p.returncode: out[name] = dict(error=p.stderr); continue
            out[name] = dict(score(json.loads(p.stdout), T, tr, c.get("w", {}).get("start", 0.0)), sec=took)
    return out


if __name__ == "__main__":
    t0 = time.time()
    with ProcessPoolExecutor(5) as ex: R = list(ex.map(run, SEEDS))
    print(f"{'':32}{'pos m':>7}{'p95':>6}{'worst':>7}{'km/h':>6}{'lap ms':>8}{'p95':>6}{'laps':>7}{'thr':>5}{'steer':>7}{'brk%':>6}{'err/sd':>7}{'off':>7}{'false':>6}{'conv':>5}{'sec':>6}")
    rep = {}
    for n in CASES:
        r = [x[n] for x in R if "error" not in x[n]]; bad = [x[n]["error"].strip() for x in R if "error" in x[n]]
        if bad: print(n, "FAILED", len(bad), bad[0])
        if not r: continue
        lap = np.concatenate([x["lap"] for x in r]); m = lambda k: float(np.nanmean([x[k] for x in r])); s = lambda k: int(np.nansum([x[k] for x in r]))
        rep[n] = dict(position_m=m("pos"), position_p95_m=m("p95"), lap_ms=float(lap.mean()), lap_p95_ms=float(np.percentile(lap, 95)), speed_kmh=m("speed"), seconds=m("sec"))
        print(f"{n:32}{m('pos'):7.2f}{m('p95'):6.2f}{max(x['worst'] for x in r):7.2f}{m('speed'):6.2f}{lap.mean():8.1f}{np.percentile(lap, 95):6.0f}{s('laps'):4d}/{s('want')}{m('thr'):5.1f}{m('steer'):7.2f}{m('brk'):6.1f}{m('honest'):7.2f}{s('offhit'):4d}/{s('offn')}{s('offfalse'):6d}{s('conv'):5d}{m('sec'):6.2f}")
    json.dump(rep, open("report_core.json", "w"), indent=1); print("total", round(time.time() - t0, 1), "s")
