"""Kart telemetry from the DJI IMU (60 Hz), aligned and validated against video positions, on the measured track.
usage: telemetry.py SESSION IMU_CSV -> telemetry/telemetry_SESSION.npz, telemetry/corners_SESSION.json"""
import sys, json, math, numpy as np, os
from scipy.spatial.transform import Rotation as R
from scipy.signal import butter, sosfiltfilt, savgol_filter
from scipy.spatial import cKDTree
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); import corners as CR
W = os.environ.get('SURVEY_DIR', os.getcwd()); s, csvp = sys.argv[1], sys.argv[2]; g0 = 9.80665; fs = 60000/1001
lp = lambda x, f, o=4: sosfiltfilt(butter(o, f, 'low', fs=fs, output='sos'), x, axis=0)
# ---- IMU: world-frame specific force -> horizontal linear acceleration (2D, IMU yaw frame)
d = np.genfromtxt(csvp, delimiter=',', names=True); n = len(d); t = np.arange(n)/fs
aw = R.from_quat(np.c_[d['qx'], d['qy'], d['qz'], d['qw']]).apply(np.c_[d['ax'], d['ay'], d['az']])*g0
gv = lp(aw, 0.02, 2).mean(0); gu = gv/np.linalg.norm(gv)              # gravity direction (camera "world" frame)
lin = aw - gv; e1 = np.cross(gu, [1, 0, 0]); e1 /= np.linalg.norm(e1); e2 = np.cross(gu, e1)
ai = np.c_[lin @ e1, lin @ e2]                                           # horizontal plane, arbitrary yaw
# ---- video: positions at 3 Hz -> uniform grid, smoothed velocity / acceleration
ids = np.array(sorted(int(l.split()[-1][1:5]) for l in open(f'{W}/s{s}/txtf/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
Z = np.load(f'{W}/s{s}/fitf.png.npy'); tv = (ids-1)/3.0
tu = np.arange(tv[0], tv[-1], 1/3); Zu = np.c_[np.interp(tu, tv, Z[:, 0]), np.interp(tu, tv, Z[:, 1])]
gap = np.interp(tu, tv[1:], np.diff(tv)) > 1.01                          # inside a hole in the video track
win, po, dt3 = 9, 3, 1/3
V3 = savgol_filter(Zu, win, po, deriv=1, delta=dt3, axis=0); A3 = savgol_filter(Zu, win, po, deriv=2, delta=dt3, axis=0)
# ---- align IMU yaw to the video frame: 2D rotation (reflection allowed) in 120 s windows, same smoothing on both
ai3 = savgol_filter(np.c_[np.interp(tu, t, lp(ai[:, 0], 1.0)), np.interp(tu, t, lp(ai[:, 1], 1.0))], win, po, axis=0)
mov3 = (np.linalg.norm(V3, axis=1) > 4) & ~gap
def proc(a, b):
    U, S, Vt = np.linalg.svd(b.T @ a); return U @ Vt
Rg = proc(ai3[mov3], A3[mov3]); refl = np.linalg.det(Rg) < 0
print(f'session {s}: IMU->video rotation {math.degrees(math.atan2(Rg[1,0], Rg[0,0])):+.1f} deg{" (mirrored)" if refl else ""}')
D = np.diag([1, -1]) if refl else np.eye(2)
cent, ths = [], []
WIN = float(__import__('os').environ.get('WIN', 20))
for a in np.arange(tu[0], tu[-1]-WIN/2, 5.0):
    m = mov3 & (tu >= a) & (tu < a+WIN)
    if m.sum() < WIN*3*0.6: continue
    Rw = proc(ai3[m] @ D.T if refl else ai3[m], A3[m]); cent.append(a+WIN/2); ths.append(math.atan2(Rw[1, 0], Rw[0, 0]))
ths = np.unwrap(ths); print(f'  yaw drift across the session: {np.degrees(np.ptp(ths)):.1f} deg (windowed fits)')
th60 = np.interp(t, cent, ths); c, sn = np.cos(th60), np.sin(th60); a2 = ai @ D.T
aw2 = np.c_[c*a2[:, 0] - sn*a2[:, 1], sn*a2[:, 0] + c*a2[:, 1]]
# ---- kart frame: longitudinal / lateral from the video course
V60 = np.c_[np.interp(t, tu, V3[:, 0]), np.interp(t, tu, V3[:, 1])]; spv = np.linalg.norm(V60, axis=1)
tg = V60/np.maximum(spv, 1e-6)[:, None]; nl = np.c_[-tg[:, 1], tg[:, 0]]
along_raw = (aw2*tg).sum(1); lat_raw = (aw2*nl).sum(1)
lon, lat = lp(along_raw, 4.0), lp(lat_raw, 4.0)                          # driver inputs, not vibration
# ---- validation against video kinematics (same smoothing)
A3t = np.c_[np.interp(tu, t, tg[:, 0]), np.interp(tu, t, tg[:, 1])]; A3n = np.c_[-A3t[:, 1], A3t[:, 0]]
vl_vid, vt_vid = (A3*A3t).sum(1), (A3*A3n).sum(1)
il = savgol_filter(np.interp(tu, t, lp(along_raw, 1.0)), win, po); it_ = savgol_filter(np.interp(tu, t, lp(lat_raw, 1.0)), win, po)
print(f'  video itself: r(long, lat) = {np.corrcoef(vl_vid[mov3], vt_vid[mov3])[0,1]:+.2f}, r(long, |lat|) = {np.corrcoef(vl_vid[mov3], np.abs(vt_vid[mov3]))[0,1]:+.2f}; IMU r(long,|lat|) = {np.corrcoef(il[mov3], np.abs(it_[mov3]))[0,1]:+.2f}')
print(f'  leakage check: r(IMU longitudinal, video lateral) = {np.corrcoef(il[mov3], vt_vid[mov3])[0,1]:+.2f}')
for nm, x, y in (('longitudinal', il, vl_vid), ('lateral', it_, vt_vid)):
    m = mov3; print(f'  {nm:12}: IMU vs video  r = {np.corrcoef(x[m], y[m])[0,1]:.2f}, rms diff {np.sqrt(((x[m]-y[m])**2).mean())/g0:.3f} g, ranges IMU {np.percentile(x[m],1)/g0:+.2f}..{np.percentile(x[m],99)/g0:+.2f} g video {np.percentile(y[m],1)/g0:+.2f}..{np.percentile(y[m],99)/g0:+.2f} g')
# ---- speed: video (low frequencies) + integrated IMU longitudinal accel (high frequencies)
hp = lambda x, f: sosfiltfilt(butter(2, f, 'high', fs=fs, output='sos'), x)
v = lp(spv, 0.5, 2) + hp(np.cumsum(lon)/fs, 0.5)
# ---- position on the track, laps
E = np.load(f'{W}/edges/final.edges.npz'); C = E['centre']; L = len(C)*0.5; tr = cKDTree(C)
P = np.c_[np.interp(t, tu, Zu[:, 0]), np.interp(t, tu, Zu[:, 1])]; _, j = tr.query(P); st = j*0.5
ok = ~np.interp(t, tu, gap.astype(float)).astype(bool) & (t >= tu[0]) & (t <= tu[-1])
cross = [i for i in range(1, n) if st[i-1] > L-30 and st[i] < 30 and ok[i] and spv[i] > 3]
laps = []
for a, b in zip(cross, cross[1:]):
    if ok[a:b].mean() > 0.98 and 0.8*L < np.sum(v[a:b])/fs < 1.2*L: laps.append((a, b))
lt = [(b-a)/fs for a, b in laps]; best = int(np.argmin(lt))
print('  laps (s):', ' '.join(f'{x:.2f}' for x in lt), f'| best lap {best+1}')
# ---- per corner, per lap (pothole-detector logic, on the longitudinal axis)
cs = CR.corners(CR.load(f'{W}/edges/final.track.json'))
BRK, THR = 0.25*g0, 0.08*g0
def corner_stats(a, b, c, prev_end, next_start):
    i = np.arange(a, b); sd = st[i].copy(); sd[sd < sd[0]-100] += L         # continuous distance within the lap
    end = c['start'] + c['length']
    pe = prev_end if prev_end <= c['start'] else prev_end - L
    ns = next_start if next_start >= end else next_start + L
    lo, hi = max(c['start'] - 60, pe), min(end + 20, ns)
    if lo < 0: sd = np.where(sd > L-80, sd-L, sd)
    m = (sd >= lo) & (sd <= hi); k = i[m]; x = sd[m]
    if len(k) < 30: return None
    lk, la, vk = lon[k], lat[k], v[k]
    jerk = np.gradient(lk)*fs
    braking = lk < -BRK
    # brake onset: decel past threshold for >= 0.15 s (the app's threshold + refractory idea)
    run = np.convolve(braking, np.ones(9), 'same') >= 9
    inc = (x >= c['start']) & (x <= end); imin = int(np.flatnonzero(inc)[np.argmin(vk[inc])]) if inc.any() else int(np.argmin(vk))
    appr = x < c['start'] + 0.5*c['length']; run = run & appr     # braking for this corner happens before its middle
    on = int(np.argmax(run)) if run.any() else None
    pick = imin + np.argmax(np.convolve(lk[imin:] > THR, np.ones(9), 'same') >= 9) if (np.convolve(lk[imin:] > THR, np.ones(9), 'same') >= 9).any() else None
    trail = (braking & (np.abs(la) > 0.4*g0)).sum()/fs
    coast = ((np.abs(lk) < THR) & (np.abs(la) < 0.3*g0)).sum()/fs
    return dict(time=len(k)/fs, entry=float(vk[:max(int(np.argmax(x >= c['start'])), 1)].max()*3.6), vmin=float(vk[imin]*3.6), vmin_at=float(x[imin]-c['start']),
                exit=float(vk[-1]*3.6), brake_at=float(c['start']-x[on]) if on is not None else None, brake_peak=float(-lk.min()/g0),
                brake_jerk=float(np.sqrt((jerk[braking]**2).mean())/g0) if braking.any() else None, trail=float(trail),
                throttle_at=float(x[pick]-c['start']) if pick is not None else None, lat_peak=float(np.abs(la).max()/g0), coast=float(coast),
                gg=float(np.percentile(np.hypot(lk, la), 95)/g0))
table = []
for li, (a, b) in enumerate(laps):
    for c in cs:
        q = cs.index(c); pv, nx = cs[q-1], cs[(q+1) % len(cs)]
        r = corner_stats(a, b, c, (pv['start'] + pv['length']) % L, nx['start'])
        if r: r.update(lap=li+1, corner=c['number'], call=c['call']); table.append(r)
json.dump(dict(session=s, laps=lt, best=best+1, corners=[{k: c[k] for k in ('number', 'start', 'length', 'call')} for c in cs], table=table), open(f'{W}/telemetry/corners_{s}.json', 'w'), indent=1)
np.savez_compressed(f'{W}/telemetry/telemetry_{s}.npz', t=t, lon=lon, lat=lat, v=v, station=st, ok=ok, laps=np.array(laps))
print(f'  session peaks: braking {-np.percentile(lon[spv>4], 0.5)/g0:.2f} g, lateral {np.percentile(np.abs(lat[spv>4]), 99.5)/g0:.2f} g, top speed {np.percentile(v[spv>4], 99.5)*3.6:.0f} km/h')
