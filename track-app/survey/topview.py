import sys, json, math, numpy as np
from scipy.spatial.transform import Rotation as R
from scipy.spatial import cKDTree
from PIL import Image, ImageDraw
C, U = [], []
rows = []
for line in open(sys.argv[1] + '/images.txt'):
    p = line.split()
    if len(p) >= 10 and p[-1].endswith('.jpg') and not line.startswith('#'):
        qw,qx,qy,qz,tx,ty,tz = map(float, p[1:8]); r = R.from_quat([qx,qy,qz,qw])
        rows.append((p[-1], -r.inv().apply([tx,ty,tz]), r.inv().apply([0,-1,0])))
rows.sort(); C = np.array([r[1] for r in rows]); U = np.array([r[2] for r in rows])
up = U.mean(0); up /= np.linalg.norm(up)
# fit plane normal from path, choose sign agreeing with camera-up
_,_,vt = np.linalg.svd(C - C.mean(0)); n = vt[2] * np.sign(vt[2] @ up)
e1 = vt[0] - (vt[0] @ n) * n; e1 /= np.linalg.norm(e1); e2 = np.cross(n, e1)
X = (C - C.mean(0)) @ np.c_[e1, e2]
print('camera-up vs plane normal angle (deg):', round(math.degrees(math.acos(min(1, abs(up @ n)))), 1))
# OSM main loop in metres
d = json.load(open(sys.argv[2])); lat0, lon0 = 12.8768, 77.7428
w = [e for e in d['elements'] if e['id'] == 956134919][0]['geometry']
O = np.array([((p['lon']-lon0)*111320*math.cos(math.radians(lat0)), (p['lat']-lat0)*111320) for p in w])
# resample OSM densely
seg = np.linalg.norm(np.diff(O, axis=0), axis=1); s = np.r_[0, np.cumsum(seg)]
ss = np.arange(0, s[-1], 1.0); Od = np.c_[np.interp(ss, s, O[:,0]), np.interp(ss, s, O[:,1])]
tree = cKDTree(Od)
best = None
for mirror in (1, -1):
    Y = X * [1, mirror]
    # scale guess: per-lap length -> 915 m; refine by search
    for scale_m in np.linspace(0.6, 1.4, 17):
        sc = scale_m * float(sys.argv[3])
        for ang in np.radians(np.arange(0, 360, 3)):
            c, s_ = math.cos(ang), math.sin(ang)
            Z = (Y @ np.array([[c, s_], [-s_, c]])) * sc
            Z = Z - Z.mean(0) + Od.mean(0)
            for it in range(8):  # ICP translation-only refine
                dd, ii = tree.query(Z); Z = Z + (Od[ii] - Z).mean(0)
            err = np.median(dd)
            if best is None or err < best[0]: best = (err, mirror, sc, math.degrees(ang), Z)
err, mirror, sc, ang, Z = best
print(f'best fit to OSM: median distance {err:.1f} m, mirror={mirror}, scale={sc:.2f} m/unit, rotation={ang:.0f} deg')
im = Image.new('RGB', (700, 700), 'white'); dr = ImageDraw.Draw(im)
P = lambda q: (350 + q[0]*2.4, 350 - q[1]*2.4)
dr.line([P(q) for q in Od], fill=(150,150,150), width=6)
dr.line([P(q) for q in Z], fill=(220,0,0), width=2)
dr.text((10,10), f'grey: OSM main loop; red: video path fitted (median {err:.1f} m, mirror={mirror})', fill='black')
im.save(sys.argv[4])
np.save(sys.argv[4] + '.npy', Z)
