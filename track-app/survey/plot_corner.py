import sys, json, numpy as np, matplotlib; matplotlib.use('Agg'); import matplotlib.pyplot as plt, os
W = os.environ.get('SURVEY_DIR', os.getcwd()); s, la, lb, x0, x1 = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), float(sys.argv[4]), float(sys.argv[5])
D = np.load(f'{W}/telemetry/telemetry_{s}.npz'); J = json.load(open(f'{W}/telemetry/corners_{s}.json')); g = 9.80665
C1, C2, INK, INK2, GRID = '#257de0', '#f47230', '#191919', '#666666', '#e6e6e6'
fig, ax = plt.subplots(3, 1, figsize=(11, 8.5), sharex=True, gridspec_kw=dict(hspace=0.12))
for lap, col, lw in ((lb, C2, 2.0), (la, C1, 2.0)):
    a, b = D['laps'][lap-1]; st = D['station'][a:b].astype(float); m = (st >= x0) & (st <= x1) & (np.r_[0, np.diff(st)] > -50)
    x = st[m]; lt = J['laps'][lap-1]
    for k, (y, f) in enumerate(((D['v'][a:b]*3.6, 1), (D['lon'][a:b]/g, 1), (D['lat'][a:b]/g, 1))):
        ax[k].plot(x, y[m], color=col, lw=lw, solid_capstyle='round', label=f'Lap {lap} ({lt:.2f} s)' + (' · best' if lap == J['best'] else ''))
for c in J['corners']:
    if x0 <= c['start'] <= x1:
        for a_ in ax: a_.axvspan(c['start'], c['start'] + c['length'], color='#f2f2f2', zorder=0, lw=0)
        ax[0].text(c['start'] + 1, ax[0].get_ylim()[1] if False else 0, '', fontsize=1)
for a_, lab in zip(ax, ('Speed (km/h)', 'Braking (−) / accel (+), g', 'Cornering, g (left +)')):
    a_.set_ylabel(lab, color=INK2, fontsize=10); a_.grid(axis='y', color=GRID, lw=0.8); a_.tick_params(colors=INK2, labelsize=9)
    for sp in ('top', 'right'): a_.spines[sp].set_visible(False)
    for sp in ('left', 'bottom'): a_.spines[sp].set_color('#bdbdbd')
ax[1].axhline(0, color='#bdbdbd', lw=0.8); ax[2].axhline(0, color='#bdbdbd', lw=0.8)
ax[1].axhline(-0.25, color=INK2, lw=0.8, ls=(0, (3, 3))); ax[1].text(x1, -0.25, ' brake threshold', va='center', fontsize=8, color=INK2)
yl = ax[0].get_ylim()
for c in J['corners']:
    if x0 <= c['start'] <= x1: ax[0].text(c['start'] + 2, yl[1] - 0.04*(yl[1]-yl[0]), f"T{c['number']}", fontsize=9, color=INK, va='top')
ax[0].legend(frameon=False, fontsize=10, loc='lower left', labelcolor=INK)
ax[2].set_xlabel('Distance along the lap (m)', color=INK2, fontsize=10)
fig.suptitle(f"Aruani Grid, {'26' if s=='0125' else '19'} Dec · last sector: best lap vs a clean slower lap (shaded = corners)", x=0.07, ha='left', fontsize=12, color=INK)
fig.savefig(sys.argv[6], dpi=130, bbox_inches='tight')
