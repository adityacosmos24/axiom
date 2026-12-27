"""Ground truth: a kart with slipping tyres driven by an imperfect driver, see sensors.py for the phone."""
import math
import numpy as np
from scipy.optimize import lsq_linear
from scipy.ndimage import gaussian_filter1d
from track import Track, G

M, IZ, LF, LR = 165.0, 24.0, 0.60, 0.45          # kg, kg m2, metres
L = LF + LR
MU, TC = 1.45, 1.35                              # tyre peak grip and curve shape
FMAX, PMAX, FBRAKE = 650.0, 7500.0, 1150.0       # N, W, N
CD, CR, ENG = 0.40, 28.0, 45.0                   # drag, rolling, engine braking
SIM_HZ = 600


def racing_line(tr, step=2.0, margin=0.9):
    n = int(tr.length / step)
    s = np.arange(n) * tr.length / n
    c, h = tr.pos(s), tr.heading(s)
    N = np.stack([-np.sin(h), np.cos(h)], 1)
    I = np.eye(n)
    D2 = np.roll(I, 1, 1) - 2 * I + np.roll(I, -1, 1)
    A = np.vstack([D2 * N[:, 0], D2 * N[:, 1], 0.003 * I])
    b = np.r_[-D2 @ c[:, 0], -D2 @ c[:, 1], np.zeros(n)]
    lim = tr.half_width - margin
    return s, lsq_linear(A, b, (-lim, lim)).x


def plan_line(tr, s, n_off, ay, brake):
    """Heading, curvature and target speed along one continuous line; ay and brake limits vary by lap."""
    p = tr.pos(s, n_off)
    d = np.diff(p, axis=0, append=2 * p[-1:] - p[-2:-1])
    ds = np.hypot(d[:, 0], d[:, 1])
    hd = np.unwrap(np.arctan2(d[:, 1], d[:, 0]))
    k = gaussian_filter1d(np.gradient(hd) / ds, 1.5)
    v = np.minimum(np.sqrt(ay / np.maximum(np.abs(k), 1e-4)), 26.0)
    for i in range(1, len(v)):
        a = (min(FMAX, PMAX / max(v[i - 1], 3)) - CR - CD * v[i - 1] ** 2) / M * 0.9
        v[i] = min(v[i], math.sqrt(v[i - 1] ** 2 + 2 * max(a, 0) * ds[i - 1]))
    for i in range(len(v) - 2, -1, -1):
        v[i] = min(v[i], math.sqrt(v[i + 1] ** 2 + 2 * brake[i] * ds[i]))
    return hd, k, v


def simulate(tr, seed=0, laps=6, excursion=True):
    rng = np.random.default_rng(seed)
    s0, opt = racing_line(tr)
    ns = len(s0)
    noise = lambda sig, amp: (lambda z: amp * z / z.std())(gaussian_filter1d(rng.standard_normal(ns), sig, mode="wrap"))
    lim = tr.half_width - 0.75
    offs = [np.clip(opt * rng.uniform(.75, 1) + noise(12, .45), -lim, lim) for _ in range(laps + 2)]
    if excursion:  # one lap runs wide, off the track, at a corner exit
        k = tr.curvature(s0)
        c = int(np.argmax(np.abs(k[ns // 4: ns // 2]))) + ns // 4 + 6
        w = np.exp(-0.5 * ((np.arange(ns) - c) / 7) ** 2)
        i = laps // 2 + 1
        offs[i] = offs[i] * (1 - w) + w * -np.sign(k[c - 6]) * (tr.half_width + 2.0)
    # one unbroken line: a run-up lap, the timed laps and a run-off lap
    offs = [offs[-1]] + offs
    off = gaussian_filter1d(np.concatenate(offs), 3)
    total = len(off)
    per_lap = lambda lo, hi: gaussian_filter1d(np.repeat(rng.uniform(lo, hi, len(offs)), ns), 8)
    hd, kp, vp = plan_line(tr, np.tile(s0, len(offs)), off, per_lap(7.2, 9.2), per_lap(4.2, 5.4))

    # things the estimator is never told: today's tyres and driver weight, and moments when the rear lets go
    mass = M + rng.uniform(-12, 12)
    gripf, gripr, stiff = rng.uniform(.9, 1.05), rng.uniform(.9, 1.05), rng.uniform(7.5, 10.5)
    turn = np.where(np.abs(kp) * vp ** 2 > 5)[0]
    slides = [(tr.length * lap + s0[i], rng.uniform(.72, .85), rng.uniform(4, 7)) for lap in range(laps)
              for i in rng.choice(np.unique(turn % ns), 2)]
    slides.sort()
    dt, stand = 1 / SIM_HZ, 8.0
    ds = tr.length / ns
    x, y = tr.pos(tr.length - 60.0, 0.0)
    psi = float(tr.heading(tr.length - 60.0))
    vx = vy = r = delta = thr = brk = 0.0
    prog, t = -60.0, 0.0
    rows, xy, hc = [], tr.xy, tr.heading(tr.s)
    m = len(tr.s)
    fine = tr.length / m
    while prog < laps * tr.length + 25 and t < 60 + 75 * laps:
        # progress along the centreline
        i = int(round(prog / fine)) % m
        px, py = x - xy[i, 0], y - xy[i, 1]
        ch, sh = math.cos(hc[i]), math.sin(hc[i])
        prog = round(prog / fine) * fine + max(-1.0, min(1.0, px * ch + py * sh))
        n_now = -px * sh + py * ch
        u = min((prog + tr.length) / ds, total - 30)
        look = u + max(1.0, 0.18 * vx / ds)
        g = lambda a, q: a[int(q)] * (1 - q % 1) + a[int(q) + 1] * (q % 1)
        if t < stand:
            dcmd = tcmd = bcmd = 0.0
        else:
            e = g(off, u) - n_now
            hp = g(hd, u - .5)   # hd belongs to the middle of each segment
            eh = (hp - psi - math.atan2(vy, max(vx, 3)) + math.pi) % (2 * math.pi) - math.pi
            kk = g(kp, look)
            dcmd = L * kk + 0.0022 * vx * vx * kk + 0.55 * eh - 0.10 * (r - vx * kk) + math.atan(0.9 * e / (vx + 4))
            dv = g(vp, look) - vx
            tcmd, bcmd = min(1, max(0, 0.45 * dv + 0.25)), min(1, max(0, -0.55 * (dv + 0.35)))
            if bcmd > 0.03: tcmd = 0.0
        rate = 5.0 * dt
        delta += max(-rate, min(rate, max(-.5, min(.5, dcmd)) - delta))
        thr += max(-8 * dt, min(8 * dt, tcmd - thr))
        brk += max(-10 * dt, min(10 * dt, bcmd - brk))
        # tyres
        vd = max(vx, 2.0)
        af = math.atan((vy + LF * r) / vd) - delta
        ar = math.atan((vy - LR * r) / vd)
        while slides and prog > slides[0][0] + slides[0][2]: slides.pop(0)
        loose = slides[0][1] if slides and prog > slides[0][0] else 1.0
        fyf = -gripf * MU * mass * G * LR / L * math.sin(TC * math.atan(stiff * af))
        fyr = -loose * gripr * MU * mass * G * LF / L * math.sin(TC * math.atan(stiff * ar))
        s_now = prog % tr.length
        grade = float(tr.grade(s_now)) if len(rows) % 6 == 0 else grade
        drive = thr * min(FMAX, PMAX / max(vx, 3))
        resist = (CR + ENG * (1 - thr) + CD * vx * vx + brk * FBRAKE) * min(1.0, vx / 0.3)
        fx = drive - resist - fyf * math.sin(delta)
        sx, sy = fx / mass, (fyf * math.cos(delta) + fyr) / mass   # force per kg from tyres and air = what an IMU feels
        ax, ay = sx - G * grade, sy
        if vx < 2.0:  # simple rolling below 2 m/s, where the tyre model breaks down
            r_t = vx * math.tan(delta) / L
            ay = sy = vx * r_t
            rows.append((t, x, y, psi, vx, vy, r, delta, thr, brk, sx, sy, prog, n_now))
            vx = max(0.0, vx + ax * dt) if t >= stand else 0.0
            vy, r = LR * r_t, r_t
        else:
            rows.append((t, x, y, psi, vx, vy, r, delta, thr, brk, sx, sy, prog, n_now))
            rd = (LF * fyf * math.cos(delta) - LR * fyr) / IZ
            vx, vy, r = vx + (ax + r * vy) * dt, vy + (ay - r * vx) * dt, r + rd * dt
        x += (vx * math.cos(psi) - vy * math.sin(psi)) * dt
        y += (vx * math.sin(psi) + vy * math.cos(psi)) * dt
        psi += r * dt
        t += dt
    a = np.array(rows)
    keys = "t x y psi vx vy r delta throttle brake fx fy prog n".split()
    return {k: a[:, i] for i, k in enumerate(keys)}
