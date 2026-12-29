import sys, numpy as np
from scipy.spatial.transform import Rotation as R
from scipy.interpolate import make_smoothing_spline
txt, imu_csv, t_start, fps = sys.argv[1], sys.argv[2], float(sys.argv[3]), float(sys.argv[4])
rows = []
for line in open(txt + '/images.txt'):
    p = line.split()
    if len(p) >= 10 and p[-1].endswith('.jpg') and not line.startswith('#'):
        qw,qx,qy,qz,tx,ty,tz = map(float, p[1:8]); r = R.from_quat([qx,qy,qz,qw])
        k = int(p[-1][1:5]); rows.append((t_start + (k - 1) / fps, -r.inv().apply([tx,ty,tz]), r.inv().apply([0,-1,0])))
rows.sort(key=lambda r: r[0]); t = np.array([r[0] for r in rows]); C = np.array([r[1] for r in rows])
up = np.array([r[2] for r in rows]).mean(0); up /= np.linalg.norm(up)
d = np.genfromtxt(imu_csv, delimiter=',', names=True); ti = (d['t_us'] - d['t_us'][0]) / 1e6
A = np.c_[d['ax'], d['ay'], d['az']]
for lam in (1e-3, 1e-2, 1e-1):
    sp = [make_smoothing_spline(t, C[:, j], lam=lam) for j in range(3)]
    tg = np.arange(t[0] + 2, t[-1] - 2, 0.05)
    acc_v = np.stack([s.derivative(2)(tg) for s in sp], 1)  # model units / s^2
    fi = np.stack([np.interp(tg, ti, A[:, j]) for j in range(3)], 1) * 9.81
    # smooth IMU to similar bandwidth (1 s moving average)
    k = 20; ker = np.ones(k) / k; fi = np.stack([np.convolve(fi[:, j], ker, 'same') for j in range(3)], 1)
    fmag = np.linalg.norm(fi, axis=1)
    best = None
    for s in np.linspace(5, 40, 701):
        fv = np.linalg.norm(acc_v * s + 9.81 * up, axis=1)
        e = np.median(np.abs(fv - fmag))
        if best is None or e < best[0]: best = (e, s)
    # horizontal accel magnitudes as a second estimate
    ah = acc_v - np.outer(acc_v @ up, up)
    print(f'lam={lam:g}: scale {best[1]:.2f} m/unit (median |f| misfit {best[0]:.2f} m/s^2); vis horiz accel p95={np.percentile(np.linalg.norm(ah,axis=1)*best[1],95)/9.81:.2f} g; imu |f| p95={np.percentile(fmag,95)/9.81:.2f} g')
