"""Best-lap line vs a minimum-curvature ideal line on the measured track, both run through one calibrated lap-time model."""
import sys, json, math, numpy as np, os
from scipy.optimize import lsq_linear
from scipy.sparse import diags, csr_matrix
from scipy.ndimage import gaussian_filter1d
from scipy.interpolate import make_smoothing_spline
from scipy.spatial import cKDTree
W = os.environ.get('SURVEY_DIR', os.getcwd()); g = 9.80665
SES = sys.argv[1] if len(sys.argv) > 1 else '0125'   # session whose best lap is compared
E = np.load(f'{W}/edges/final.edges.npz'); C, Lw, Rw = E['centre'], E['left'], E['right']; N = len(C)
def normals(P):
    t = np.roll(P, -1, 0) - np.roll(P, 1, 0); t /= np.linalg.norm(t, axis=1)[:, None]; return np.c_[-t[:, 1], t[:, 0]]
def resample(P, step=0.5):
    Q = np.vstack([P, P[:1]]); s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(Q, axis=0), axis=1))]; u = np.arange(0, s[-1], step)
    return np.c_[np.interp(u, s, Q[:, 0]), np.interp(u, s, Q[:, 1])]
def curvature(P, sig_m=3.0, step=0.5):
    a, b = np.roll(P, 1, 0), np.roll(P, -1, 0); h = np.unwrap(np.arctan2(b[:, 1]-a[:, 1], b[:, 0]-a[:, 0]))
    k = (np.roll(h, -2) - np.roll(h, 2)); k = (k + np.pi) % (2*np.pi) - np.pi; k /= 4*step
    return gaussian_filter1d(k, sig_m/step, mode='wrap')
# ---- ideal line: minimum curvature inside the edges (margin = half kart width 0.7 m + 0.1 m)
nC = normals(C); wl = ((Lw - C)*nC).sum(1); wr = -((Rw - C)*nC).sum(1); MARGIN = 0.8
lo, hi = -(wr - MARGIN), (wl - MARGIN)
ref, nref, lo_r, hi_r = C.copy(), nC, lo, hi
for it in range(4):
    n = len(ref); D2 = diags([np.ones(n), -2*np.ones(n), np.ones(n)], [-1, 0, 1], shape=(n, n)).tolil(); D2[0, n-1] = 1; D2[n-1, 0] = 1; D2 = csr_matrix(D2)
    A = __import__('scipy.sparse', fromlist=['vstack']).vstack([D2 @ diags(nref[:, 0]), D2 @ diags(nref[:, 1])]).tocsr(); b = -np.r_[D2 @ ref[:, 0], D2 @ ref[:, 1]]
    sol = lsq_linear(A, b, bounds=(lo_r - 1e-6, hi_r + 1e-6), method='trf', lsmr_tol='auto', max_iter=2000)
    line = ref + sol.x[:, None]*nref
    # re-linearise about the new line: bounds re-expressed along its own normals
    new = resample(line); nn = normals(new); tc = cKDTree(C); _, j = tc.query(new)
    off = ((new - C[j])*nC[j]).sum(1); lo_r, hi_r = lo[j] - off, hi[j] - off; ref, nref = new, nn
    # (normals of the new line are close to the centre's, so this keeps it inside the edges)
ideal = line
# ---- best lap's driven line from the video
T = np.load(f'{W}/telemetry/telemetry_{SES}.npz'); J = json.load(open(f'{W}/telemetry/corners_{SES}.json')); fs = 60000/1001
a, b = T['laps'][J['best']-1]; t0, t1 = a/fs, b/fs
ids = np.array(sorted(int(l.split()[-1][1:5]) for l in open(f'{W}/s{SES}/txtf/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
Z = np.load(f'{W}/s{SES}/fitf.png.npy'); tv = (ids-1)/3.0; m = (tv >= t0 - 2) & (tv <= t1 + 2)
sx = make_smoothing_spline(tv[m], Z[m, 0], lam=0.05); sy = make_smoothing_spline(tv[m], Z[m, 1], lam=0.05)
tt = np.arange(t0, t1, 1/60); drv = resample(np.c_[sx(tt), sy(tt)])
# ---- lap-time model: quasi-steady point mass with friction ellipse + cornering scrub, FITTED to the measured speed on this lap
spd = T['v'][a:b]; sl = np.r_[0, np.cumsum(np.linalg.norm(np.diff(np.c_[sx(np.arange(a, b)/fs), sy(np.arange(a, b)/fs)], axis=0), axis=1))]
s_drv = np.arange(len(drv))*0.5; v_meas = np.interp(s_drv, sl, spd)
def laptime(P, p, step=0.5):
    ALAT, ABRK, A0, A1, CS, VTOP = p
    k = np.abs(curvature(P)); n = len(k); vmax = np.minimum(np.sqrt(ALAT/np.maximum(k, 1e-6)), VTOP); v = vmax.copy()
    for _ in range(2):
        for i in range(1, 2*n):
            j0, j1 = (i-1) % n, i % n; ay = v[j0]**2*k[j0]; room = math.sqrt(max(1 - (ay/ALAT)**2, 0))
            ax = max(A0 - A1*v[j0], 0)*room - CS*ay
            v[j1] = min(v[j1], math.sqrt(max(v[j0]**2 + 2*ax*step, 0.25)))
        for i in range(2*n, 0, -1):
            j1, j0 = i % n, (i-1) % n; ay = v[j1]**2*k[j1]; room = math.sqrt(max(1 - (ay/ALAT)**2, 0))
            v[j0] = min(v[j0], math.sqrt(v[j1]**2 + 2*(ABRK*room + CS*ay)*step))
    return float(np.sum(step/v)), v, k
from scipy.optimize import minimize
ABRK_FIX = 0.60
def cost(q):
    q = np.r_[q[0], ABRK_FIX, q[1:]]
    p = (q[0]*g, q[1]*g, q[2]*g, q[3], q[4], q[5]/3.6)
    if min(q) <= 0: return 1e9
    _, v, _ = laptime(drv, p); return float(np.sqrt(((v - v_meas)**2).mean()))
q0 = np.array([1.0, 0.45, 0.02, 0.05, 58.0])
res = minimize(cost, q0, method='Nelder-Mead', options=dict(maxiter=600, xatol=1e-3, fatol=1e-4))
q = np.r_[res.x[0], ABRK_FIX, res.x[1:]]; PRM = (q[0]*g, q[1]*g, q[2]*g, q[3], q[4], q[5]/3.6)
print(f'fitted model: lateral grip {q[0]:.2f} g, braking {q[1]:.2f} g, drive {q[2]:.2f} g - {q[3]:.3f}/s x v, cornering scrub {q[4]:.3f} x lateral, top {q[5]:.1f} km/h; speed fit rms {res.fun*3.6:.2f} km/h')
ALAT, ABRK, VTOP = PRM[0], PRM[1], PRM[5]
tD, vD, kD = laptime(drv, PRM); tMC, _, _ = laptime(ideal, PRM)
print(f'minimum-curvature line in the fitted model: {tMC:.2f} s')
tI, vI, kI = laptime(ideal, PRM)   # minimum-curvature line (a smooth-basis lap-time search was tried and did not beat it)
print(f'best lap actual {J["laps"][J["best"]-1]:.2f} s | model on your line {tD:.2f} s | model on ideal line {tI:.2f} s | gain {tD - tI:.2f} s')
L = lambda P: np.linalg.norm(np.diff(np.vstack([P, P[:1]]), axis=0), axis=1).sum()
print(f'line length: yours {L(drv):.1f} m, ideal {L(ideal):.1f} m, centre {L(C):.1f} m')
# per-corner comparison: time on each segment of the track (by centre station)
cs = json.load(open(f'{W}/telemetry/corners_{SES}.json'))['corners']; tc = cKDTree(C)
def seg_times(P, v):
    _, j = tc.query(P); st = j*0.5; dt = 0.5/v; return st, dt
sD, dD = seg_times(drv, vD); sI, dI = seg_times(ideal, vI)
bounds = [c['start'] for c in cs] + [N*0.5]; out = []
for i, c in enumerate(cs):
    a0, a1 = c['start'] - 20 if i else 0, (cs[i+1]['start'] - 20) if i+1 < len(cs) else N*0.5
    m1, m2 = (sD >= a0) & (sD < a1), (sI >= a0) & (sI < a1)
    out.append(dict(corner=c['number'], gain=float(dD[m1].sum() - dI[m2].sum()), vminD=float(vD[m1].min()*3.6), vminI=float(vI[m2].min()*3.6)))
for o in out: print(f"  T{o['corner']:<2} gain {o['gain']:+.2f} s  min speed yours {o['vminD']:.1f} -> ideal {o['vminI']:.1f} km/h")
np.savez(f'{W}/telemetry/raceline.npz', ideal=ideal, driven=drv, vI=vI, vD=vD, v_meas=v_meas, C=C, L=Lw, R=Rw)
json.dump(dict(session=SES, best_lap=J['best'], actual=J['laps'][J['best']-1], model_driven=tD, model_ideal=tI, corners=out, alat=ALAT/g, abrk=ABRK/g, vtop=VTOP*3.6), open(f'{W}/telemetry/raceline.json', 'w'), indent=1)
