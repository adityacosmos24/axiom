"""What a phone records, either loose in the driver's pocket or bolted to the kart."""
import math
import numpy as np
from scipy.ndimage import gaussian_filter1d as _gauss
from scipy.signal import fftconvolve, lfilter
from scipy.spatial.transform import Rotation as Rot
from sim import SIM_HZ
from track import G

IMU_HZ = 200
# shift, slow drift, jitter (m), speed noise (m/s), delay (s). Assumed values: the body blocks part of the sky in a pocket.
GPS = {
    "pocket": dict(hz=1, shift=1.8, drift=1.3, jitter=0.8, vel=0.20, delay=0.06),
    "mount": dict(hz=1, shift=1.4, drift=0.9, jitter=0.5, vel=0.12, delay=0.06),
    "rx25": dict(hz=25, shift=0.35, drift=0.3, jitter=0.06, vel=0.04, delay=0.02),
}


def gaussian_filter1d(x, sigma, axis=0):
    """Same result as scipy's version; much faster for wide filters."""
    r = int(4 * sigma + .5)
    if sigma < 50 or x.ndim > 1 or r >= len(x): return _gauss(x, sigma, axis=axis)
    k = np.exp(-.5 * (np.arange(-r, r + 1) / sigma) ** 2)
    return fftconvolve(np.pad(x, r, mode="symmetric"), k / k.sum(), "valid")


def body_response(u, hz=1.6, zeta=0.45):
    """The torso follows a push like a damped spring."""
    w, dt = 2 * np.pi * hz, 1 / IMU_HZ
    k = math.exp(-zeta * w * dt)
    a = [1, -2 * k * math.cos(w * math.sqrt(1 - zeta ** 2) * dt), k * k]
    return lfilter([sum(a)], a, u)


def sense(truth, track, seed=0, place="pocket", gps=None):
    rng = np.random.default_rng(seed + 1000)
    gps = gps or place
    T = {k: v[::SIM_HZ // IMU_HZ] for k, v in truth.items()}
    t, n = T["t"], len(T["t"])
    moving = np.clip(T["vx"] / 3, 0, 1)
    slow = lambda sec, amp: amp * (lambda z: z / z.std())(gaussian_filter1d(rng.standard_normal(n), sec * IMU_HZ))

    if place == "pocket":
        sway = np.stack([body_response(-.008 * T["fx"]) + moving * slow(.4, .010),
                         body_response(-.012 * T["fy"]) + moving * slow(.4, .012), moving * slow(.3, .006)], 1)
        torso = np.stack([body_response(.014 * T["fy"]) + moving * slow(.6, .02),
                          body_response(-.010 * T["fx"]) + moving * slow(.6, .02),
                          body_response(.25 * T["delta"]) + moving * slow(1.0, .04)], 1)
        settle = slow(25, 1)[:, None] * rng.normal(0, .05, 3)
        for _ in range(3):  # sudden slips inside the pocket
            at = rng.uniform(.15, .9) * t[-1]
            settle = settle + (1 / (1 + np.exp(-np.clip((t - at) / .08, -50, 50))))[:, None] * rng.normal(0, .25, 3)
        hold = Rot.from_rotvec(settle) * Rot.random(random_state=int(rng.integers(1 << 30)))  # any way up
        shake = 1.2
    else:
        sway = torso = np.zeros((n, 3))
        hold = Rot.from_euler("xyz", rng.uniform(-6, 6, 3) + [0, -25, 0], degrees=True)
        shake = 2.5

    cs, sn = np.cos(T["psi"]), np.sin(T["psi"])
    p = np.stack([T["x"] + cs * sway[:, 0] - sn * sway[:, 1], T["y"] + sn * sway[:, 0] + cs * sway[:, 1],
                  track.elevation(T["prog"]) + sway[:, 2]], 1)
    v = np.gradient(p, 1 / IMU_HZ, axis=0)
    a = np.gradient(v, 1 / IMU_HZ, axis=0)
    a = gaussian_filter1d(a, 1.0, axis=0)
    R = Rot.from_euler("ZYX", np.stack([T["psi"], -np.arctan(track.grade(T["prog"])), 0 * t], 1)) * Rot.from_rotvec(torso) * hold
    w = np.zeros((n, 3))
    w[:-1] = (R[:-1].inv() * R[1:]).as_rotvec() * IMU_HZ
    f = R.inv().apply(a + [0, 0, G])
    ph = 2 * np.pi * np.cumsum(55 + 3.0 * T["vx"]) / IMU_HZ
    vib = shake * np.clip(.25 + T["throttle"], 0, 1.2)[:, None] * np.stack([np.sin(ph + q) for q in rng.uniform(0, 6.28, 3)], 1)
    walk = lambda sig: np.cumsum(rng.standard_normal((n, 3)), 0) * sig / math.sqrt(IMU_HZ)
    acc = f + vib + rng.normal(0, .08, 3) + walk(.004) + rng.normal(0, .05, (n, 3))
    gyr = w + .012 * vib + rng.normal(0, .008, 3) + walk(.0002) + rng.normal(0, .004, (n, 3))

    c = GPS[gps]
    step = IMU_HZ // c["hz"]
    k = np.arange(step // 2, n, step)
    q = math.exp(-1 / c["hz"] / 60)
    e = rng.standard_normal((len(k), 2)) * c["drift"] * np.r_[1, np.full(len(k) - 1, math.sqrt(1 - q * q))][:, None]
    drift = lfilter([1], [1, -q], e, axis=0)
    late = np.clip(k - int(round(c["delay"] * IMU_HZ)), 0, None)
    return dict(t=t, acc=acc, gyr=gyr, gps_t=t[k], kind=gps,
                gps_xy=p[late, :2] + rng.normal(0, c["shift"], 2) + drift + rng.normal(0, c["jitter"], (len(k), 2)),
                gps_v=v[late, :2] + rng.normal(0, c["vel"], (len(k), 2)))
