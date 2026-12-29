import sys, os, numpy as np
from scipy.ndimage import gaussian_filter
s = sys.argv[1]; D = np.load(f'ground_{s}.npz'); xy, road, fr = D['xy'], D['road'], D['frame']; h0 = float(D['hcam'])
d = os.path.join(os.environ.get('SURVEY_DIR', '..'), f's{s}'); ids = np.array(sorted(int(l.split()[-1][1:5]) for l in open(d + '/txtf/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
Z = np.load(d + '/fitf.png.npy'); cam = Z[np.searchsorted(ids, fr)]; off = xy - cam; rng = np.linalg.norm(off, axis=1)
def grid(P, m, G=0.2):
    x0, y0 = -130, -120; ix = ((P[:, 0]-x0)/G).astype(int); iy = ((P[:, 1]-y0)/G).astype(int); R = np.zeros((1100, 1100)); O = np.zeros_like(R)
    np.add.at(R, (iy[m & road], ix[m & road]), 1); np.add.at(O, (iy[m & ~road], ix[m & ~road]), 1); R, O = gaussian_filter(R, 1.5), gaussian_filter(O, 1.5)
    return np.where(R + O > 0.3, R/np.maximum(R+O, 1e-9), np.nan)
near, far = (rng > 2.5) & (rng < 7), (rng > 9) & (rng < 15)
print(f'session {s}: estimated camera height {h0:.2f} m')
for k in np.arange(0.85, 1.31, 0.05):
    P = cam + k*off; pn, pf = grid(P, near), grid(P, far); pa = grid(P, near | far | True)
    both = np.isfinite(pn) & np.isfinite(pf) & (np.abs(pa - 0.5) < 0.45)   # cells near an edge
    dis = np.abs(pn[both] - pf[both]).mean(); sharp = np.nanmean(np.abs(pa - 0.5))
    print(f'  height {k*h0:.3f} m (x{k:.2f}): near/far disagreement {dis:.4f}, sharpness {sharp:.4f}')
