import sys, json, math, numpy as np, matplotlib; matplotlib.use('Agg'); import matplotlib.pyplot as plt, os
from matplotlib.patches import Polygon, FancyArrowPatch
from scipy.spatial import cKDTree
W = os.environ.get('SURVEY_DIR', os.getcwd()); D = np.load(f'{W}/telemetry/raceline.npz'); J = json.load(open(f'{W}/telemetry/raceline.json'))
G = json.load(open(f'{W}/gps/gps_fit.json')); Rg, mv, mg = np.array(G['R']), np.array(G['mv']), np.array(G['mg'])
f0 = (Rg @ (D['C'][0] - mv)) + mg
X = lambda P: (Rg @ (P - mv).T).T + mg - f0                     # GPS-placed, metres east/north of the finish line
C, L, R, I, Y = X(D['C']), X(D['L']), X(D['R']), X(D['ideal']), X(D['driven'])
hd = np.unwrap(np.arctan2(*np.diff(Y, axis=0).T[::-1])); kink = np.flatnonzero(np.degrees(np.abs(np.diff(hd)))[-40:] > 20)
if len(kink): Y = Y[:len(Y) - 40 + kink[0]]   # drop the closing segment the resampler adds
cs = json.load(open(f"{W}/telemetry/corners_{J['session']}.json"))['corners']; LABEL = os.environ.get('LAP_LABEL', f"session {J['session']}, lap {J['best_lap']}")
BLUE, ORANGE, INK, INK2, TARMAC, EDGE, GRASS = '#257de0', '#f47230', '#191919', '#666666', '#dcdcdc', '#9a9a9a', '#eef4ec'
close = lambda P: np.vstack([P, P[:1]])
def draw_track(ax, lw_line):
    ax.set_facecolor(GRASS)
    ax.add_patch(Polygon(np.vstack([L, R[::-1]]), closed=True, fc=TARMAC, ec='none', zorder=1))
    for P in (L, R): ax.plot(*close(P).T, color=EDGE, lw=0.8, zorder=2)
    # the polygon above can self-overlap where the loop folds; redraw grass inside the inner loops is unnecessary: fill per station strips instead
    ax.plot(*Y.T, color=BLUE, lw=lw_line, zorder=4, solid_capstyle='round', solid_joinstyle='round')
    ax.plot(*close(I).T, color=ORANGE, lw=lw_line, zorder=5, solid_capstyle='round', solid_joinstyle='round')
    n0 = np.array([-(C[1]-C[0])[1], (C[1]-C[0])[0]]); n0 /= np.linalg.norm(n0)
    ax.plot([L[0][0], R[0][0]], [L[0][1], R[0][1]], color=INK, lw=2.2, zorder=6)
    ax.set_aspect('equal'); ax.set_xticks([]); ax.set_yticks([])
    for sp in ax.spines.values(): sp.set_color('#bdbdbd')
def strips(ax):   # fill the tarmac as quads between consecutive stations (no self-overlap artefacts)
    from matplotlib.collections import PolyCollection
    q = [np.array([L[i], L[(i+1) % len(L)], R[(i+1) % len(R)], R[i]]) for i in range(len(L))]
    ax.add_collection(PolyCollection(q, facecolors=TARMAC, edgecolors=TARMAC, linewidths=0.3, zorder=1))
fig = plt.figure(figsize=(18, 11.5)); gs = fig.add_gridspec(3, 2, width_ratios=[2.15, 1], hspace=0.08, wspace=0.03)
ax = fig.add_subplot(gs[:, 0]); draw_track(ax, 1.6); [p.remove() for p in ax.patches]; strips(ax)
tree = cKDTree(C); nC = np.roll(C, -1, 0) - np.roll(C, 1, 0); nC = np.c_[-nC[:, 1], nC[:, 0]]/np.linalg.norm(nC, axis=1)[:, None]
placed = []
for c in cs:
    i = int((c['start'] + c['length']/2)/0.5) % len(C); best = None
    for side in (1, -1):
        hw = np.linalg.norm((L if side > 0 else R)[i] - C[i])
        for extra in (5.0, 7.0, 9.0):
            p = C[i] + side*nC[i]*(hw + extra)
            clear = min(tree.query(p)[0] - np.median(np.linalg.norm(L - C, axis=1)), min([np.linalg.norm(p - q) for q in placed] + [99]) / 2)
            if best is None or clear > best[0]: best = (clear, p)
    placed.append(best[1]); ax.text(*best[1], f"T{c['number']}", fontsize=11, color=INK, ha='center', va='center', fontweight='bold', zorder=7)
i0 = 30; ax.add_patch(FancyArrowPatch(C[i0-20] + nC[i0]*8.5, C[i0] + nC[i0]*8.5, arrowstyle='-|>', mutation_scale=16, color=INK2, lw=1.4, zorder=7))
ax.text(*(L[0] + (L[0]-C[0])/np.linalg.norm(L[0]-C[0])*4), 'Start / finish', fontsize=10, color=INK, ha='center', va='bottom', zorder=7)
x0, y0 = C[:, 0].min(), C[:, 1].min(); ax.plot([x0, x0+20], [y0-12, y0-12], color=INK, lw=2); ax.text(x0+10, y0-14, '20 m', ha='center', va='top', fontsize=9, color=INK2)
xa, ya = C[:, 0].max()+4, C[:, 1].max()-6; ax.add_patch(FancyArrowPatch((xa, ya), (xa, ya+10), arrowstyle='-|>', mutation_scale=14, color=INK, lw=1.4)); ax.text(xa, ya+11.5, 'N', ha='center', fontsize=11, color=INK)
pad = 14; ax.set_xlim(C[:, 0].min()-pad, C[:, 0].max()+pad); ax.set_ylim(C[:, 1].min()-pad-6, C[:, 1].max()+pad)
ax.plot([], [], color=BLUE, lw=2.5, label=f"Your best lap  {J['actual']:.2f} s  ({LABEL})"); ax.plot([], [], color=ORANGE, lw=2.5, label=f"Ideal line  {J['model_ideal']:.2f} s  (model)")
ax.legend(loc='lower center', bbox_to_anchor=(0.6, 0.015), frameon=True, facecolor='white', edgecolor='#d0d0d0', fontsize=11, labelcolor=INK)
# zooms: the three corners with the biggest model gain
top = sorted(J['corners'], key=lambda o: -o['gain'])[:3]
for k, o in enumerate(top):
    c = next(cc for cc in cs if cc['number'] == o['corner']); a_ = fig.add_subplot(gs[k, 1]); draw_track(a_, 2.4); [p.remove() for p in a_.patches]; strips(a_)
    i = int((c['start'] + c['length']/2)/0.5) % len(C); r = max(22, c['length']*0.55); a_.set_xlim(C[i, 0]-r, C[i, 0]+r); a_.set_ylim(C[i, 1]-r*0.62, C[i, 1]+r*0.62)
    a_.set_title(f"T{o['corner']} · {c['call'].split(',')[0]} · ideal gains {o['gain']:.2f} s · min speed {o['vminD']:.0f} → {o['vminI']:.0f} km/h", fontsize=10.5, color=INK, loc='left')
fig.suptitle('Aruani Grid · your best lap vs the ideal racing line', x=0.125, ha='left', fontsize=17, color=INK, y=0.965)
fig.text(0.125, 0.905, "Track: road edges measured from 2 filmed sessions (COLMAP camera poses + road segmentation), placed on your phone GPS (±2 m).\n"
         f"Ideal line: minimum-curvature line, kart centre kept 0.8 m inside the edges. Lap times from one model fitted to your own laps "
         f"(it gives {J['model_driven']:.2f} s on your line vs {J['actual']:.2f} s actual). Potential: {J['model_driven']-J['model_ideal']:.2f} s per lap.",
         fontsize=10.5, color=INK2, linespacing=1.5)
fig.savefig(sys.argv[1] if len(sys.argv) > 1 else f'{W}/raceline.png', dpi=140, bbox_inches='tight', facecolor='white'); print('saved')
