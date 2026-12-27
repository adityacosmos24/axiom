"""Whole-session solver. It follows the phone's full 3D rotation, so it needs no mount and no known phone position.

Unknowns at 10 Hz: position, velocity, rotation. Slowly changing: sensor bias, GPS shift. One value: GPS delay.
Every measurement is a residual divided by its expected error; Gauss-Newton minimises the sum of squares.
"""
import numpy as np
import scipy.sparse as sp
from scipy.sparse.linalg import splu
from scipy.spatial.transform import Rotation as Rot
from track import G

GV = np.array([0, 0, -G])
# Expected GPS quality per source: shift, drift per sqrt(s), jitter, speed noise
NOISE = {"pocket": (2.5, .25, 1.0, .25), "mount": (2.0, .18, .7, .18), "rx25": (.6, .06, .10, .06)}


def skew(v):
    o = np.zeros(v.shape[:-1])
    return np.stack([np.stack([o, -v[..., 2], v[..., 1]], -1), np.stack([v[..., 2], o, -v[..., 0]], -1),
                     np.stack([-v[..., 1], v[..., 0], o], -1)], -2)


def preintegrate(acc, gyr, ba, bg, m, dt):
    """Combine m IMU samples per node interval, for all intervals at once."""
    k = len(ba)
    dR, dv, dp = np.tile(np.eye(3), (k, 1, 1)), np.zeros((k, 3)), np.zeros((k, 3))
    Jv, Jp = np.zeros((k, 3, 3)), np.zeros((k, 3, 3))
    A, W = acc[:k * m].reshape(k, m, 3), gyr[:k * m].reshape(k, m, 3)
    for i in range(m):
        half = dR @ Rot.from_rotvec((W[:, i] - bg) * dt / 2).as_matrix()
        a = np.einsum("kij,kj->ki", half, A[:, i] - ba)
        dp += dv * dt + .5 * a * dt * dt
        dv += a * dt
        Jp += Jv * dt + .5 * half * dt * dt
        Jv += half * dt
        dR = dR @ Rot.from_rotvec((W[:, i] - bg) * dt).as_matrix()
    return dR, dv, dp, Jv, Jp


def initial_rotation(s, still, nodes_t, m, dt):
    """Gravity gives tilt, GPS speed changes give direction, then a slow correction limits gyro drift."""
    bg = s["gyr"][still].mean(0) if still.sum() > 200 else np.zeros(3)
    f0 = s["acc"][:200].mean(0)
    R0 = Rot.align_vectors([[0, 0, 1]], [f0 / np.linalg.norm(f0)])[0]
    n = len(nodes_t)
    dR, dv, *_ = preintegrate(s["acc"], s["gyr"], np.zeros((n - 1, 3)), np.tile(bg, (n - 1, 1)), m, dt)
    T = m * dt
    gv = np.stack([np.interp(nodes_t, s["gps_t"], s["gps_v"][:, i]) for i in range(2)], 1)
    ga = np.gradient(gv, T, axis=0)

    def run(R, gain):
        out = np.empty((n, 3, 3)); out[0] = R
        err = np.zeros(3)
        for i in range(n - 1):
            f = R @ dv[i] / T
            err = .9 * err + .1 * np.cross(f, [ga[i, 0], ga[i, 1], G]) / G ** 2
            R = Rot.from_rotvec(gain * err).as_matrix() @ R @ dR[i]
            out[i + 1] = R
        return out
    Rs = run(R0.as_matrix(), 0)
    fw = np.einsum("kij,kj->ki", Rs[:-1], dv)[:, :2]
    use = slice(0, min(n - 1, int(60 / T)))
    dg = np.gradient(gv, axis=0)[:-1]
    # compare over 1 s blocks, since GPS is slow
    b = int(round(1 / T)); box = np.ones(b)
    z = np.convolve((fw[use] @ [1, 1j]), box, "same")
    q = np.convolve((dg[use] @ [1, 1j]), box, "same")
    yaw = np.angle(np.sum(q * z.conj()))
    return run(Rot.from_rotvec([0, 0, yaw]).as_matrix() @ R0.as_matrix(), .04), bg


def solve(s, track=None, node_dt=.1, iters=20, want_cov=True, edge=(2.0, 1.2, True)):
    t, dt = s["t"], float(np.median(np.diff(s["t"])))
    m = int(round(node_dt / dt)); T = m * dt
    n = (len(t) - 1) // m + 1
    nt = t[0] + np.arange(n) * T
    shift, drift, jit, vsig = NOISE[s["kind"]]
    gt, gx, gv = s["gps_t"], s["gps_xy"], s["gps_v"]
    ok = (gt > nt[1]) & (gt < nt[-2] - .2)
    gt, gx, gv = gt[ok], gx[ok], gv[ok]
    if s["kind"] == "rx25":  # neighbouring fixes share their errors
        jit, vsig = jit * 1.5, vsig * 1.5
    spd = np.interp(t, gt, np.hypot(*gv.T))
    still = np.zeros(len(t), bool)
    first = np.argmax(spd > 1.0)
    still[:max(0, first - int(1.5 / dt))] = True

    KB, KG = 30.0, 10.0  # seconds between bias and GPS-shift knots
    nb, ng = int(nt[-1] // KB) + 1, int(nt[-1] // KG) + 2
    P0, V0, TH = 0, 3, 6
    oB, oG = 9 * n, 9 * n + 6 * nb
    oD = oG + 2 * ng
    N = oD + 1
    R, bg0 = initial_rotation(s, still, nt, m, dt)
    P = np.stack([np.interp(nt, gt, gx[:, 0]), np.interp(nt, gt, gx[:, 1]), 0 * nt], 1)
    V = np.stack([np.interp(nt, gt, gv[:, 0]), np.interp(nt, gt, gv[:, 1]), 0 * nt], 1)
    ba, bg = np.zeros((nb, 3)), np.tile(bg0, (nb, 1))
    B, delay = np.zeros((ng, 2)), 0.0
    ib = np.minimum((nt[:-1] // KB).astype(int), nb - 1)
    a, b = np.arange(n - 1), np.arange(1, n)
    zn = np.where(np.interp(nt, t, still.astype(float)) > .99)[0]
    I3 = np.eye(3)
    H = None
    for it in range(iters):
        rows, cols, vals, res = [], [], [], []
        cnt = 0

        def add(r, blocks, sig, robust=None):
            """r: (k,d); blocks: list of (first column (k,), J (k,d,c)); sig: scalar or (d,)"""
            nonlocal cnt
            k, d = r.shape
            w = np.broadcast_to(1 / np.asarray(sig, float), (k, d)).copy()
            if robust:
                e = np.linalg.norm(r * w, axis=1, keepdims=True)
                w *= np.sqrt(np.minimum(1, robust / np.maximum(e, 1e-9)))
            ri = cnt + np.arange(k * d).reshape(k, d)
            for c0, J in blocks:
                J = np.broadcast_to(J, (k, d, J.shape[-1]))
                c = J.shape[-1]
                rows.append(np.repeat(ri[:, :, None], c, 2).ravel())
                cols.append(np.broadcast_to((np.asarray(c0)[:, None] + np.arange(c))[:, None], (k, d, c)).ravel())
                vals.append((J * w[:, :, None]).ravel())
            res.append((r * w).ravel())
            cnt += k * d

        dR, dv, dp, Jv, Jp = preintegrate(s["acc"], s["gyr"], ba[ib], bg[ib], m, dt)
        Rt = R[a].transpose(0, 2, 1)
        rel = Rt @ R[b]
        cb, cg = oB + 6 * ib, oB + 6 * ib + 3
        add(Rot.from_matrix(dR.transpose(0, 2, 1) @ rel).as_rotvec(),
            [(9 * a + TH, -rel.transpose(0, 2, 1)), (9 * b + TH, I3[None]), (cg, I3[None] * T)], .0025)
        u = np.einsum("kij,kj->ki", Rt, V[b] - V[a] - GV * T)
        add(u - dv, [(9 * a + TH, skew(u)), (9 * a + V0, -Rt), (9 * b + V0, Rt), (cb, Jv)], .025)
        u = np.einsum("kij,kj->ki", Rt, P[b] - P[a] - V[a] * T - .5 * GV * T * T)
        add(u - dp, [(9 * a + TH, skew(u)), (9 * a + P0, -Rt), (9 * a + V0, -Rt * T), (9 * b + P0, Rt), (cb, Jp)], .003)

        # GPS position and speed, seen "delay" seconds late, position moved by a slowly changing shift
        tq = gt - delay
        j = np.clip(((tq - nt[0]) / T).astype(int), 0, n - 2)
        h = ((tq - nt[j]) / T)[:, None]
        hv = V[j] * (1 - h) + V[j + 1] * h
        # position between nodes: straight blend plus the curvature term
        hp = P[j] * (1 - h) + P[j + 1] * h - .5 * T * h * (1 - h) * (V[j + 1] - V[j])
        acc = (V[j + 1] - V[j]) / T
        g = np.clip((gt / KG).astype(int), 0, ng - 2); q = (gt / KG - g)[:, None]
        E = np.eye(2)[None]; E3 = np.eye(2, 3)[None]; hh, qq = h[:, :, None], q[:, :, None]
        cv = .5 * T * hh * (1 - hh)
        big = 4.0 if it > 2 else None
        add(hp[:, :2] + B[g] * (1 - q) + B[g + 1] * q - gx,
            [(9 * j, E3 * (1 - hh)), (9 * j + 9, E3 * hh), (9 * j + V0, E3 * cv), (9 * j + 9 + V0, -E3 * cv),
             (oG + 2 * g, E * (1 - qq)), (oG + 2 * g + 2, E * qq), (np.full(len(gt), oD), -hv[:, :2, None])], jit, big)
        add(hv[:, :2] - gv, [(9 * j + V0, E3 * (1 - hh)), (9 * j + 9 + V0, E3 * hh),
                             (np.full(len(gt), oD), -acc[:, :2, None])], vsig, big)

        # weak expectations
        add(B[:1], [(np.array([oG]), E)], shift)
        gi = np.arange(ng - 1)
        add(np.diff(B, axis=0), [(oG + 2 * gi, -E), (oG + 2 * gi + 2, E)], drift * np.sqrt(KG))
        add(np.array([[delay - .05]]), [(np.array([oD]), np.ones((1, 1, 1)))], .05)
        add(np.hstack([ba[:1], bg[:1] - bg0]), [(np.array([oB]), np.eye(6)[None])], [.15] * 3 + [.004] * 3)
        if nb > 1:
            bi = np.arange(nb - 1)
            add(np.hstack([np.diff(ba, axis=0), np.diff(bg, axis=0)]),
                [(oB + 6 * bi, -np.eye(6)[None]), (oB + 6 * bi + 6, np.eye(6)[None])], [.03] * 3 + [.0015] * 3)
        if len(zn):
            add(V[zn], [(9 * zn + V0, I3[None])], .03)
        if track is None:
            add(P[:, 2:], [(9 * np.arange(n), np.array([[[0, 0, 1.]]]))], 3.0)
        else:
            sm, off = track.project(P[:, :2])
            hd = track.heading(sm)
            all_ = np.arange(n)
            add((P[:, 2] - track.elevation(sm))[:, None], [(9 * all_, np.array([[[0, 0, 1.]]]))], .3)
            if it > 2:  # track edge: a strong hint, but a robust one so real off-track moments survive
                over = np.abs(off) - (track.half_width - .6)
                o = np.where(over > 0)[0]
                nx = np.sign(off[o])[:, None] * np.stack([-np.sin(hd[o]), np.cos(hd[o]), 0 * hd[o]], 1)
                es, er, fade = edge
                sg = es * (1 + (over[o] / er) ** 2) if fade and it > 5 else np.full(len(o), es)
                add(over[o, None], [(9 * o, nx[:, None])], sg[:, None], None if fade and it > 5 else er / es)

        J = sp.csc_matrix((np.concatenate(vals), (np.concatenate(rows), np.concatenate(cols))), (cnt, N))
        H = (J.T @ J).tocsc() + sp.identity(N, format="csc") * 1e-9
        lu = splu(H, permc_spec="MMD_AT_PLUS_A", options=dict(SymmetricMode=True), diag_pivot_thresh=0.0)
        x = -lu.solve(J.T @ np.concatenate(res))
        X = x[:9 * n].reshape(n, 9)
        P, V = P + X[:, :3], V + X[:, 3:6]
        R = R @ Rot.from_rotvec(X[:, 6:9]).as_matrix()
        xb = x[oB:oG].reshape(nb, 6)
        ba, bg = ba + xb[:, :3], bg + xb[:, 3:]
        B, delay = B + x[oG:oD].reshape(ng, 2), delay + x[oD]
        if it > 5 and np.abs(X[:, :2]).max() < .005:
            break
    wz = np.einsum("kij,kj->ki", R[:-1], np.add.reduceat(s["gyr"][:(n - 1) * m], np.arange(0, (n - 1) * m, m)) / m - bg[ib])[:, 2]
    out = dict(t=nt, p=P, v=V, R=R, wz=np.r_[wz, wz[-1]], delay=delay, shift=B, iterations=it + 1)
    if want_cov:  # expected position error (one sigma) once a second
        k = np.arange(0, n, 10)
        sig = np.empty(len(k))
        for c in range(0, len(k), 64):
            kk = k[c:c + 64]
            rhs = np.zeros((N, 2 * len(kk)))
            for i, q in enumerate(kk):
                rhs[9 * q, 2 * i] = rhs[9 * q + 1, 2 * i + 1] = 1
            y = lu.solve(rhs)
            for i, q in enumerate(kk):
                sig[c + i] = np.sqrt((y[9 * q, 2 * i] + y[9 * q + 1, 2 * i + 1]) / 2)
        out["sigma"] = np.interp(np.arange(n), k, sig)
    return out


def dense(sol, tq):
    """Smooth position and velocity at any time, from the 10 Hz result."""
    from scipy.interpolate import CubicHermiteSpline
    c = CubicHermiteSpline(sol["t"], sol["p"][:, :2], sol["v"][:, :2])
    return c(tq), c(tq, 1)
