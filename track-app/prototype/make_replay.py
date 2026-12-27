"""Run one simulated session through the production engine and write the file the 3D replay reads."""
import json, sys
import numpy as np
from track import Track
from sim import simulate
from sensors import sense
import os, subprocess, tempfile
from scipy.interpolate import CubicHermiteSpline
from recording import write, track_json

seed = int(sys.argv[1]) if len(sys.argv) > 1 else 14
tr = Track()
T = simulate(tr, seed)
# the production engine reads the recording exactly as it would on a phone
with tempfile.TemporaryDirectory() as d:
    open(d + "/s.trk", "wb").write(write(sense(T, tr, seed), T, tr, seed)); open(d + "/t.json", "w").write(track_json(tr))
    J = json.loads(subprocess.run(["../core/target/release/track-core", d + "/s.trk", d + "/t.json"], capture_output=True, text=True, check=True).stdout)
q = {k: np.array(v) for k, v in J["trace"].items()}
cross = np.array([l["start"] for l in J["laps"]] + [J["laps"][-1]["start"] + J["laps"][-1]["time"]])
cs = J["corners"]
true_cross = np.interp((np.arange(len(cross))) * tr.length, T["prog"], T["t"])
vel = np.stack([q["speed"] * np.cos(q["course"]), q["speed"] * np.sin(q["course"])], 1)
curve = CubicHermiteSpline(q["t"], np.stack([q["x"], q["y"]], 1), vel)
t = np.arange(6, q["t"][-1], 1 / 30)
p, v = curve(t), curve(t, 1)
I = lambda k: np.interp(t, q["t"], q[k])
G = lambda k: np.interp(t, T["t"], T[k])
r = lambda x, d=3: np.round(np.asarray(x, float), d).tolist()
s, n = tr.project(p)
moving = np.hypot(*v.T) > 1
head = np.unwrap(np.arctan2(v[:, 1], v[:, 0]))
head[:np.argmax(moving)] = head[np.argmax(moving)]
g = np.arange(0, tr.length, 1.0)
L = np.concatenate([tr.pos(g, np.full(len(g), w)) for w in (tr.half_width, -tr.half_width)], 1)
out = dict(
    meta=dict(racer_id="demo-racer", session_id=f"sim-{seed}", source="simulated", rate=30, t0=6.0),
    track=dict(length=tr.length, half_width=tr.half_width, left=r(L[:, :2], 2), right=r(L[:, 2:], 2), z=r(tr.elevation(g), 2),
               k=r(tr.curvature(g), 4)),
    est=dict(x=r(p[:, 0]), y=r(p[:, 1]), z=r(tr.elevation(s)), head=r(head, 4), speed=r(np.hypot(*v.T) * 3.6, 2),
             steer=r(I("steer_est"), 4), throttle=r(I("throttle_est")), brake=r(I("brake_est")), glat=r(I("side_accel") / 9.81),
             glong=r(I("forward_accel") / 9.81), dist=r(np.maximum.accumulate(tr.unwrap(s)), 2), n=r(n, 2), sigma=r(I("position_sd"), 2)),
    truth=dict(x=r(G("x")), y=r(G("y")), head=r(G("psi"), 4), steer=r(G("delta"), 4), throttle=r(G("throttle")), brake=r(G("brake"))),
    laps=r(cross, 3), true_laps=r(true_cross, 3), corners=cs,
    calls=J["calls"], coach=dict(best=next(l["number"] for l in J["laps"] if l["best"]),
                                 rows=[dict(lap=c["lap"], corner=c["corner"], loss=c["loss"], text=", ".join(c["reasons"]) + " than your best lap") for c in J["tips"]]))
json.dump(out, open("../replay/session.json", "w"), separators=(",", ":"), default=float)
print("laps", np.diff(cross).round(3), "true", np.diff(true_cross).round(3))
for c in cs: print(c["number"], round(c["start"]), round(c["length"]), round(c["radius"], 1), c["call"])
print(len(out["calls"]), "calls; best lap", out["coach"]["best"], out["coach"]["rows"][:3], J["quality"])
