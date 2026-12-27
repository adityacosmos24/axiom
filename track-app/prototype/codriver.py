"""Turn calls and coaching. Every word comes from fixed rules and calculated numbers; no LLM."""
import numpy as np
from scipy.ndimage import gaussian_filter1d

GRADES = [(14, 1), (21, 2), (29, 3), (39, 4), (52, 5)]   # radius in metres -> 1 (tightest) to 6 (fastest)


def corners(track, min_turn_deg=18):
    k = gaussian_filter1d(track.curvature(track.s), 6, mode="wrap")
    step = track.length / len(k)
    lab = np.where(np.abs(k) > 1 / 75, np.sign(k), 0)
    z = int(np.argmin(np.abs(k)))           # start cutting on a straight, so no corner is split
    lab, kk = np.roll(lab, -z), np.roll(k, -z)
    out, i = [], 0
    while i < len(lab):
        if lab[i]:
            j = i
            while j < len(lab) and lab[j] == lab[i]: j += 1
            turn = np.degrees(np.sum(np.abs(kk[i:j])) * step)
            if turn >= min_turn_deg:
                r = 1 / np.abs(kk[i:j]).max()
                third = max((j - i) // 3, 1)
                a, b = np.abs(kk[i:i + third]).mean(), np.abs(kk[j - third:j]).mean()
                out.append(dict(start=(z + i) * step % track.length, length=(j - i) * step,
                                apex=(z + i + int(np.argmax(np.abs(kk[i:j])))) * step % track.length,
                                side="Left" if lab[i] > 0 else "Right", radius=r, angle=turn,
                                grade=next((g for lim, g in GRADES if r < lim), 6),
                                shape="tightens" if b > 1.35 * a else "opens" if a > 1.35 * b else ""))
            i = j
        else: i += 1
    out.sort(key=lambda c: c["start"])
    for n, c in enumerate(out):
        nxt = out[(n + 1) % len(out)]
        c["number"] = n + 1
        gap = (nxt["start"] - c["start"] - c["length"]) % track.length
        words = [f'{c["side"]} {c["grade"]}'] + (["long"] if c["length"] > 55 else []) + ([c["shape"]] if c["shape"] else [])
        c["call"] = ", ".join(words) + (f', into {nxt["side"].lower()} {nxt["grade"]}' if gap < 15 else "")
    return out


def calls(track, cs, t, dist, speed, ready=1.6):
    """Speak early enough that the words end `ready` seconds before the corner."""
    out = []
    for c in cs:
        talk = .35 * len(c["call"].replace(",", "").split()) + .2
        gap = (c["start"] - dist) % track.length
        lead = speed * (talk + ready)
        hit = np.where((gap[1:] <= lead[1:]) & (gap[:-1] > lead[:-1]) & (gap[1:] < 200) & (speed[1:] > 4))[0]
        last = -99
        for h in hit:
            if t[h] - last > 10:
                out.append(dict(t=float(t[h]), text=c["call"], corner=c["number"])); last = t[h]
    return sorted(out, key=lambda c: c["t"])


def coach(track, cs, m, est, cross):
    """Compare each corner of each lap with the best lap. Differences below the expected error are not reported."""
    laps = np.diff(cross)
    best = int(np.argmin(laps))
    d, t = np.maximum.accumulate(m["dist"]), m["t"]
    base = round((np.interp(cross[0], t, d)) / track.length)

    def corner(lap, c):
        a, b = c["start"] - 35, c["start"] + c["length"] + 15
        o = (base + lap) * track.length
        g = np.linspace(a, b, 120)
        tt = np.interp(o + g, d, t)
        v, brk = np.interp(tt, t, m["speed"]), np.interp(tt, t, est["brake"])
        on = np.where(brk > .2)[0]
        return tt[-1] - tt[0], v.min() * 3.6, (c["start"] - g[on[0]]) if len(on) else None, v[-1] * 3.6
    rows = []
    for lap in range(len(laps)):
        for c in cs:
            if c["start"] < 35 or c["start"] + c["length"] + 15 > track.length: continue
            x, y = corner(lap, c), corner(best, c)
            loss = x[0] - y[0]
            if lap == best or loss < .06: continue
            why = []
            if x[2] is not None and y[2] is not None and x[2] - y[2] > 3: why.append(f"braked {x[2] - y[2]:.0f} m earlier")
            if y[1] - x[1] > 1.5: why.append(f"minimum speed {y[1] - x[1]:.0f} km/h lower")
            if y[3] - x[3] > 1.5: why.append(f"exit {y[3] - x[3]:.0f} km/h slower")
            rows.append(dict(lap=lap + 1, corner=c["number"], loss=round(float(loss), 2),
                             text=(", ".join(why) or "longer or slower line") + " than your best lap"))
    return dict(best=best + 1, rows=sorted(rows, key=lambda r: -r["loss"]))
