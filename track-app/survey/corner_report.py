import sys, json, numpy as np
J = json.load(open(sys.argv[1])); T = J['table']; best = J['best']
print(f"session {J['session']}: laps {' '.join(f'{x:.2f}' for x in J['laps'])}; best lap {best}")
hdr = f"{'corner':<7}{'call':<26}{'brake@':>8}{'peak g':>7}{'trail s':>8}{'vmin':>6}{'vmin@':>7}{'thr@':>6}{'lat g':>6}{'coast':>6}{'exit':>6}{'lost s':>7}"
print(hdr)
for c in J['corners']:
    rows = [r for r in T if r['corner'] == c['number']]; b = next((r for r in rows if r['lap'] == best), None); o = [r for r in rows if r['lap'] != best]
    if not b or not o: continue
    med = lambda k: np.median([r[k] for r in o if r[k] is not None]) if any(r[k] is not None for r in o) else np.nan
    f = lambda v, p=1: '-' if v is None or (isinstance(v, float) and np.isnan(v)) else f'{v:.{p}f}'
    for tag, r in (('best', b), ('others', {k: med(k) for k in b if k not in ('lap', 'corner', 'call')})):
        lost = '' if tag == 'best' else f(r['time'] - b['time'], 2)
        print(f"{('T'+str(c['number'])) if tag=='best' else '':<7}{(c['call'][:24] if tag=='best' else '  median of other laps'):<26}{f(r['brake_at'],0):>8}{f(r['brake_peak'],2):>7}{f(r['trail'],2):>8}{f(r['vmin'],1):>6}{f(r['vmin_at'],0):>7}{f(r['throttle_at'],0):>6}{f(r['lat_peak'],2):>6}{f(r['coast'],2):>6}{f(r['exit'],1):>6}{lost:>7}")
    bp = [r['brake_at'] for r in rows if r['brake_at'] is not None]
    if len(bp) > 2: print(f"{'':<7}  brake point spread across laps: {np.std(bp):.1f} m (n={len(bp)})")
