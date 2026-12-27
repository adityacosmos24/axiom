"""Track map: closed centreline with width, elevation and helper queries (metres, x=east, y=north)."""
import numpy as np
from scipy.interpolate import CubicSpline
from scipy.spatial import cKDTree

G = 9.81
# An invented kart circuit, not a copy of a real one.
POINTS = [(0, 0), (60, 0), (120, 0), (165, 12), (176, 45), (150, 68), (112, 64), (84, 80), (92, 112),
          (128, 122), (166, 134), (172, 168), (132, 186), (72, 178), (40, 148), (28, 108), (-6, 92),
          (-42, 104), (-72, 84), (-78, 40), (-50, 6)]


class Track:
    def __init__(self, points=POINTS, half_width=4.0, step=0.5):
        p = np.array(points + [points[0]], float)
        u = np.r_[0, np.cumsum(np.hypot(*np.diff(p, axis=0).T))]
        sp = CubicSpline(u, p, bc_type="periodic")
        for _ in range(3):  # re-parameterise by true arc length
            uu = np.linspace(0, u[-1], 8001)
            q = sp(uu)
            a = np.r_[0, np.cumsum(np.hypot(*np.diff(q, axis=0).T))]
            q[-1] = q[0]
            sp, u = CubicSpline(a, q, bc_type="periodic"), a
        self.sp, self.length, self.half_width = sp, float(u[-1]), half_width
        n = int(round(self.length / step))
        self.s = np.arange(n) * self.length / n
        self.xy = sp(self.s)
        self.tree = cKDTree(self.xy)

    def moved(self, dx, dy):
        """The same track drawn in slightly the wrong place, for testing map errors."""
        return Track([(x + dx, y + dy) for x, y in POINTS], self.half_width)

    def pos(self, s, n=0.0):
        s = np.asarray(s) % self.length
        d = self.sp(s, 1)
        d = d / np.linalg.norm(d, axis=-1, keepdims=True)
        nrm = np.stack([-d[..., 1], d[..., 0]], -1)
        return self.sp(s) + np.asarray(n)[..., None] * nrm

    def heading(self, s):
        d = self.sp(np.asarray(s) % self.length, 1)
        return np.arctan2(d[..., 1], d[..., 0])

    def curvature(self, s):
        s = np.asarray(s) % self.length
        d, e = self.sp(s, 1), self.sp(s, 2)
        return (d[..., 0] * e[..., 1] - d[..., 1] * e[..., 0]) / np.hypot(d[..., 0], d[..., 1]) ** 3

    def elevation(self, s):
        w = 2 * np.pi * np.asarray(s) / self.length
        return 1.6 * np.sin(w + 0.4) + 0.5 * np.sin(3 * w)

    def grade(self, s):
        k = 2 * np.pi / self.length
        w = k * np.asarray(s)
        return k * (1.6 * np.cos(w + 0.4) + 1.5 * np.cos(3 * w))

    def project(self, xy):
        """Nearest centreline point: arc length s and signed offset n (left positive)."""
        xy = np.atleast_2d(xy)
        s = self.s[self.tree.query(xy)[1]].copy()
        for _ in range(3):
            c, h = self.sp(s % self.length), self.heading(s)
            d = xy - c
            along = d[:, 0] * np.cos(h) + d[:, 1] * np.sin(h)
            s += np.clip(along, -2, 2)
        c, h = self.sp(s % self.length), self.heading(s)
        d = xy - c
        return s % self.length, -d[:, 0] * np.sin(h) + d[:, 1] * np.cos(h)

    def unwrap(self, s):
        """Continuous distance from wrapped s."""
        return np.unwrap(np.asarray(s), period=self.length)
