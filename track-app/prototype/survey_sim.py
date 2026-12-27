"""A person walks round both edges of the track with the phone in hand. Used to test the map maker."""
import math, struct, sys, zlib
import numpy as np
from sim import SIM_HZ
from track import Track
from sensors import gaussian_filter1d, sense
from recording import write


class Bounce:
    """The track, plus the up-and-down of each step."""
    def __init__(self, tr, up): self.tr, self.up = tr, up
    def elevation(self, s): return self.tr.elevation(s) + self.up
    def grade(self, s): return self.tr.grade(s)


def width(s, L, uneven): return 4.0 + uneven * np.sin(4 * np.pi * s / L + 1) + uneven * .5 * np.sin(10 * np.pi * s / L)


def walk(tr, seed, loops=1, uneven=0.0, finish=0.0):
    """Returns the true motion and the button presses. Each loop starts and ends standing at the finish line."""
    rng = np.random.default_rng(seed + 70000); dt = 1 / SIM_HZ; X, P, marks, t = [], [], [], 0.0
    stand = lambda p, s, sec: (X.append(np.repeat([p], int(sec / dt), 0)), P.append(np.full(int(sec / dt), s)))
    for side, name in ((1, "left"), (-1, "right")):
        for _ in range(loops):
            n = int((tr.length / 1.35 + 20) / dt); v = 1.35 + .12 * gaussian_filter1d(rng.standard_normal(n), 5 / dt) * math.sqrt(2 * math.sqrt(math.pi) * 5 / dt)
            s = np.cumsum(v * dt); s = s[s < tr.length + rng.normal(0, .3)]; wob = gaussian_filter1d(rng.standard_normal(len(s)), 4 / dt) * math.sqrt(2 * math.sqrt(math.pi) * 4 / dt) * .2
            p = tr.pos(s + finish, side * (width(s, tr.length, uneven) + wob))
            if X:   # stroll over to the start of this loop
                a = X[-1][-1]; m = max(1, int(np.hypot(*(p[0] - a)) / 1.2 / dt)); X.append(a + (p[0] - a) * np.linspace(0, 1, m)[:, None]); P.append(np.full(m, s[0]))
            stand(p[0], s[0], 12); marks.append((sum(map(len, X)) * dt - 1.5, name)); X.append(p); P.append(s); stand(p[-1], s[-1], 5); marks.append((sum(map(len, X)) * dt - 2, "end"))
    x = np.concatenate(X); x = np.stack([gaussian_filter1d(x[:, i], .35 / dt) for i in (0, 1)], 1); P = np.concatenate(P); t = np.arange(len(x)) * dt
    d = np.gradient(x, dt, axis=0); v = np.hypot(*d.T); go = v > .3; psi = np.unwrap(np.interp(t, t[go], np.unwrap(np.arctan2(d[go, 1], d[go, 0])))); psi = gaussian_filter1d(psi, .5 / dt)
    z = 0 * t
    return dict(t=t, x=x[:, 0], y=x[:, 1], psi=psi, prog=P + finish, vx=v, fx=z, fy=z, delta=z, throttle=z), marks


def record(tr, seed, loops=1, uneven=0.0, finish=0.0, place="pocket"):
    T, marks = walk(tr, seed, loops, uneven, finish); k = SIM_HZ // 200; t = T["t"][::k]
    up = .022 * np.sin(2 * np.pi * 1.9 * t) * np.clip(T["vx"][::k], 0, 1)
    S = sense(T, Bounce(tr, up), seed + 500, place)
    extra = b"".join(struct.pack("<BqH", 9, 81_000_000_000_000 + int(a * 1e9), len(m)) + m.encode() for a, m in marks)
    return write(S, T, tr, seed) + b"TKC1" + struct.pack("<II", len(extra), zlib.crc32(extra)) + extra


if __name__ == "__main__":
    open(sys.argv[2], "wb").write(record(Track(), int(sys.argv[1]), int(sys.argv[3]) if len(sys.argv) > 3 else 1))
