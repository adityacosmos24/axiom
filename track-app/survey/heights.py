"""Road elevation along the centre line from camera heights (per session, relative). usage: heights.py EDGES_NPZ"""
import sys, numpy as np, os
from scipy.spatial.transform import Rotation as R
from scipy.spatial import cKDTree
from scipy.ndimage import uniform_filter1d
W = os.environ.get('SURVEY_DIR', os.getcwd()); C = np.load(sys.argv[1])['centre']; tree = cKDTree(C); out = {}
for s, scale in (('0123', 19.5), ('0125', 17.0)):
    names, Rs, Cs = [], [], []
    for l in open(f'{W}/s{s}/txtf/images.txt'):
        q = l.split()
        if len(q) >= 10 and q[-1].endswith('.jpg') and not l.startswith('#'):
            qw, qx, qy, qz, tx, ty, tz = map(float, q[1:8]); r = R.from_quat([qx, qy, qz, qw]).as_matrix(); names.append(q[-1]); Rs.append(r); Cs.append(-r.T @ np.array([tx, ty, tz]))
    o = np.argsort(names); Rs = np.array(Rs)[o]; Cs = np.array(Cs)[o]
    up = np.array([r.T @ np.array([0, -1, 0]) for r in Rs]).mean(0); up /= np.linalg.norm(up)
    _, _, vt = np.linalg.svd(Cs - Cs.mean(0)); n = vt[2]*np.sign(vt[2] @ up)
    h = (Cs - Cs.mean(0)) @ n * scale; Z = np.load(f'{W}/s{s}/fitf.png.npy')
    d, j = tree.query(Z); acc = np.full(len(C), np.nan)
    for i in range(len(C)):
        m = (j == i) & (d < 4)
        if m.any(): acc[i] = np.median(h[m])
    g = np.isfinite(acc); idx = np.arange(len(C)); v = np.interp(idx, idx[g], acc[g], period=len(C)); v = uniform_filter1d(v, 21, mode='wrap')
    out[s] = v - v.mean(); print(f'{s}: elevation range {np.ptp(out[s]):.2f} m, stations covered {g.mean()*100:.0f}%')
d = out['0123'] - out['0125']; print(f'day-to-day elevation difference: median |d| {np.median(np.abs(d)):.2f} m, p90 {np.percentile(np.abs(d), 90):.2f} m, corr {np.corrcoef(out["0123"], out["0125"])[0,1]:.2f}')
np.save(sys.argv[1].replace('.edges.npz', '.height.npy'), (out['0123'] + out['0125'])/2)
