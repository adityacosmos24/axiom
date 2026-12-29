"""Vertical jolts from the DJI IMU, placed on the measured track. usage: jolts.py SESSION IMU_CSV"""
import sys, numpy as np, os
from scipy.spatial.transform import Rotation as R
from scipy.signal import butter, sosfiltfilt
from scipy.spatial import cKDTree
W = os.environ.get('SURVEY_DIR', os.getcwd()); s, csvp = sys.argv[1], sys.argv[2]
d = np.genfromtxt(csvp, delimiter=',', names=True); fs = 60000/1001
q = R.from_quat(np.c_[d['qx'], d['qy'], d['qz'], d['qw']]); aw = q.apply(np.c_[d['ax'], d['ay'], d['az']])
g = aw.mean(0); gu = g/np.linalg.norm(g); vert = (aw @ gu - np.linalg.norm(g))*9.80665          # m/s^2, gravity removed
hp = sosfiltfilt(butter(4, [3, 25], 'bandpass', fs=fs, output='sos'), vert)                     # bumps, not braking / cornering
t = np.arange(len(hp))/fs
ids = np.array(sorted(int(l.split()[-1][1:5]) for l in open(f'{W}/s{s}/txtf/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
Z = np.load(f'{W}/s{s}/fitf.png.npy'); tv = (ids-1)/3.0
E = np.load(f'{W}/edges/final.edges.npz'); C, half = E['centre'], E['half']; tr = cKDTree(C)
tg = np.gradient(C, axis=0); tg /= np.linalg.norm(tg, axis=1)[:, None]; nl = np.c_[-tg[:, 1], tg[:, 0]]
def pos(tt):
    k = np.clip(np.searchsorted(tv, tt), 1, len(tv)-1); ok = (tv[k]-tv[k-1] < 1.01) & (tt >= tv[0]) & (tt <= tv[-1]); f = (tt-tv[k-1])/(tv[k]-tv[k-1])
    return Z[k-1] + (Z[k]-Z[k-1])*f[:, None], ok
P, ok = pos(t); sp = np.r_[0, np.linalg.norm(np.diff(P, axis=0), axis=1)*fs]; sp = np.convolve(sp, np.ones(30)/30, 'same')
_, j = tr.query(P); off = ((P - C[j])*nl[j]).sum(1); rel = np.abs(off)/half[j]                     # 0 = centre, 1 = edge
moving = ok & (sp > 4)
# rolling RMS of the band-passed signal (0.25 s) = road roughness felt by the kart
rms = np.sqrt(np.convolve(hp**2, np.ones(15)/15, 'same'))
thr = np.percentile(rms[moving], 99)
pk = np.where(moving & (rms > thr) & (rms == np.maximum.reduce([np.roll(rms, k) for k in range(-15, 16)])))[0]
print(f'session {s}: {moving.sum()/fs:.0f} s moving; RMS p50 {np.median(rms[moving]):.2f} m/s2, p99 {thr:.2f}; {len(pk)} jolt peaks')
for lo, hi in ((0, .5), (.5, .8), (.8, 1.0), (1.0, 9)):
    m = moving & (rel >= lo) & (rel < hi)
    print(f'  lateral {lo:.1f}-{hi:.1f} of half width: {m.mean()*100/moving.mean():5.1f}% of time, median RMS {np.median(rms[m]):.2f}, jolts {np.isin(pk, np.where(m)[0]).sum()} ({np.isin(pk, np.where(m)[0]).sum()/max(m.sum()/fs, 1)*60:.1f}/min)')
st = j[pk]*0.5
print('  jolt stations (m along lap, rel offset):', ', '.join(f'{a:.0f}({b:+.2f})' for a, b in sorted(zip(st, (off/half[j])[pk]))))
np.savez(f'{W}/telemetry/jolts_{s}.npz', t=t, rms=rms, off=off, rel=rel, station=j*0.5, moving=moving, peaks=pk, speed=sp)
