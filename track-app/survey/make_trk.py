"""An Axiom .trk recording built from a filmed session: DJI accelerometer (60 Hz), gyro from the DJI attitude,
and 1 Hz 'phone GPS' from the GPS-placed video track with phone-like error added. For testing the engine on a real track.
usage: make_trk.py SESSION IMU_CSV START_ISO OUT.trk [GPS_NOISE_M]"""
import sys, os, json, math, struct, zlib, numpy as np
from datetime import datetime
from scipy.spatial.transform import Rotation as R
W = os.environ.get('SURVEY_DIR', os.getcwd()); s, csvp, start, out = sys.argv[1:5]; sig = float(sys.argv[5]) if len(sys.argv) > 5 else 1.5
fs = 60000/1001; g0 = 9.80665; LAT, LON = 12.8768, 77.7428; kc = 111320*math.cos(math.radians(LAT))
d = np.genfromtxt(csvp, delimiter=',', names=True); n = len(d); t = np.arange(n)/fs
q = R.from_quat(np.c_[d['qx'], d['qy'], d['qz'], d['qw']]); acc = np.c_[d['ax'], d['ay'], d['az']]*g0
gyr = np.zeros((n, 3)); gyr[1:] = (q[:-1].inv()*q[1:]).as_rotvec()*fs           # body-frame angular rate
# positions: video track, GPS placement, to lat/lon
ids = np.array(sorted(int(l.split()[-1][1:5]) for l in open(f'{W}/s{s}/txtf/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
Z = np.load(f'{W}/s{s}/fitf.png.npy'); tv = (ids-1)/3.0
G = json.load(open(f'{W}/gps/gps_fit.json')); Rg, mv, mg = np.array(G['R']), np.array(G['mv']), np.array(G['mg']); Zg = (Rg @ (Z - mv).T).T + mg
rng = np.random.default_rng(7); tg = np.arange(math.ceil(tv[0]), tv[-1], 1.0)
k = np.searchsorted(tv, tg); okg = (k > 0) & (k < len(tv)); k = np.clip(k, 1, len(tv)-1); okg &= (tv[k] - tv[k-1]) < 1.01
P = np.c_[np.interp(tg, tv, Zg[:, 0]), np.interp(tg, tv, Zg[:, 1])]
V = np.c_[np.interp(tg+0.5, tv, Zg[:, 0]) - np.interp(tg-0.5, tv, Zg[:, 0]), np.interp(tg+0.5, tv, Zg[:, 1]) - np.interp(tg-0.5, tv, Zg[:, 1])]
a = math.exp(-1/20.0); walk = np.zeros((len(tg), 2))                                # slow drift (tau 20 s) + jitter, like a phone
for i in range(1, len(tg)): walk[i] = a*walk[i-1] + math.sqrt(1-a*a)*sig*rng.standard_normal(2)
P = P + walk + 0.5*rng.standard_normal(P.shape); spd = np.linalg.norm(V, axis=1) + 0.2*rng.standard_normal(len(tg))
brg = np.degrees(np.arctan2(V[:, 0], V[:, 1])) % 360
lat, lon = LAT + P[:, 1]/111320, LON + P[:, 0]/kc
t0 = datetime.fromisoformat(start).timestamp()
ns = lambda x: int(round(x*1e9)) + 10**12                                           # monotonic clock (any offset)
recs = {}
add = lambda tt, b: recs.setdefault(int(tt), []).append(b)
meta = json.dumps({"racer_id": "survey-test", "session_id": f"dji-{s}", "source": "dji-derived", "device": "DJI Osmo Action 4"}).encode()
add(0, struct.pack('<Bq', 6, ns(0)) + struct.pack('<H', len(meta)) + meta)
for i in range(n):
    add(t[i], struct.pack('<Bq3f', 1, ns(t[i]), *acc[i])); add(t[i], struct.pack('<Bq3f', 2, ns(t[i]), *gyr[i]))
for i in np.flatnonzero(okg):
    add(tg[i], struct.pack('<Bqdddffff', 5, ns(tg[i]), lat[i], lon[i], 900.0, max(spd[i], 0), brg[i], 3.0, 0.5))
    add(tg[i], struct.pack('<Bqq', 7, ns(tg[i]), int(round((t0 + tg[i])*1000))))
with open(out, 'wb') as f:
    for sec in sorted(recs):
        body = b''.join(recs[sec]); f.write(b'TKC1' + struct.pack('<II', len(body), zlib.crc32(body)) + body)
print(f'wrote {out}: {n} motion samples, {okg.sum()} GPS fixes, {os.path.getsize(out)/1e6:.1f} MB')
