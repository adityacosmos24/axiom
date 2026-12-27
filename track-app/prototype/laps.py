import numpy as np


def crossings(t, dist, track, at=0.0):
    """Exact times at which the unwrapped distance passes a line at arc length `at`."""
    d = np.maximum.accumulate(dist - at)
    k = np.arange(np.ceil(d[0] / track.length), np.floor(d[-1] / track.length) + 1)
    keep = np.r_[True, np.diff(d) > 0]
    return np.interp(k * track.length, d[keep], t[keep])
