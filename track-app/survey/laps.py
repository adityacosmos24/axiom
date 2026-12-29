import sys, numpy as np
from scipy.spatial.transform import Rotation as R
from scipy.signal import find_peaks
d = np.genfromtxt(sys.argv[1], delimiter=',', names=True)
t = (d['t_us'] - d['t_us'][0]) / 1e6
q = R.from_quat(np.c_[d['qx'], d['qy'], d['qz'], d['qw']])
acc = np.c_[d['ax'], d['ay'], d['az']]
best = None
for name, rot in [('q', q), ('q_inv', q.inv())]:
    aw = rot.apply(acc)
    m = aw.mean(0); spread = np.linalg.norm(aw - m, axis=1).mean()
    if best is None or spread < best[2]: best = (name, rot, spread, m)
name, rot, spread, m = best
up = -m / np.linalg.norm(m)
fwd = rot.apply([0, 0, 1]) if False else None
# heading: rotate each body axis to world, take the one most horizontal on average as "forward"
cands = {}
for ax in np.eye(3):
    v = rot.apply(ax); h = v - np.outer(v @ up, up)
    cands[tuple(ax)] = np.linalg.norm(h, axis=1).mean()
ax = max(cands, key=cands.get)
v = rot.apply(ax); h = v - np.outer(v @ up, up)
e1 = np.cross(up, [1, 0, 0]); e1 /= np.linalg.norm(e1); e2 = np.cross(up, e1)
yaw = np.unwrap(np.arctan2(h @ e2, h @ e1))
turns = (yaw[-1] - yaw[0]) / (2 * np.pi)
print(f"{sys.argv[1].split('/')[-1]}: conv={name} world-accel spread={spread:.3f} g, mean |g|={np.linalg.norm(m):.3f}, fwd axis={ax}, duration={t[-1]:.1f}s, net turns={turns:+.2f}")
# laps: times when unwrapped yaw passes multiples of 360 deg (sign-normalised)
s = np.sign(turns) or 1.0
y = s * (yaw - yaw[0]) / (2 * np.pi)
k = np.floor(y)
cross = np.where(np.diff(k) > 0)[0]
# keep first crossing of each new integer (monotone envelope)
seen = -1; times = []
for i in cross:
    if k[i+1] > seen: seen = k[i+1]; times.append(t[i+1])
lt = np.diff(times)
print("  heading-lap times (s):", np.round(lt, 1).tolist())
# yaw-rate profile for corner count of a typical lap
rate = np.gradient(yaw, t) * s
np.save(sys.argv[1] + '.yaw.npy', np.c_[t, yaw * s, rate])
