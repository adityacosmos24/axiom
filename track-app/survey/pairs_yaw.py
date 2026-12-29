import sys, os, numpy as np
img_dir, yaw_npy, t0, fps, out = sys.argv[1], sys.argv[2], float(sys.argv[3]), float(sys.argv[4]), sys.argv[5]
ims = sorted(os.listdir(img_dir)); n = len(ims)
Y = np.load(yaw_npy); t = t0 + np.arange(n) / fps
yaw = np.interp(t, Y[:, 0], Y[:, 1])
pairs = set()
for i in range(n):
    for j in range(i + 1, min(n, i + 21)): pairs.add((i, j))
turns = (yaw - yaw[i]) / (2 * np.pi)
for i in range(n):
    dturn = (yaw - yaw[i]) / (2 * np.pi); dt = t - t[i]
    for k in (1, 2, 3):
        ok = (np.abs(dturn - k) < 40 / 360) & (dt > k * 45) & (dt < k * 85)
        js = np.where(ok)[0]
        # keep at most 12 evenly spaced candidates per lap offset
        if len(js) > 12: js = js[np.linspace(0, len(js) - 1, 12).astype(int)]
        for j in js:
            if j > i: pairs.add((i, j))
open(out, 'w').write('\n'.join(f'{ims[a]} {ims[b]}' for a, b in sorted(pairs)))
print(n, 'images', len(pairs), 'pairs')
