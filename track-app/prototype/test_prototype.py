"""Checks on sessions not used for tuning. Limits are looser than the measured averages in report.json."""
import numpy as np, pytest
from track import Track
from sim import simulate
from sensors import sense
from solver import solve, dense
from controls import motion, estimate, onsets
from laps import crossings
from codriver import corners, calls


@pytest.fixture(scope="module")
def run():
    tr = Track(); T = simulate(tr, 41); S = sense(T, tr, 41)
    return tr, T, S, solve(S, tr)


def test_track_round_trip():
    tr = Track(); s = np.linspace(1, tr.length - 1, 200); n = np.linspace(-6, 6, 200)
    a, b = tr.project(tr.pos(s, n))
    assert np.abs(a - s).max() < .02 and np.abs(b - n).max() < .02


def test_position_beats_gps(run):
    tr, T, S, o = run
    ok = (o["t"] > 12) & (o["t"] < o["t"][-1] - 1.5)
    g = np.stack([np.interp(o["t"], T["t"], T[k]) for k in "xy"], 1)
    raw = np.stack([np.interp(o["t"], S["gps_t"], S["gps_xy"][:, i]) for i in (0, 1)], 1)
    e = np.sqrt(np.mean(np.sum((o["p"][:, :2] - g)[ok] ** 2, 1)))
    assert e < 1.3 and e < .6 * np.sqrt(np.mean(np.sum((raw - g)[ok] ** 2, 1)))


def test_lap_times(run):
    tr, T, S, o = run
    t = np.arange(0, o["t"][-1], .02)
    a, b = crossings(t, tr.unwrap(tr.project(dense(o, t)[0])[0]), tr), crossings(T["t"], T["prog"], tr)
    assert len(a) == len(b) and np.abs(np.diff(a) - np.diff(b)).max() < .15


def test_phone_orientation_does_not_matter(run):
    from scipy.spatial.transform import Rotation as Rot
    tr, T, S, o = run
    q = Rot.from_euler("xyz", [130, -70, 200], degrees=True)
    o2 = solve({**S, "acc": q.apply(S["acc"]), "gyr": q.apply(S["gyr"])}, tr, want_cov=False)
    assert np.sqrt(np.mean(np.sum((o2["p"] - o["p"])[:, :2] ** 2, 1))) < .15


def test_braking_found(run):
    tr, T, S, o = run
    m = motion(o, tr); ok = (m["t"] > 12) & (m["speed"] > 5)
    tb = np.interp(m["t"], T["t"], T["brake"])
    a, b = onsets(m["t"][ok], (tb / tb.max())[ok]), onsets(m["t"][ok], estimate(m)["brake"][ok])
    assert np.mean([np.abs(b - x).min() < .4 for x in a]) > .9


def test_calls_come_before_corners(run):
    tr, T, S, o = run
    cs = corners(tr); m = motion(o, tr)
    cc = calls(tr, cs, m["t"], m["dist"], m["speed"])
    assert len(cc) >= 6 * len(cs) - 1
    for c in cc:
        gap = (cs[c["corner"] - 1]["start"] - np.interp(c["t"], m["t"], m["dist"])) % tr.length
        assert 1.5 < gap / np.interp(c["t"], m["t"], m["speed"]) < 9
