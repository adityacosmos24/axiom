"""Edge repeatability between single-day surveys. usage: compare_days.py DIR day_A day_B [day_C ...]"""
import sys, itertools, numpy as np
from scipy.spatial import cKDTree

d = sys.argv[1]
days = {n: np.load(f'{d}/{n}.edges.npz') for n in sys.argv[2:]}


def rigid(P, Q, scale=False, iters=40):
    """Align point set P onto curve Q (nearest-point ICP). Returns transformed P, rotation degrees, shift, scale."""
    t = cKDTree(Q); X = P.copy(); Rt = np.eye(2); s_tot = 1.0
    for _ in range(iters):
        _, i = t.query(X); A, B = X, Q[i]; ma, mb = A.mean(0), B.mean(0)
        U, S, Vt = np.linalg.svd((B - mb).T @ (A - ma)); D = np.diag([1, np.sign(np.linalg.det(U @ Vt))]); Rm = U @ D @ Vt
        s = (S * np.diag(D)).sum() / ((A - ma) ** 2).sum() if scale else 1.0
        X = s * ((A - ma) @ Rm.T) + mb; Rt = Rm @ Rt; s_tot *= s
    return X, np.degrees(np.arctan2(Rt[1, 0], Rt[0, 0])), s_tot


def edge_dist(a, b, T):
    """Distance from a's measured edge points to b's edge curve (both sides), after transform T on b."""
    out = []
    for side, ok in (('left', 'okL'), ('right', 'okR')):
        pa = a[side][a[ok][: len(a[side])].astype(bool)]
        tb = cKDTree(T(b[side]))
        out.append(tb.query(pa)[0])
    return np.concatenate(out)


print('pair            | as placed: edge median / p90 | after rigid alignment: edge median / p90, shift, rotation | scale b vs a | width diff median')
for na, nb in itertools.combinations(days, 2):
    a, b = days[na], days[nb]
    raw = edge_dist(a, b, lambda X: X)
    # rigid alignment of b's centre onto a's centre, then apply the same to b's edges
    Cb = b['centre']; X, rot, _ = rigid(Cb, a['centre'])
    mb_, mx_ = Cb.mean(0), X.mean(0); th = np.radians(rot); Rm = np.array([[np.cos(th), -np.sin(th)], [np.sin(th), np.cos(th)]])
    T = lambda P: (P - mb_) @ Rm.T + mx_
    al = edge_dist(a, b, T)
    _, _, sc = rigid(Cb, a['centre'], scale=True)
    # width: nearest stations
    ib = cKDTree(T(Cb)).query(a['centre'])[1]
    both = a['measured'].astype(bool) & b['measured'][ib].astype(bool)
    dw = np.abs(2 * a['half'][both] - 2 * b['half'][ib][both])
    print(f'{na} vs {nb} | {np.median(raw):.2f} / {np.percentile(raw, 90):.2f} m | {np.median(al):.2f} / {np.percentile(al, 90):.2f} m, '
          f'shift {np.linalg.norm(mx_ - mb_):.2f} m, rotation {rot:+.2f} deg | x{sc:.4f} | {np.median(dw):.2f} m')
for n, x in days.items():
    print(f'{n}: width median {np.median(2 * x["half"]):.2f} m, measured at {100 * x["measured"].mean():.0f}% of stations, centre {np.linalg.norm(np.diff(x["centre"], axis=0), axis=1).sum():.1f} m')
