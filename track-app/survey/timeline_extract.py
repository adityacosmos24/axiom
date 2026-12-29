import json, math, sys, collections
d = json.load(open(sys.argv[1])); LAT, LON = 12.8768, 77.7428
def ll(s): a, b = s.replace('°', '').split(','); return float(a), float(b)
def near(la, lo): return math.hypot((la-LAT)*111320, (lo-LON)*111320*math.cos(math.radians(LAT))) < 600
out = []; kinds = collections.Counter()
for r in d['rawSignals']:
    kinds[tuple(sorted(r.keys()))] += 1
    p = r.get('position')
    if p and 'LatLng' in p:
        la, lo = ll(p['LatLng'])
        if near(la, lo): out.append(dict(src='raw', t=p.get('timestamp'), lat=la, lon=lo, acc=p.get('accuracyMeters'), alt=p.get('altitudeMeters'), spd=p.get('speedMetersPerSecond'), source=p.get('source')))
for s in d['semanticSegments']:
    for q in s.get('timelinePath', []):
        la, lo = ll(q['point'])
        if near(la, lo): out.append(dict(src='path', t=q['time'], lat=la, lon=lo))
    v = s.get('visit')
    if v:
        la, lo = ll(v['topCandidate']['placeLocation']['latLng'])
        if near(la, lo): out.append(dict(src='visit', t=s['startTime'], t1=s['endTime'], lat=la, lon=lo))
print(kinds.most_common(6))
json.dump(out, open('aruani_points.json', 'w'), indent=0)
c = collections.Counter((o['t'][:10], o['src']) for o in out)
for k in sorted(c): print(k, c[k])
raw = [o for o in out if o['src'] == 'raw']
if raw: print('example raw:', raw[0]); print('acc values:', sorted(o['acc'] for o in raw if o['acc'] is not None)[:: max(1, len(raw)//15)])
