import sys, json, math, numpy as np
# usage: build_track.py TXT_MODEL[,TXT2...] FITTED_NPY[,NPY2...] GATE_X GATE_Y OUT_PREFIX   (several sessions, all fitted to the OSM frame)
txts, npys, gx, gy, out = sys.argv[1].split(','), sys.argv[2].split(','), float(sys.argv[3]), float(sys.argv[4]), sys.argv[5]
lat0, lon0 = 12.8768, 77.7428                       # origin of the OSM fitting frame (equirectangular, 111320 m/deg)
laps = []
for txt, npy in zip(txts, npys):
    ids = np.array(sorted(int(l.split()[-1][1:5]) for l in open(txt+'/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
    Z = np.load(npy); t = (ids-1)/3.0
    # crossings of the start/finish line (same rule as laps_gate.py)
    cross = []
    for k in range(len(Z)-1):
        if ids[k+1]-ids[k] > 3: continue
        a, b = Z[k], Z[k+1]; da, db = a[0]-gx, b[0]-gx
        if da != db and (da*db < 0 or db == 0) and abs((a[1]+b[1])/2-gy) < 12:
            f = da/(da-db); cross.append((t[k]+f*(t[k+1]-t[k]), int(np.sign(b[0]-a[0])), a+f*(b-a)))
    main = max(set(c[1] for c in cross), key=[c[1] for c in cross].count)
    cr = [c for c in cross if c[1] == main]
    M = 1700
    def resample(P, n):
        s = np.r_[0, np.cumsum(np.linalg.norm(np.diff(P, axis=0), axis=1))]; u = np.linspace(0, s[-1], n, endpoint=False)
        return np.c_[np.interp(u, s, P[:,0]), np.interp(u, s, P[:,1])], s[-1]
    for (ta, _, pa), (tb, _, pb) in zip(cr, cr[1:]):
        m = (t > ta) & (t < tb); idx = np.where(m)[0]
        if len(idx) < 100 or np.max(np.diff(ids[idx])) > 6: continue   # skip laps with long gaps
        P = np.vstack([pa, Z[idx], pb]); R_, L = resample(P, M); laps.append(R_)
laps = np.array(laps); mean = laps.mean(0)
# refine: project every lap onto the mean by nearest point, average residual offsets, smooth
from scipy.spatial import cKDTree
from scipy.ndimage import uniform_filter1d
for it in range(3):
    tree = cKDTree(mean); acc = np.zeros_like(mean); cnt = np.zeros(M)
    for Lp in laps:
        _, j = tree.query(Lp); np.add.at(acc, j, Lp); np.add.at(cnt, j, 1)
    ok = cnt > 0; mean[ok] = acc[ok]/cnt[ok][:,None]
    mean = np.c_[uniform_filter1d(mean[:,0], 9, mode='wrap'), uniform_filter1d(mean[:,1], 9, mode='wrap')]
    mean, _ = resample(np.vstack([mean, mean[:1]]), M)
spread = np.median([np.median(cKDTree(Lp).query(mean)[0]) for Lp in laps])
# metres in the fitting frame -> lat/lon -> Axiom local metres (track.rs to_local, WGS-84) around the finish line
lat = lat0 + mean[:,1]/111320.0; lon = lon0 + mean[:,0]/(111320.0*math.cos(math.radians(lat0)))
o = [float(lat[0]), float(lon[0])]
s2 = math.sin(math.radians(o[0]))**2; w = 1 - 0.00669437999014*s2
rn, rm = 6378137/math.sqrt(w), 6378137*(1-0.00669437999014)/w**1.5
X = np.radians(lon-o[1])*rn*math.cos(math.radians(o[0])); Y = np.radians(lat-o[0])*rm
C = np.c_[X, Y]; seg = np.linalg.norm(np.diff(np.vstack([C, C[:1]]), axis=0), axis=1); length = seg.sum()
track = {"name": "Aruani Grid", "origin": [round(o[0], 7), round(o[1], 7)],
         "centre": [[round(float(x), 3), round(float(y), 3)] for x, y in C],
         "half_width": [4.5]*M, "sectors": [round(length/3, 1), round(2*length/3, 1)],
         "shift_sd": 3.0, "edge_sd": 1.5}
# checks mirroring track.rs from_json
assert len(track["centre"]) >= 20 and len(track["half_width"]) == len(track["centre"])
assert all(math.isfinite(v) for p in track["centre"] for v in p) and 50 <= length < 100000
json.dump(track, open(out + '.track.json', 'w'))
coords = ' '.join(f'{lo:.7f},{la:.7f},0' for la, lo in zip(np.r_[lat, lat[:1]], np.r_[lon, lon[:1]]))
open(out + '.kml', 'w').write(f'''<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>Aruani Grid (from video)</name>
<Style id="l"><LineStyle><color>ff0000ff</color><width>3</width></LineStyle></Style>
<Placemark><name>Centre line</name><styleUrl>#l</styleUrl><LineString><tessellate>1</tessellate><coordinates>{coords}</coordinates></LineString></Placemark>
<Placemark><name>Finish</name><Point><coordinates>{o[1]:.7f},{o[0]:.7f},0</coordinates></Point></Placemark>
</Document></kml>''')
print(f'{len(laps)} laps averaged; lap-to-mean spread (median) {spread:.2f} m; centre line {length:.0f} m, {M} points')
print(f'finish line at {o[0]:.6f} N, {o[1]:.6f} E; wrote {out}.track.json and {out}.kml')
