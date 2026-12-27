"""Compare estimates with the simulated truth on sessions the algorithm has never seen."""
import json, os, sys, time
os.environ.setdefault("OPENBLAS_NUM_THREADS", "1"); os.environ.setdefault("VECLIB_MAXIMUM_THREADS", "1")
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from scipy.interpolate import CubicHermiteSpline
from track import Track
from sim import simulate
from sensors import sense
from solver import solve, dense
from controls import motion, estimate, fit_steering, onsets
from laps import crossings

CONFIGS = {  # name: (place, gps, map)
    "Pocket phone": ("pocket", None, "exact"),
    "Pocket phone, no map": ("pocket", None, None),
    "Pocket phone, map 0.7 m off": ("pocket", None, "off"),
    "Bolted phone": ("mount", None, "exact"),
    "Pocket phone + 25 Hz GPS": ("pocket", "rx25", "exact"),
}
CAL, TEST = [1, 2, 3], list(range(11, 21))


def truth_at(T, t):
    return {k: np.interp(t, T["t"], v) for k, v in T.items()}


def score(p, v, t, T, tr):
    g = truth_at(T, t)
    ok = (t > 12) & (t < t[-1] - 1.5)
    d = p - np.stack([g["x"], g["y"]], 1)
    lat = -d[:, 0] * np.sin(g["psi"]) + d[:, 1] * np.cos(g["psi"])
    e = np.hypot(*d.T)
    r = dict(position_m=np.sqrt(np.mean(e[ok] ** 2)), position_p95_m=np.percentile(e[ok], 95),
             sideways_m=np.sqrt(np.mean(lat[ok] ** 2)),
             speed_kmh=3.6 * np.sqrt(np.mean((np.hypot(*v.T) - np.hypot(g["vx"], g["vy"]))[ok] ** 2)))
    true = crossings(T["t"], T["prog"], tr)
    est = crossings(t, tr.unwrap(tr.project(p)[0]), tr)
    near = np.array([est[np.argmin(np.abs(est - c))] for c in true])
    near[np.abs(near - true) > 2] = np.nan       # a missed line crossing is counted, not hidden in the average
    err = (np.diff(near) - np.diff(true)) * 1000
    r["laps_missed"] = int(np.isnan(err).sum())
    return r, err


def session(seed):
    tr = Track()
    T = simulate(tr, seed)
    out = {}
    for name, (place, gps, mp) in CONFIGS.items():
        S = sense(T, tr, seed, place, gps)
        rng = np.random.default_rng(seed + 5)
        ang = rng.uniform(0, 6.28)
        used = {"exact": tr, None: None, "off": tr.moved(.7 * np.cos(ang), .7 * np.sin(ang))}[mp]
        a = time.time()
        sol = solve(S, used, want_cov=False)
        took = time.time() - a
        t = np.arange(sol["t"][0], sol["t"][-1], .02)
        p, v = dense(sol, t)
        r, lap = score(p, v, t, T, tr)
        r["solve_s"] = took
        m = motion(sol, used or tr)
        g = truth_at(T, m["t"])
        out[name] = dict(r=r, lap=lap.tolist(), m=m, true={k: g[k] for k in ("delta", "throttle", "brake", "n", "vx")})
        if place == "pocket" and mp == "exact":   # best possible use of GPS alone: smooth curve through fixes and speeds
            c = CubicHermiteSpline(S["gps_t"], S["gps_xy"], S["gps_v"])
            t = np.arange(S["gps_t"][0], S["gps_t"][-1], .02)
            gv = np.stack([np.interp(t, S["gps_t"], S["gps_v"][:, i]) for i in (0, 1)], 1)
            r, lap = score(c(t), gv, t, T, tr)
            out["GPS only (%s)" % ("25 Hz" if gps else "pocket phone")] = dict(r=r, lap=lap.tolist())
    return seed, out


def control_scores(m, true, model):
    e = estimate(m, model)
    ok = (m["speed"] > 5) & (m["t"] > 12)
    st, se = np.degrees(true["delta"])[ok], np.degrees(e["steer"])[ok]
    tb = np.clip(true["brake"] / np.percentile(true["brake"][ok], 99.5), 0, 1)
    a, b = onsets(m["t"][ok], tb[ok]), onsets(m["t"][ok], e["brake"][ok])
    hit = [b[np.argmin(np.abs(b - x))] - x for x in a if len(b) and np.min(np.abs(b - x)) < .6]
    sp = np.interp(a, m["t"], m["speed"]).mean() if len(a) else 0
    off, offe = np.abs(true["n"]) > 4, np.abs(m["n"]) > 4
    return dict(steer_err_deg=np.mean(np.abs(se - st)), steer_corr=np.corrcoef(se, st)[0, 1],
                throttle_err=np.mean(np.abs(e["throttle"] - true["throttle"])[ok]) * 100,
                brake_err=np.mean(np.abs(e["brake"] - tb)[ok]) * 100,
                full_throttle_agree=np.mean((e["throttle"][ok] > .5) == (true["throttle"][ok] > .5)) * 100,
                brakes_found=100 * len(hit) / max(len(a), 1), false_brakes=100 * (len(b) - len(hit)) / max(len(b), 1),
                brake_point_m=np.mean(np.abs(hit)) * sp if hit else np.nan,
                off_found=float((off & offe).any()), off_false_pct=100 * np.mean(offe & ~off))


def main():
    a = time.time()
    with ProcessPoolExecutor(5) as ex:
        S = dict(ex.map(session, CAL + TEST))
    names = ["GPS only (pocket phone)", "Pocket phone", "Pocket phone, no map", "Pocket phone, map 0.7 m off",
             "Bolted phone", "GPS only (25 Hz)", "Pocket phone + 25 Hz GPS"]
    rep = {}
    for n in names:
        rs = [S[i][n]["r"] for i in TEST]
        lap = np.abs(np.concatenate([S[i][n]["lap"] for i in TEST])); lap = lap[~np.isnan(lap)]
        q = {k: float(np.mean([r[k] for r in rs])) for k in rs[0]}
        q.update(lap_ms=float(lap.mean()), lap_p95_ms=float(np.percentile(lap, 95)), laps=len(lap))
        if "m" in S[TEST[0]][n]:
            model = fit_steering([(S[i][n]["m"], S[i][n]["true"]["delta"]) for i in CAL])
            for tag, mod in (("", model), ("_uncal", None)):
                c = [control_scores(S[i][n]["m"], S[i][n]["true"], mod) for i in TEST]
                q.update({k + tag: float(np.nanmean([x[k] for x in c])) for k in c[0] if not tag or k.startswith("steer")})
            q["steer_model"] = model.tolist()
        rep[n] = q
    json.dump(rep, open("report.json", "w"), indent=1)
    cols = ["position_m", "position_p95_m", "sideways_m", "speed_kmh", "lap_ms", "lap_p95_ms", "laps_missed", "solve_s"]
    print(f"{'':30}" + "".join(f"{c:>16}" for c in cols))
    for n in names: print(f"{n:30}" + "".join(f"{rep[n].get(c, float('nan')):16.2f}" for c in cols))
    cols = ["steer_err_deg", "steer_err_deg_uncal", "steer_corr", "steer_corr_uncal", "throttle_err", "full_throttle_agree", "brake_err", "brakes_found", "false_brakes", "brake_point_m", "off_found", "off_false_pct"]
    print()
    for c in cols: print(f"{c:22}" + "".join(f"{rep[n].get(c, float('nan')):10.2f}" for n in names if "steer_model" in rep[n]))
    print([n for n in names if "steer_model" in rep[n]]); print("typical |steer|", np.mean([np.degrees(np.abs(S[i]["Pocket phone"]["true"]["delta"])).mean() for i in TEST]), "seconds", round(time.time() - a, 1))


if __name__ == "__main__":
    main()
