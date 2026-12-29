"""Line-for-line port of track.rs resampling + analysis.rs corners(). usage: corners.py TRACK_JSON"""
import sys, json, math, numpy as np
def load(path):
    f = json.load(open(path)); c = np.array(f['centre'], float); m = len(c)
    cum = np.r_[0, np.cumsum(np.linalg.norm(np.roll(c, -1, 0) - c, axis=1))]; L = cum[-1]; n = round(L/0.5); step = L/n
    s = np.arange(n)*step; k = np.searchsorted(cum, s, side='right') - 1; k = np.clip(k, 0, m-1); q = (s - cum[k])/np.maximum(cum[k+1]-cum[k], 1e-9)
    xy = c[k] + (c[(k+1) % m] - c[k])*q[:, None]
    a, b = np.roll(xy, 1, 0), np.roll(xy, -1, 0); h = np.arctan2(b[:, 1]-a[:, 1], b[:, 0]-a[:, 0])
    wrap = lambda x: (x + math.pi) % (2*math.pi) - math.pi
    curv = wrap(np.roll(h, -2) - np.roll(h, 2))/(4*step)
    return dict(xy=xy, step=step, length=L, curvature=curv, heading=h)
def smooth(x, sigma):
    r = math.ceil(4*sigma); k = np.exp(-0.5*(np.arange(-r, r+1)/sigma)**2); n = len(x)
    return np.array([sum(x[(i+d) % n]*k[d+r] for d in range(-r, r+1)) for i in range(n)])/k.sum()
def corners(t):
    k = smooth(t['curvature'], 3.0/t['step']); n = len(k); z = int(np.argmin(np.abs(k)))
    kk = lambda i: k[(z+i) % n]; lab = lambda i: math.copysign(1, kk(i)) if abs(kk(i)) > 1/75 else 0
    out, i = [], 0
    while i < n:
        l = lab(i)
        if l == 0: i += 1; continue
        j = i
        while j < n and lab(j) == l: j += 1
        seg = [abs(kk(q)) for q in range(i, j)]; start = i; i = j
        if math.degrees(sum(seg)*t['step']) < 18: continue
        r = 1/max(seg); th = max(len(seg)//3, 1); a, b = np.mean(seg[:th]), np.mean(seg[-th:])
        grade = next((p for p, x in enumerate([14, 21, 29, 39, 52]) if r < x), 5) + 1
        side = 'Left' if l > 0 else 'Right'; length = len(seg)*t['step']
        call = f"{side} {grade}" + (", long" if length > 55 else "") + (", tightens" if b > 1.35*a else ", opens" if a > 1.35*b else "")
        out.append(dict(start=(z+start)*t['step'] % t['length'], length=length, side=side, grade=grade, radius=r, call=call, angle=math.degrees(sum(seg)*t['step'])))
    out.sort(key=lambda c: c['start']); m = len(out)
    for i, c in enumerate(out):
        c['number'] = i+1; q = out[(i+1) % m]
        if m > 1 and (q['start'] - c['start'] - c['length']) % t['length'] < 15: c['call'] += f", into {q['side'].lower()} {q['grade']}"
    return out
if __name__ == '__main__':
    t = load(sys.argv[1]); cs = corners(t)
    print(f"{t['length']:.1f} m, {len(cs)} corners")
    for c in cs: print(f"  T{c['number']:<2} at {c['start']:6.1f} m  len {c['length']:5.1f}  r {c['radius']:5.1f} m  {c['angle']:4.0f} deg  '{c['call']}'")
