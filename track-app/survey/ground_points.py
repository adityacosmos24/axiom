"""Projects road / not-road pixels of each frame onto the ground, in the OSM fitting frame (metres).
usage: ground_points.py SESSION_DIR TXT_MODEL FITTED_NPY OUT.npz [STEP] [MAX_FRAMES]"""
import sys, time, numpy as np, torch
from PIL import Image
from scipy.spatial.transform import Rotation as R
from scipy.spatial import cKDTree
from transformers import SegformerForSemanticSegmentation, SegformerImageProcessor
sd, txt, npy, out = sys.argv[1:5]; STEP = int(sys.argv[5]) if len(sys.argv) > 5 else 2; MAXF = int(sys.argv[6]) if len(sys.argv) > 6 else 10**9
W, H = 1024, 768
# camera intrinsics (OPENCV_FISHEYE at 1600x1200) scaled to the segmentation size
cam = [l.split() for l in open(txt + '/cameras.txt') if l.strip() and not l.startswith('#')][0]
fx, fy, cx, cy, k1, k2, k3, k4 = map(float, cam[4:12]); s = W / float(cam[2]); fx, fy, cx, cy = fx*s, fy*s, cx*s, cy*s
# camera poses
names, Rs, Cs = [], [], []
pts = {}
for l in open(txt + '/images.txt'):
    q = l.split()
    if len(q) >= 10 and q[-1].endswith('.jpg') and not l.startswith('#'):
        qw, qx, qy, qz, tx, ty, tz = map(float, q[1:8]); r = R.from_quat([qx, qy, qz, qw]).as_matrix()
        names.append(q[-1]); Rs.append(r); Cs.append(-r.T @ np.array([tx, ty, tz]))
o = np.argsort(names); names = [names[i] for i in o]; Rs = np.array(Rs)[o]; Cs = np.array(Cs)[o]
up = np.array([R_.T @ np.array([0, -1, 0]) for R_ in Rs]).mean(0); up /= np.linalg.norm(up)
# similarity: model plane coordinates -> fitted 2D frame (metres), from the camera centres
Z = np.load(npy)
_, _, vt = np.linalg.svd(Cs - Cs.mean(0)); n = vt[2]*np.sign(vt[2] @ up); e1 = vt[0] - (vt[0] @ n)*n; e1 /= np.linalg.norm(e1); e2 = np.cross(n, e1)
A = (Cs - Cs.mean(0)) @ np.c_[e1, e2]
mA, mZ = A.mean(0), Z.mean(0); U, S_, Vt = np.linalg.svd((Z - mZ).T @ (A - mA)); D = np.diag([1, np.sign(np.linalg.det(U @ Vt))])
Rot = U @ D @ Vt; scale = np.trace(np.diag(S_) @ D) / ((A - mA)**2).sum()
fitres = np.linalg.norm((scale*(Rot @ (A - mA).T)).T + mZ - Z, axis=1)
print(f'similarity: scale {scale:.3f} m/unit, camera fit residual median {np.median(fitres):.3f} m')
to2d = lambda X: (scale*(Rot @ (((X - Cs.mean(0)) @ np.c_[e1, e2]) - mA).T)).T + mZ
# camera height above the road, from 3D points just below the camera path
P3 = []
for l in open(txt + '/points3D.txt'):
    if l.startswith('#'): continue
    q = l.split(); P3.append([float(q[1]), float(q[2]), float(q[3])])
P3 = np.array(P3); tree = cKDTree(((Cs - Cs.mean(0)) @ np.c_[e1, e2]))
dh, j = tree.query((P3 - Cs.mean(0)) @ np.c_[e1, e2]); rel = ((P3 - Cs[j]) @ n)[dh*scale < 6]   # points within 6 m (horizontally) of the path
hist, edges = np.histogram(rel*scale, bins=np.arange(-3, -0.2, 0.02)); hcam = -edges[np.argmax(hist)] - 0.01   # the road, not barriers at camera height (17 Oct)
print(f'camera height above road: {hcam:.2f} m (from {len(rel)} nearby 3D points)')
hcam_u = hcam/scale
# segmentation model
name = 'nvidia/segformer-b5-finetuned-ade-640-640'
proc = SegformerImageProcessor.from_pretrained(name); model = SegformerForSemanticSegmentation.from_pretrained(name).to('mps').eval()
lab = {v: k for k, v in model.config.id2label.items()}
ROAD = [lab['road']]; OFF = [lab[c] for c in ('grass', 'earth', 'sand', 'field', 'dirt track', 'sidewalk', 'floor', 'path', 'plant', 'water') if c in lab]
# pixel rays (fisheye: theta_d = theta(1 + k1 t^2 + k2 t^4 + k3 t^6 + k4 t^8)), every 4th pixel
vv, uu = np.mgrid[2:H:4, 2:W:4]; xd, yd = (uu - cx)/fx, (vv - cy)/fy; rd = np.hypot(xd, yd); th = rd.copy()
for _ in range(20):
    f = th*(1 + k1*th**2 + k2*th**4 + k3*th**6 + k4*th**8) - rd; fp = 1 + 3*k1*th**2 + 5*k2*th**4 + 7*k3*th**6 + 9*k4*th**8; th -= f/fp
sc = np.where(rd > 1e-9, np.sin(th)/np.maximum(rd, 1e-9), 1.0); rays = np.stack([xd*sc, yd*sc, np.cos(th)], -1)   # camera frame
X_all, L_all, F_all, K_all = [], [], [], []
t0 = time.time(); idx = list(range(0, len(names), STEP))[:MAXF]
for c, i in enumerate(idx):
    im = Image.open(f'{sd}/images/{names[i]}').convert('RGB').resize((W, H))
    with torch.no_grad():
        x = proc(images=im, return_tensors='pt', do_resize=False)['pixel_values'].to('mps')
        lg = torch.nn.functional.interpolate(model(pixel_values=x).logits, size=(H, W), mode='bilinear', align_corners=False)
        pred = lg.argmax(1)[0].cpu().numpy()[2:H:4, 2:W:4]
    a = np.asarray(im, float)[2:H:4, 2:W:4]/255; mx, mn = a.max(-1), a.min(-1); white = ((mx - mn)/np.maximum(mx, 1e-6) < 0.18) & (mx > 0.78)
    road = np.isin(pred, ROAD) & ~white; off = np.isin(pred, OFF) | (np.isin(pred, ROAD) & white)
    d = rays @ Rs[i]                     # world-frame ray directions (R^T d as row vectors)
    down = -(d @ n); ok = (road | off) & (down > 0.02)
    sdist = hcam_u/np.where(ok, down, 1); G = Cs[i] + sdist[..., None]*d - hcam_u*0     # hit point on the plane hcam below the camera
    G = G - ((G - Cs[i]) @ n)[..., None]*0         # (already on the plane by construction)
    horiz = np.linalg.norm(((G - Cs[i]) - ((G - Cs[i]) @ n)[..., None]*n), axis=-1)*scale
    keep = ok & (horiz > 2.5) & (horiz < 15)
    X_all.append(to2d(G[keep]).astype(np.float32)); L_all.append(road[keep]); K_all.append((np.isin(pred, ROAD) & white)[keep]); F_all.append(np.full(keep.sum(), int(names[i][1:5]), np.int32))
    if c % 50 == 0: print(f'{c+1}/{len(idx)} frames, {time.time()-t0:.0f} s', flush=True)
np.savez_compressed(out, xy=np.concatenate(X_all), road=np.concatenate(L_all), frame=np.concatenate(F_all), kerb=np.concatenate(K_all), hcam=hcam, scale=scale)
print(f'done: {sum(len(x) for x in X_all)} ground points from {len(idx)} frames in {time.time()-t0:.0f} s')
