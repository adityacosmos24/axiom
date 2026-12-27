"""Estimate steering, throttle and brake from the solved motion. These are estimates, never measurements."""
import numpy as np
from scipy.ndimage import gaussian_filter1d
from track import G

WHEELBASE = 1.05
DRAG, ROLL, ENGINE_BRAKE = .003, .25, .30   # generic kart guesses in m/s2 terms, deliberately not the simulator's values


def motion(sol, track):
    v = sol["v"][:, :2]
    T = sol["t"][1] - sol["t"][0]
    speed = np.hypot(*v.T)
    a = np.gradient(gaussian_filter1d(v, .7, axis=0), T, axis=0)
    u = v / np.maximum(speed, .5)[:, None]
    s, n = track.project(sol["p"][:, :2])
    along = np.sum(a * u, 1)
    side = u[:, 0] * a[:, 1] - u[:, 1] * a[:, 0]
    return dict(t=sol["t"], speed=speed, a_long=along + G * track.grade(s), a_lat=side, s=s, n=n,
                dist=track.unwrap(s), wz=gaussian_filter1d(sol["wz"], 1.0), course=np.unwrap(np.arctan2(v[:, 1], v[:, 0])))


def features(m):
    v = np.maximum(m["speed"], 3)
    T = m["t"][1] - m["t"][0]
    turn = np.arctan(WHEELBASE * m["a_lat"] / v ** 2)
    return np.stack([turn, m["a_lat"] / 100, m["a_lat"] * np.abs(m["a_lat"]) / 1000,
                     WHEELBASE * m["wz"] / v, np.gradient(m["a_lat"], T) / 1000, m["a_lat"] * m["a_long"] / 1000], 1)


def fit_steering(sessions):
    """Calibration: (motion, true steering) pairs, for example from a second phone fixed to the wheel once."""
    X = np.vstack([features(m)[m["speed"] > 5] for m, _ in sessions])
    y = np.concatenate([d[m["speed"] > 5] for m, d in sessions])
    w, k = np.ones(len(y)), None
    for _ in range(15):   # robust: rare slides must not bend the normal-driving model
        k = np.linalg.solve((X.T * w) @ X + 1e-4 * np.eye(X.shape[1]), (X.T * w) @ y)
        w = np.minimum(1, .01 / np.maximum(np.abs(X @ k - y), 1e-6))
    return k


def estimate(m, steer_model=None):
    X = features(m)
    steer = X @ steer_model if steer_model is not None else X[:, 0]
    steer = np.where(m["speed"] > 3, steer, 0)
    v = np.maximum(m["speed"], 3)
    a = m["a_long"] + np.abs(m["a_lat"] * np.sin(steer)) * .57   # front tyres scrubbing in a corner
    resist = ROLL + DRAG * v ** 2
    # the kart's own full-throttle limit: push = min(a0, power / v)
    go = (m["speed"] > 5) & (a > 0)
    push = a[go] + resist[go]
    best, fit = np.inf, None
    for a0 in np.linspace(2, 7, 26):
        for pw in np.linspace(20, 90, 36):
            e = push - np.minimum(a0, pw / v[go])
            c = np.mean(np.where(e > 0, .93 * e, -.07 * e))   # quantile loss
            if c < best:
                best, fit = c, (a0, pw)
    top = np.minimum(fit[0], fit[1] / v)
    push = a + resist
    throttle = np.clip((push + ENGINE_BRAKE) / (top + ENGINE_BRAKE), 0, 1)
    slow = np.clip(-(push + ENGINE_BRAKE) - .15, 0, None)
    hard = max(np.percentile(slow[m["speed"] > 5], 99.5), 1.0)
    brake = np.clip(slow / hard, 0, 1)
    moving = m["speed"] > 1.5
    return dict(steer=steer, throttle=np.where(brake > .05, 0, throttle) * moving, brake=brake * moving)


def onsets(t, brake, on=.2, hold=.3):
    """Times at which a real braking phase begins."""
    out, b = [], brake > on
    i = 0
    while i < len(t):
        if b[i]:
            j = i
            while j < len(t) and b[j]: j += 1
            if t[j - 1] - t[i] >= hold and (not out or t[i] - out[-1][1] > .5): out.append((t[i], t[j - 1]))
            i = j
        else: i += 1
    return np.array([o[0] for o in out])
