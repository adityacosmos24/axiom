"""Fit the video map (OSM fitting frame) to the phone GPS fixes from the Google timeline."""
import json, math, numpy as np, os
from datetime import datetime
W = os.environ.get('SURVEY_DIR', os.getcwd()); LAT, LON = 12.8768, 77.7428; kc = 111320*math.cos(math.radians(LAT))
P = [o for o in json.load(open(W + '/gps/aruani_points.json')) if o['src'] == 'raw' and o['source'] == 'GPS' and o['acc'] <= 5]
S = {k: (v['start'], f"{W}/s{k}") for k, v in json.load(open(f'{W}/sessions.json')).items() if v.get('gps', True)}   # local, not in the repo
data = {}
for s, (start, d) in S.items():
    ids = np.array(sorted(int(l.split()[-1][1:5]) for l in open(d + '/txtf/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
    Z = np.load(d + '/fitf.png.npy'); tv = (ids - 1)/3.0
    t0 = datetime.fromisoformat(start).timestamp()
    g = [o for o in P if o['t'][:10] == start[:10]]
    tg = np.array([datetime.fromisoformat(o['t']).timestamp() - t0 for o in g])
    G = np.array([[(o['lon']-LON)*kc, (o['lat']-LAT)*111320] for o in g]); spd = np.array([o['spd'] for o in g]); acc = np.array([o['acc'] for o in g])
    def at(t):   # video position at video time t, only where registered frames are close together
        k = np.searchsorted(tv, t); ok = (k > 0) & (k < len(tv)); k = np.clip(k, 1, len(tv)-1)
        ok &= (tv[k] - tv[k-1]) < 1.01; f = (t - tv[k-1])/np.maximum(tv[k]-tv[k-1], 1e-9)
        return Z[k-1] + (Z[k]-Z[k-1])*f[:, None], ok
    def vspeed(t): a, _ = at(t - 0.5); b, _ = at(t + 0.5); return np.linalg.norm(b - a, axis=1)
    best = None
    for dt in np.arange(-600, 600, 0.25):
        V, ok = at(tg - dt); ok &= spd > 3            # moving fixes only for the clock search
        if ok.sum() < 8: continue
        sh = (G[ok] - V[ok]).mean(0); r = np.sqrt((((V[ok] + sh) - G[ok])**2).sum(1).mean())
        if best is None or r < best[0]: best = (r, dt, sh, ok.sum())
    r, dt0, sh, n = best
    for dt in np.arange(dt0 - 0.5, dt0 + 0.5, 0.02):
        V, ok = at(tg - dt); ok &= spd > 3; s2 = (G[ok] - V[ok]).mean(0); r2 = np.sqrt((((V[ok] + s2) - G[ok])**2).sum(1).mean())
        if r2 < r: r, dt0, sh = r2, dt, s2
    V, ok = at(tg - dt0); vs = vspeed(tg - dt0)
    print(f'{s}: clock offset phone-camera {dt0:+.2f} s; {ok.sum()} fixes inside the video ({(ok & (spd>3)).sum()} moving); shift {sh.round(2)} m, rms {r:.2f} m')
    print(f'      speed check (GPS vs video, moving): median |diff| {np.median(np.abs(spd - vs)[ok & (spd>3)]):.2f} m/s, GPS mean {spd[ok&(spd>3)].mean():.2f} video mean {vs[ok&(spd>3)].mean():.2f}')
    data[s] = (G[ok], V[ok], acc[ok], spd[ok], tg[ok], dt0)
G = np.vstack([v[0] for v in data.values()]); V = np.vstack([v[1] for v in data.values()])
def fit(V, G, scale):
    mv, mg = V.mean(0), G.mean(0); U, Sg, Vt = np.linalg.svd((G-mg).T @ (V-mv)); D = np.diag([1, np.sign(np.linalg.det(U @ Vt))]); Rm = U @ D @ Vt
    c = np.trace(np.diag(Sg) @ D)/((V-mv)**2).sum() if scale else 1.0
    return lambda X: c*(Rm @ (X - mv).T).T + mg, c, math.degrees(math.atan2(Rm[1, 0], Rm[0, 0]))
for scale in (False, True):
    f, c, ang = fit(V, G, scale); e = np.linalg.norm(f(V) - G, axis=1)
    # leave-one-out: how well the transform predicts a fix it never saw
    loo = [np.linalg.norm(fit(np.delete(V, i, 0), np.delete(G, i, 0), scale)[0](V[i:i+1])[0] - G[i]) for i in range(len(G))]
    print(f'joint {"similarity" if scale else "rigid"}: rotation {ang:+.2f} deg, scale {c:.4f}, translation {(f(np.zeros((1,2)))[0]).round(2)} m; residual median {np.median(e):.2f} m, rms {np.sqrt((e**2).mean()):.2f} m; leave-one-out median {np.median(loo):.2f} m')
f, c, ang = fit(V, G, False)
mv, mg = V.mean(0), G.mean(0); U, Sg, Vt = np.linalg.svd((G-mg).T @ (V-mv)); D = np.diag([1, np.sign(np.linalg.det(U @ Vt))]); Rm = U @ D @ Vt
# uncertainty of the shift: bootstrap
rng = np.random.default_rng(0); bs = []
for _ in range(500):
    i = rng.integers(0, len(G), len(G)); fb = fit(V[i], G[i], False)[0]; bs.append(fb(np.array([[0.0, 0.0]]))[0] - f(np.array([[0.0, 0.0]]))[0])
print(f'bootstrap 1-sigma of the map position: {np.std(np.array(bs), axis=0).round(2)} m (east, north)')
json.dump({'R': Rm.tolist(), 'mv': mv.tolist(), 'mg': mg.tolist(), 'clock': {k: v[5] for k, v in data.items()},
           'fixes': [{'session': k, 'gps': g.tolist(), 'video': vv.tolist(), 'acc': a.tolist(), 'speed': sp.tolist(), 't': t.tolist()} for k, (g, vv, a, sp, t, _) in data.items()]},
          open(W + '/gps/gps_fit.json', 'w'), indent=1)
