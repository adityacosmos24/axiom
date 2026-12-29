import sys, json, numpy as np, matplotlib; matplotlib.use('Agg'); import matplotlib.pyplot as plt
pre, png = sys.argv[1], sys.argv[2]; p = np.load(pre + '.prob.npy'); g = json.load(open(pre + '.prob.json')); E = np.load(pre + '.edges.npz')
ext = [g['x0'], g['x0'] + p.shape[1]*g['cell'], g['y0'], g['y0'] + p.shape[0]*g['cell']]
pm = np.ma.masked_less(p, 0)
for name, box in [('full', None)] + [(f'z{i}', b) for i, b in enumerate(eval(sys.argv[3]) if len(sys.argv) > 3 else [])]:
    plt.figure(figsize=(16, 13) if box is None else (10, 10)); plt.imshow(pm, origin='lower', extent=ext, cmap='RdYlGn_r', vmin=0, vmax=1)
    for k, c in [('left', 'b'), ('right', 'c'), ('centre', 'k')]:
        P = np.vstack([E[k], E[k][:1]]); plt.plot(P[:, 0], P[:, 1], c, lw=0.8)
    if box: plt.xlim(box[0], box[1]); plt.ylim(box[2], box[3])
    plt.gca().set_aspect('equal'); plt.colorbar(shrink=0.6, label='P(road)'); plt.tight_layout(); plt.savefig(png.replace('.png', f'_{name}.png'), dpi=100); plt.close()
