import sys, struct, csv
sys.path.insert(0, sys.argv[0].rsplit('/',1)[0])
def varint(b, i):
    r = s = 0
    while True:
        c = b[i]; i += 1; r |= (c & 0x7f) << s; s += 7
        if c < 0x80: return r, i
def fields(b):
    i = 0; out = []
    while i < len(b):
        k, i = varint(b, i); f, w = k >> 3, k & 7
        if w == 0: v, i = varint(b, i)
        elif w == 1: v = b[i:i+8]; i += 8
        elif w == 5: v = struct.unpack('<f', b[i:i+4])[0]; i += 4
        elif w == 2: n, i = varint(b, i); v = b[i:i+n]; i += n
        else: raise ValueError
        out.append((f, v))
    return out
def get(b, f): return [v for k, v in fields(b) if k == f]
data = open(sys.argv[1], 'rb').read()
w = csv.writer(open(sys.argv[2], 'w')); w.writerow(['t_us','qw','qx','qy','qz','ax','ay','az','iso','shutter_inv'])
for f, frame in fields(data):
    if f != 3: continue
    try:
        ts = dict(fields(get(frame, 1)[0])).get(2)
        cam = get(frame, 2)[0]
        q = dict(fields(get(cam, 9)[0])); a = dict(fields(get(cam, 10)[0]))
        iso = dict(fields(get(cam, 2)[0])).get(1); sh = dict(fields(get(cam, 3)[0])).get(1)
        w.writerow([ts, q.get(1,0), q.get(2,0), q.get(3,0), q.get(4,0), a.get(2,0), a.get(3,0), a.get(4,0), iso, sh])
    except Exception as e: pass
