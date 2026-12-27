"""Write simulated sessions in the app's own recording format, with the untidiness of a real phone."""
import json, math, struct, zlib
import numpy as np
from sensors import GPS

ORIGIN = (12.9716, 77.5946)   # an arbitrary point; the simulated circuit is not a real place


def to_geo(x, y):
    s2 = math.sin(math.radians(ORIGIN[0])) ** 2
    w = 1 - 0.00669437999014 * s2
    rn, rm = 6378137 / math.sqrt(w), 6378137 * (1 - 0.00669437999014) / w ** 1.5
    return ORIGIN[0] + np.degrees(y / rm), ORIGIN[1] + np.degrees(x / (rn * math.cos(math.radians(ORIGIN[0]))))


def track_json(tr, dx=0.0, dy=0.0):
    s = np.arange(0, tr.length, .5)
    return json.dumps(dict(name="Simulated circuit", origin=ORIGIN, centre=(tr.pos(s) + [dx, dy]).round(4).tolist(), half_width=[tr.half_width] * len(s),
                           height=tr.elevation(s).round(4).tolist(), sectors=[tr.length / 3, 2 * tr.length / 3]))


def write(S, truth, tr, seed, start=0.0, gps_gap=None, imu_gap=None, baro=True):
    rng = np.random.default_rng(seed + 9000)
    base = 81_000_000_000_000
    ns = lambda t: base + int(t * 1e9)
    recs = []
    t = S["t"]
    keep = t >= start
    def hole(x, g): return g and g[0] < x < g[1]
    jit = rng.uniform(-.0004, .0004, (len(t), 2))       # sensors do not tick together
    for i in np.where(keep)[0]:
        if hole(t[i], imu_gap): continue
        recs.append((t[i], struct.pack("<Bq3f", 1, ns(t[i] + jit[i, 0]), *S["acc"][i])))
        recs.append((t[i], struct.pack("<Bq3f", 2, ns(t[i] + .0017 + jit[i, 1]), *S["gyr"][i])))
    c = GPS[S["kind"]]
    total = math.hypot(c["shift"], c["drift"], c["jitter"]) * 1.5
    lat, lon = to_geo(S["gps_xy"][:, 0], S["gps_xy"][:, 1])
    for i, g in enumerate(S["gps_t"]):
        if g < start or hole(g, gps_gap): continue
        v = S["gps_v"][i]
        recs.append((g, struct.pack("<Bq3d4f", 5, ns(g), lat[i], lon[i], 900.0, np.hypot(*v), math.degrees(math.atan2(v[0], v[1])) % 360, total, c["vel"] * 1.25)))
    if baro:
        g = np.arange(max(start, .05), t[-1], .1)
        z = tr.elevation(np.interp(g, truth["t"], truth["prog"])) + 900 + 3 * np.sin(g / 90) + rng.normal(0, .15, len(g))
        z -= .004 * np.interp(g, truth["t"], truth["vx"]) ** 2     # airflow over the pocket
        for a, p in zip(g, 1013.25 * (1 - z / 44330) ** (1 / .1903)): recs.append((a, struct.pack("<Bqf", 4, ns(a), p)))
    recs.append((start, struct.pack("<Bqq", 7, ns(start), 1798250000000)))
    m = json.dumps(dict(racer_id="demo-racer", session_id=f"sim-{seed}", source="simulated")).encode()
    recs.append((start - 1, struct.pack("<BqH", 6, ns(start), len(m)) + m))
    recs.sort(key=lambda r: r[0])
    out, chunk, edge = [], [], start + 1
    def flush():
        b = b"".join(chunk); out.append(b"TKC1" + struct.pack("<II", len(b), zlib.crc32(b)) + b); chunk.clear()
    for tm, b in recs:
        if tm > edge: flush(); edge += 1
        chunk.append(b)
    flush()
    return b"".join(out)
