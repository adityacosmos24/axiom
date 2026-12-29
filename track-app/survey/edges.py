"""Track edges from projected road/not-road points.
usage: edges.py REF_TRACK_JSON OUT_PREFIX ground1.npz[,ground2.npz...] [GPS_FIT_JSON]"""
import sys, json, math, numpy as np
from scipy.ndimage import gaussian_filter, map_coordinates, median_filter, uniform_filter1d
ref, out, files = sys.argv[1], sys.argv[2], sys.argv[3].split(',')
gps = json.load(open(sys.argv[4])) if len(sys.argv) > 4 else None
lat0, lon0 = 12.8768, 77.7428; k = 111320.0; kc = k*math.cos(math.radians(lat0))
T = json.load(open(ref)); o = T['origin']
s2 = math.sin(math.radians(o[0]))**2; w = 1 - 0.00669437999014*s2; rn, rm = 6378137/math.sqrt(w), 6378137*(1-0.00669437999014)/w**1.5
def local_to_fit(C):
    lat = o[0] + np.degrees(C[:, 1]/rm); lon = o[1] + np.degrees(C[:, 0]/(rn*math.cos(math.radians(o[0]))))
    return np.c_[(lon-lon0)*kc, (lat-lat0)*k]
def fit_to_local(P):
    lat = lat0 + P[:, 1]/k; lon = lon0 + P[:, 0]/kc
    return np.c_[np.radians(lon-o[1])*rn*math.cos(math.radians(o[0])), np.radians(lat-o[0])*rm], lat, lon
def resample(P, step=0.5):
    Q = np.vstack([P, P[:1]]); s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(Q, axis=0), axis=1))]; n = int(round(s[-1]/step)); u = np.linspace(0, s[-1], n, endpoint=False)
    return np.c_[np.interp(u, s, Q[:, 0]), np.interp(u, s, Q[:, 1])]
import re, os
def load_ground(spec):   # "ground_SSSS.npz@k": camera-height correction k, applied about each point's camera
    f, k_ = (spec.split('@') + ['1'])[:2]; k_ = float(k_); D = np.load(f); xy_, rd = D['xy'].astype(float), D['road'].copy()
    if 'kerb' in D.files: rd |= D['kerb']                                   # kerbs are track surface
    if k_ != 1.0:
        s_ = re.search(r'(\d{4})\.npz', f).group(1); d_ = os.path.join(os.path.dirname(os.path.abspath(f)), f'../s{s_}')
        ids_ = np.array(sorted(int(l.split()[-1][1:5]) for l in open(d_ + '/txtf/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
        cam_ = np.load(d_ + '/fitf.png.npy')[np.searchsorted(ids_, D['frame'])]; xy_ = cam_ + k_*(xy_ - cam_)
    return xy_, rd
G_ = [load_ground(f) for f in files]
xy = np.concatenate([g[0] for g in G_]); road = np.concatenate([g[1] for g in G_])
G = 0.2; x0, y0 = xy.min(0) - 5; nx, ny = ((xy.max(0) - xy.min(0) + 10)/G).astype(int) + 1
ix = ((xy[:, 0]-x0)/G).astype(int); iy = ((xy[:, 1]-y0)/G).astype(int)
Rg = np.zeros((ny, nx)); Og = np.zeros((ny, nx)); np.add.at(Rg, (iy[road], ix[road]), 1); np.add.at(Og, (iy[~road], ix[~road]), 1)
Rs, Os = gaussian_filter(Rg, 1.5), gaussian_filter(Og, 1.5); N = Rs + Os; p = np.where(N > 0.05, Rs/np.maximum(N, 1e-9), np.nan)
np.save(out + '.prob.npy', np.nan_to_num(p, nan=-1)); json.dump({'x0': float(x0), 'y0': float(y0), 'cell': G}, open(out + '.prob.json', 'w'))
sample = lambda P: map_coordinates(np.nan_to_num(p, nan=-1), [(P[..., 1]-y0)/G, (P[..., 0]-x0)/G], order=1, cval=-1)
C = resample(local_to_fit(np.array(T['centre'], float)))
offs = np.arange(-14, 14.01, 0.1)
for it in range(3):
    t = np.roll(C, -1, 0) - np.roll(C, 1, 0); t /= np.linalg.norm(t, axis=1)[:, None]; nL = np.c_[-t[:, 1], t[:, 0]]   # left normal
    prof = sample(C[:, None, :] + offs[None, :, None]*nL[:, None, :])                                                  # (n, offsets)
    hd = np.unwrap(np.arctan2(t[:, 1], t[:, 0])); kap = uniform_filter1d((np.roll(hd, -4) - np.roll(hd, 4))/(8*0.5), 9, mode='wrap')   # left +
    capL = np.where(kap > 0, np.minimum(7.0, 0.85/np.maximum(kap, 1e-6)), 7.0); capR = np.where(kap < 0, np.minimum(7.0, 0.85/np.maximum(-kap, 1e-6)), 7.0)
    left, right = np.full(len(C), np.nan), np.full(len(C), np.nan)
    for i, pr in enumerate(prof):
        j0 = np.argmin(np.abs(offs)); win = np.arange(j0-30, j0+31); j = win[np.argmax(pr[win])]   # road seed within 3 m of the line
        if pr[j] < 0.5: continue
        a = j
        while a < len(offs)-1 and pr[a+1] >= 0.5 and offs[a+1] < capL[i]: a += 1
        b = j
        while b > 0 and pr[b-1] >= 0.5 and offs[b-1] > -capR[i]: b -= 1
        if a < len(offs)-1 and 0 <= pr[a+1] < 0.5: left[i] = offs[a] + 0.1*(pr[a]-0.5)/max(pr[a]-pr[a+1], 1e-6)
        if b > 0 and 0 <= pr[b-1] < 0.5: right[i] = offs[b] - 0.1*(pr[b]-0.5)/max(pr[b]-pr[b-1], 1e-6)
    idx = np.arange(len(C))
    def clean(v):   # drop junction / run-off excursions: far from the 30 m rolling median of that edge
        g = np.isfinite(v); f = np.interp(idx, idx[g], v[g], period=len(C)); m = median_filter(f, 61, mode='wrap')
        return np.where(g & (np.abs(v - m) < 1.0), v, np.nan)
    left, right = clean(left), clean(right)
    ok = np.isfinite(left) & np.isfinite(right) & (left - right > 4) & (left - right < 14)
    okL, okR = np.isfinite(left), np.isfinite(right)
    def fill(v, g):
        v = np.where(g, v, np.nan); v = np.interp(idx, idx[g], v[g], period=len(C))
        v = median_filter(v, 9, mode='wrap'); return uniform_filter1d(v, 7, mode='wrap')
    L, Rr = fill(left, okL), fill(right, okR)
    print(f'iter {it}: left edge measured at {okL.mean()*100:.0f}%, right {okR.mean()*100:.0f}%, both {ok.mean()*100:.0f}% of stations; width median {np.median(L-Rr):.2f} m (p10 {np.percentile(L-Rr,10):.2f}, p90 {np.percentile(L-Rr,90):.2f})')
    mid = (L + Rr)/2; C = resample(C + mid[:, None]*nL)
# final edges on the final centre line
t = np.roll(C, -1, 0) - np.roll(C, 1, 0); t /= np.linalg.norm(t, axis=1)[:, None]; nL = np.c_[-t[:, 1], t[:, 0]]
n = min(len(C), len(L)); C = C[:n]; L = L[:n]; Rr = Rr[:n]; nL = nL[:n]; ok = ok[:n]
half = (L - Rr)/2
np.savez(out + '.edges.npz', centre=C, left=C + L[:, None]*nL, right=C + Rr[:, None]*nL, half=half, measured=ok, okL=okL[:n], okR=okR[:n])
# rotate so the station nearest the old finish line is first, then convert to Axiom local metres
f0 = local_to_fit(np.array([[0.0, 0.0]]))[0]; s0 = int(np.argmin(np.linalg.norm(C - f0, axis=1)))
C, half, ok = np.roll(C, -s0, 0), np.roll(half, -s0), np.roll(ok, -s0)
open(out + '.s0', 'w').write(str(s0))
Lw, Rw = np.roll(C + L[:n, None]*nL, -s0, 0), np.roll(C + Rr[:n, None]*nL, -s0, 0)
if gps:   # place the map on the phone GPS fixes (rigid: rotation + translation, scale kept)
    Rg_, mv_, mg_ = np.array(gps['R']), np.array(gps['mv']), np.array(gps['mg']); g2 = lambda X: (Rg_ @ (X - mv_).T).T + mg_
    print(f'GPS placement moves the map by {np.round(g2(C[:1])[0] - C[0], 2)} m at the finish line')
    C, Lw, Rw = g2(C), g2(Lw), g2(Rw)
    o = None
Cl, lat, lon = fit_to_local(C) if not gps else (None, None, None)
if gps:   # new origin: the finish line itself
    lat = lat0 + C[:, 1]/k; lon = lon0 + C[:, 0]/kc; o = [float(lat[0]), float(lon[0])]
    s2 = math.sin(math.radians(o[0]))**2; w = 1 - 0.00669437999014*s2; rn, rm = 6378137/math.sqrt(w), 6378137*(1-0.00669437999014)/w**1.5
    Cl = np.c_[np.radians(lon-o[1])*rn*math.cos(math.radians(o[0])), np.radians(lat-o[0])*rm]
    T['origin'] = [round(o[0], 7), round(o[1], 7)]; T['shift_sd'] = 2.0
def kml_line(P, name, col):
    la, lo = lat0 + P[:, 1]/k, lon0 + P[:, 0]/kc
    pts = ' '.join(f'{b:.7f},{a:.7f},0' for a, b in zip(np.r_[la, la[:1]], np.r_[lo, lo[:1]]))
    return f'<Placemark><name>{name}</name><Style><LineStyle><color>{col}</color><width>2</width></LineStyle></Style><LineString><tessellate>1</tessellate><coordinates>{pts}</coordinates></LineString></Placemark>'
open(out + '.kml', 'w').write('<?xml version="1.0" encoding="UTF-8"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>Aruani Grid (measured edges)</name>'
    + kml_line(C, 'Centre', 'ff00ffff') + kml_line(Lw, 'Left edge', 'ffff0000') + kml_line(Rw, 'Right edge', 'ff0000ff')
    + f'<Placemark><name>Start/finish</name><Point><coordinates>{lon0 + C[0,0]/kc:.7f},{lat0 + C[0,1]/k:.7f},0</coordinates></Point></Placemark></Document></kml>')
length = np.linalg.norm(np.diff(np.vstack([Cl, Cl[:1]]), axis=0), axis=1).sum()
track = dict(T); track['centre'] = [[round(float(x), 3), round(float(y), 3)] for x, y in Cl]
track['half_width'] = [round(float(h), 2) for h in half]; track['sectors'] = [round(length/3, 1), round(2*length/3, 1)]; track['edge_sd'] = 0.5
json.dump(track, open(out + '.track.json', 'w'))
print(f'centre line {length:.1f} m, {len(Cl)} stations; half width {half.min():.2f}-{half.max():.2f} m (median {np.median(half):.2f}); measured at {ok.mean()*100:.0f}% of stations')
print(f'wrote {out}.track.json')
