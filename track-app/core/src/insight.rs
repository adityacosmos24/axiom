//! What a driver can learn from a session, beyond lap times: how each corner was driven, which kerbs were hit,
//! and the line and time the track allows. Worked out from the solved path (trace) and the raw accelerometer.
//! Tuned against filmed sessions (action-camera video as ground truth, see track-app/survey).
use crate::analysis::{lerp, smooth, Corner, Lap, Trace};
use crate::track::Track;
use nalgebra::{DMatrix, DVector, Vector3};
use serde::Serialize;

const G: f64 = 9.81;
const BRAKE: f64 = 0.25 * G; // braking: decelerating harder than this (a lift alone stays under it)
const THROTTLE: f64 = 0.08 * G; // driving out: accelerating more than this
const MARGIN: f64 = 0.8; // the kart's centre stays this far inside the edges (half a kart and a little)

/// How one corner was driven on one lap. Distances are metres from the corner's start (negative: before it).
#[derive(Serialize, Clone, Debug)]
pub struct CornerDrive {
    pub lap: usize,
    pub corner: usize,
    /// time from the end of the previous corner (at most 60 m before) to just after this one
    pub time: f64,
    pub entry_kmh: f64,
    pub min_kmh: f64,
    pub min_at: f64,
    pub exit_kmh: f64,
    /// how far before the corner braking began; None: no braking, only a lift
    pub brake_at: Option<f64>,
    pub brake_peak_g: f64,
    /// braking while already turning hard (over 0.4 g sideways)
    pub trail_s: f64,
    /// neither braking nor driving, nor turning hard
    pub coast_s: f64,
    /// where driving out began, after the slowest point
    pub throttle_at: Option<f64>,
    pub lateral_peak_g: f64,
    /// seconds slower than the best lap here (0 on the best lap)
    pub lost: f64,
}

/// Monotone distance (the solver can step back a little when slow).
fn monotone(d: &[f64]) -> Vec<f64> {
    let mut m = d.to_vec();
    for i in 1..m.len() {
        m[i] = m[i].max(m[i - 1]);
    }
    m
}
fn lap_base(l: &Lap, tr: &Trace, dm: &[f64], track: &Track) -> f64 {
    (lerp(l.start, &tr.t, dm) / track.length).round() * track.length
}

pub fn corner_drives(tr: &Trace, laps: &[Lap], cs: &[Corner], track: &Track) -> Vec<CornerDrive> {
    if tr.t.len() < 10 || cs.is_empty() {
        return vec![];
    }
    let dm = monotone(&tr.distance);
    let mut out = vec![];
    for l in laps {
        let base = lap_base(l, tr, &dm, track);
        for (k, c) in cs.iter().enumerate() {
            let (pv, nx) = (&cs[(k + cs.len() - 1) % cs.len()], &cs[(k + 1) % cs.len()]);
            let end = c.start + c.length;
            let mut pe = (pv.start + pv.length).rem_euclid(track.length);
            if pe > c.start {
                pe -= track.length;
            }
            let mut ns = nx.start;
            if ns < end {
                ns += track.length;
            }
            let (lo, hi) = ((c.start - 60.0).max(pe), (end + 20.0).min(ns));
            if hi - lo < 10.0 {
                continue;
            }
            let (t0, t1) = (lerp(base + lo, &dm, &tr.t), lerp(base + hi, &dm, &tr.t));
            let idx: Vec<usize> = (0..tr.t.len()).filter(|&i| tr.t[i] >= t0 && tr.t[i] <= t1).collect();
            if idx.len() < 5 {
                continue;
            }
            let x: Vec<f64> = idx.iter().map(|&i| dm[i] - base - c.start).collect(); // metres from the corner's start
            let (fa, sa, v): (Vec<f64>, Vec<f64>, Vec<f64>) = (
                idx.iter().map(|&i| tr.forward_accel[i]).collect(),
                idx.iter().map(|&i| tr.side_accel[i]).collect(),
                idx.iter().map(|&i| tr.speed[i]).collect(),
            );
            let inside: Vec<usize> = (0..x.len()).filter(|&j| x[j] >= 0.0 && x[j] <= c.length).collect();
            let jmin = inside
                .iter()
                .copied()
                .min_by(|a, b| v[*a].total_cmp(&v[*b]))
                .unwrap_or_else(|| (0..v.len()).min_by(|a, b| v[*a].total_cmp(&v[*b])).unwrap());
            // events must last two samples (0.2 s), as in the pothole-style detector: one noisy sample is not braking
            let held = |f: &dyn Fn(usize) -> bool, from: usize, to: usize| (from..to.saturating_sub(1)).find(|&j| f(j) && f(j + 1));
            let brake = held(&|j| fa[j] < -BRAKE && x[j] < 0.5 * c.length, 0, x.len());
            let drive = held(&|j| fa[j] > THROTTLE, jmin, x.len());
            let dt = crate::solver::T;
            let before: Vec<f64> = (0..x.len()).filter(|&j| x[j] < 0.0).map(|j| v[j]).collect();
            out.push(CornerDrive {
                lap: l.number,
                corner: c.number,
                time: t1 - t0,
                entry_kmh: before.iter().fold(v[0], |a, b| a.max(*b)) * 3.6,
                min_kmh: v[jmin] * 3.6,
                min_at: x[jmin],
                exit_kmh: v[v.len() - 1] * 3.6,
                brake_at: brake.map(|j| -x[j]),
                // up to the slowest point only: past it, the window can reach the braking for the next corner
                brake_peak_g: -fa[..=jmin].iter().fold(0.0f64, |a, b| a.min(*b)) / G,
                trail_s: (0..x.len()).filter(|&j| fa[j] < -BRAKE && sa[j].abs() > 0.4 * G).count() as f64 * dt,
                coast_s: (0..x.len()).filter(|&j| fa[j].abs() < THROTTLE && sa[j].abs() < 0.3 * G).count() as f64 * dt,
                throttle_at: drive.map(|j| x[j]),
                lateral_peak_g: sa.iter().fold(0.0f64, |a, b| a.max(b.abs())) / G,
                lost: 0.0,
            });
        }
    }
    if let Some(b) = laps.iter().find(|l| l.best) {
        let best: Vec<(usize, f64)> = out.iter().filter(|d| d.lap == b.number).map(|d| (d.corner, d.time)).collect();
        for d in &mut out {
            if let Some((_, t)) = best.iter().find(|(c, _)| *c == d.corner) {
                d.lost = d.time - t;
            }
        }
    }
    out
}

/// A sharp vertical jolt: on a kart, almost always a kerb. Lateral position is a share of the half width, left positive.
#[derive(Serialize, Clone, Debug)]
pub struct Kerb {
    pub t: f64,
    pub lap: Option<usize>,
    pub corner: Option<usize>,
    pub distance: f64,
    pub across: f64,
    /// on the inside of the corner (the apex kerb) or the outside (track-out)
    pub inside: Option<bool>,
    pub strength: f64,
}

fn moving_mean(x: &[f64], w: usize) -> Vec<f64> {
    let w = w.max(1);
    let mut c = vec![0.0; x.len() + 1];
    for i in 0..x.len() {
        c[i + 1] = c[i] + x[i];
    }
    (0..x.len())
        .map(|i| {
            let (a, b) = (i.saturating_sub(w / 2), (i + w - w / 2).min(x.len()));
            (c[b] - c[a]) / (b - a) as f64
        })
        .collect()
}

pub fn kerbs(accel: &[(f64, Vector3<f64>)], tr: &Trace, laps: &[Lap], cs: &[Corner], track: &Track) -> Vec<Kerb> {
    if accel.len() < 200 || tr.t.len() < 10 {
        return vec![];
    }
    let mut dts: Vec<f64> = accel.windows(2).map(|w| w[1].0 - w[0].0).filter(|d| *d > 0.0).collect();
    dts.sort_by(f64::total_cmp);
    let fs = 1.0 / dts[dts.len() / 2];
    if fs < 40.0 {
        return vec![]; // too slow to see a kerb
    }
    let win = |s: f64| (s * fs).round() as usize;
    // gravity, slowly, in the phone's own frame; the jolt is the change along it
    let (gx, gy, gz) = (
        moving_mean(&accel.iter().map(|a| a.1.x).collect::<Vec<_>>(), win(1.0)),
        moving_mean(&accel.iter().map(|a| a.1.y).collect::<Vec<_>>(), win(1.0)),
        moving_mean(&accel.iter().map(|a| a.1.z).collect::<Vec<_>>(), win(1.0)),
    );
    let vert: Vec<f64> = (0..accel.len())
        .map(|i| {
            let g = Vector3::new(gx[i], gy[i], gz[i]);
            let n = g.norm().max(1e-6);
            accel[i].1.dot(&g) / n - n
        })
        .collect();
    // about 3 to 25 Hz: the bump, not braking, cornering or engine hum
    let (fast, slow) = (moving_mean(&vert, win(0.02)), moving_mean(&vert, win(0.15)));
    let band: Vec<f64> = fast.iter().zip(&slow).map(|(a, b)| (a - b).powi(2)).collect();
    let rms: Vec<f64> = moving_mean(&band, win(0.25)).iter().map(|x| x.sqrt()).collect();
    let speed = |t: f64| lerp(t, &tr.t, &tr.speed);
    let moving: Vec<bool> = accel.iter().map(|a| a.0 >= tr.t[0] && a.0 <= tr.t[tr.t.len() - 1] && speed(a.0) > 4.0).collect();
    let mut on: Vec<f64> = (0..rms.len()).filter(|&i| moving[i]).map(|i| rms[i]).collect();
    if on.len() < 100 {
        return vec![];
    }
    on.sort_by(f64::total_cmp);
    let thr = on[(on.len() as f64 * 0.99) as usize];
    let dm = monotone(&tr.distance);
    let w = win(0.25);
    let mut out = vec![];
    for i in 0..rms.len() {
        if !moving[i] || rms[i] <= thr {
            continue;
        }
        let (a, b) = (i.saturating_sub(w), (i + w + 1).min(rms.len()));
        if (a..b).any(|j| rms[j] > rms[i]) {
            continue; // not the peak of this jolt
        }
        let t = accel[i].0;
        let d = lerp(t, &tr.t, &dm);
        let s = d.rem_euclid(track.length);
        let k = ((s / track.step) as usize).min(track.half_width.len() - 1);
        let across = lerp(t, &tr.t, &tr.offset) / track.half_width[k].max(0.5);
        let lap = laps.iter().find(|l| t >= l.start && t < l.start + l.time).map(|l| l.number);
        let c = cs.iter().find(|c| {
            let x = (s - c.start).rem_euclid(track.length);
            x <= c.length + 15.0 || x >= track.length - 10.0
        });
        out.push(Kerb {
            t,
            lap,
            corner: c.map(|c| c.number),
            distance: s,
            across,
            inside: c.map(|c| (c.side == "Left") == (across > 0.0)),
            strength: rms[i] / thr,
        });
    }
    out
}

/// The line a kart could take, and what it might be worth, against this session's best lap.
#[derive(Serialize, Clone, Debug)]
pub struct Ideal {
    /// metres left of the centre line at each point of the track map (every `step` metres)
    pub offset: Vec<f64>,
    pub step: f64,
    pub best_lap: usize,
    pub best_time: f64,
    /// the lap-time model, fitted to the best lap: its time on the driver's own line (a check against best_time), and
    /// the lap the ideal line is worth, scaled to the real lap (ideal_time = best_time x model ideal / model driven)
    pub model_time: f64,
    pub ideal_time: f64,
    pub gain: f64,
    pub corners: Vec<CornerGain>,
    pub model: Model,
}
#[derive(Serialize, Clone, Debug)]
pub struct CornerGain {
    pub corner: usize,
    pub gain: f64,
    pub min_kmh: f64,
    pub ideal_min_kmh: f64,
}
#[derive(Serialize, Clone, Copy, Debug)]
pub struct Model {
    pub lateral_g: f64,
    pub braking_g: f64,
    pub drive_g: f64,
    pub drive_fade: f64,
    pub scrub: f64,
    pub top_kmh: f64,
    pub speed_fit_kmh: f64,
}

fn closed_resample(p: &[[f64; 2]], step: f64) -> Vec<[f64; 2]> {
    let n = p.len();
    let mut cum = vec![0.0];
    for i in 0..n {
        let (a, b) = (p[i], p[(i + 1) % n]);
        cum.push(cum[i] + (b[0] - a[0]).hypot(b[1] - a[1]));
    }
    let m = (cum[n] / step).round().max(3.0) as usize;
    let st = cum[n] / m as f64;
    let mut k = 0;
    (0..m)
        .map(|i| {
            let s = i as f64 * st;
            while cum[k + 1] < s {
                k += 1;
            }
            let q = (s - cum[k]) / (cum[k + 1] - cum[k]).max(1e-9);
            let (a, b) = (p[k], p[(k + 1) % n]);
            [a[0] + (b[0] - a[0]) * q, a[1] + (b[1] - a[1]) * q]
        })
        .collect()
}
fn left_normals(p: &[[f64; 2]]) -> Vec<[f64; 2]> {
    let n = p.len();
    (0..n)
        .map(|i| {
            let (a, b) = (p[(i + n - 1) % n], p[(i + 1) % n]);
            let (dx, dy) = (b[0] - a[0], b[1] - a[1]);
            let l = dx.hypot(dy).max(1e-9);
            [-dy / l, dx / l]
        })
        .collect()
}
/// |curvature| of a closed line sampled every `step` metres, smoothed over 3 m like the track map's.
fn curvature(p: &[[f64; 2]], step: f64) -> Vec<f64> {
    let n = p.len();
    let h: Vec<f64> = (0..n)
        .map(|i| {
            let (a, b) = (p[(i + n - 1) % n], p[(i + 1) % n]);
            (b[1] - a[1]).atan2(b[0] - a[0])
        })
        .collect();
    let k: Vec<f64> = (0..n).map(|i| crate::track::wrap(h[(i + 2) % n] - h[(i + n - 2) % n]) / (4.0 * step)).collect();
    smooth(&k, 3.0 / step, true).iter().map(|x| x.abs()).collect()
}

/// Minimum-curvature line inside the edges: least squares on second differences, offsets bounded by the edges.
pub fn ideal_offsets(track: &Track) -> Vec<f64> {
    let n = track.xy.len();
    let lim: Vec<f64> = track.half_width.iter().map(|h| (h - MARGIN).max(0.1)).collect();
    let k = 4usize; // solve every 2 m, then interpolate: same line, a fraction of the work
    let mut refp: Vec<[f64; 2]> = (0..n).step_by(k).map(|i| track.xy[i]).collect();
    let mut lo: Vec<f64> = (0..n).step_by(k).map(|i| -lim[i]).collect();
    let mut hi: Vec<f64> = (0..n).step_by(k).map(|i| lim[i]).collect();
    let mut line = refp.clone();
    for _ in 0..3 {
        let m = refp.len();
        let nr = left_normals(&refp);
        // H = sum over x,y of (D2 diag(n))^T (D2 diag(n)); g = (D2 diag(n))^T D2 r
        let mut h = DMatrix::<f64>::zeros(m, m);
        let mut g = DVector::<f64>::zeros(m);
        for c in 0..2 {
            for i in 0..m {
                let js = [(i + m - 1) % m, i, (i + 1) % m];
                let w = [1.0, -2.0, 1.0];
                let r: f64 = (0..3).map(|q| w[q] * refp[js[q]][c]).sum();
                for a in 0..3 {
                    g[js[a]] += w[a] * nr[js[a]][c] * r;
                    for b in 0..3 {
                        h[(js[a], js[b])] += w[a] * nr[js[a]][c] * w[b] * nr[js[b]][c];
                    }
                }
            }
        }
        for i in 0..m {
            h[(i, i)] += 1e-6; // straight sections leave the offset free: keep the problem well posed
        }
        let x = box_qp(&h, &g, &lo, &hi);
        line = (0..m).map(|i| [refp[i][0] + x[i] * nr[i][0], refp[i][1] + x[i] * nr[i][1]]).collect();
        // re-linearise about the new line: its own normals, bounds measured from the track's centre
        refp = closed_resample(&line, 0.5 * k as f64);
        let mut l2 = vec![];
        let mut h2 = vec![];
        for p in &refp {
            let sp = track.project(p[0], p[1]);
            let j = ((sp.s / track.step) as usize).min(n - 1);
            l2.push(-lim[j] - sp.n);
            h2.push(lim[j] - sp.n);
        }
        lo = l2;
        hi = h2;
    }
    // offsets at every point of the track map
    let mut pts: Vec<(f64, f64)> = closed_resample(&line, 0.5)
        .iter()
        .map(|p| {
            let sp = track.project(p[0], p[1]);
            (sp.s, sp.n.clamp(-lim[((sp.s / track.step) as usize).min(n - 1)], lim[((sp.s / track.step) as usize).min(n - 1)]))
        })
        .collect();
    pts.sort_by(|a, b| a.0.total_cmp(&b.0));
    let (s, o): (Vec<f64>, Vec<f64>) = pts.into_iter().unzip();
    (0..n)
        .map(|i| {
            let x = i as f64 * track.step;
            // periodic interpolation across the finish line
            if x < s[0] || x > s[s.len() - 1] {
                let (s0, o0, s1, o1) = (s[s.len() - 1] - track.length, o[o.len() - 1], s[0], o[0]);
                let x = if x > s[s.len() - 1] { x - track.length } else { x };
                o0 + (o1 - o0) * (x - s0) / (s1 - s0).max(1e-9)
            } else {
                lerp(x, &s, &o)
            }
        })
        .collect()
}

/// min 1/2 x'Hx + g'x with lo <= x <= hi: projected Newton on the free set, a few dense solves.
fn box_qp(h: &DMatrix<f64>, g: &DVector<f64>, lo: &[f64], hi: &[f64]) -> Vec<f64> {
    let m = g.len();
    let mut x: Vec<f64> = (0..m).map(|i| 0.0f64.clamp(lo[i], hi[i])).collect();
    let mut fixed = vec![false; m];
    for _ in 0..60 {
        let xv = DVector::from_vec(x.clone());
        let grad = h * &xv + g;
        // release bounds whose gradient points inward, fix those pushing outward
        let mut changed = false;
        for i in 0..m {
            let at_lo = x[i] <= lo[i] + 1e-9 && grad[i] > 0.0;
            let at_hi = x[i] >= hi[i] - 1e-9 && grad[i] < 0.0;
            let f = at_lo || at_hi;
            if f != fixed[i] {
                fixed[i] = f;
                changed = true;
            }
        }
        let free: Vec<usize> = (0..m).filter(|&i| !fixed[i]).collect();
        if free.is_empty() {
            break;
        }
        let mut hf = DMatrix::<f64>::zeros(free.len(), free.len());
        let mut rhs = DVector::<f64>::zeros(free.len());
        for (a, &i) in free.iter().enumerate() {
            let mut r = -g[i];
            for j in 0..m {
                if fixed[j] {
                    r -= h[(i, j)] * x[j];
                }
            }
            rhs[a] = r;
            for (b, &j) in free.iter().enumerate() {
                hf[(a, b)] = h[(i, j)];
            }
        }
        let Some(ch) = hf.cholesky() else { break };
        let y = ch.solve(&rhs);
        let mut moved = 0.0f64;
        for (a, &i) in free.iter().enumerate() {
            let v = y[a].clamp(lo[i], hi[i]);
            moved = moved.max((v - x[i]).abs());
            x[i] = v;
        }
        if !changed && moved < 1e-4 {
            break;
        }
    }
    x
}

/// Quasi-steady point mass on a line: grip ellipse, braking, drive that fades with speed, scrub in corners.
fn simulate(k: &[f64], m: &Model, step: f64) -> (f64, Vec<f64>) {
    let (alat, abrk, a0, a1, cs, vtop) = (m.lateral_g * G, m.braking_g * G, m.drive_g * G, m.drive_fade, m.scrub, m.top_kmh / 3.6);
    let n = k.len();
    let mut v: Vec<f64> = k.iter().map(|c| (alat / c.max(1e-6)).sqrt().min(vtop)).collect();
    for _ in 0..2 {
        for i in 1..2 * n {
            let (j0, j1) = ((i - 1) % n, i % n);
            let ay = v[j0].powi(2) * k[j0];
            let room = (1.0 - (ay / alat).powi(2)).max(0.0).sqrt();
            let ax = (a0 - a1 * v[j0]).max(0.0) * room - cs * ay;
            v[j1] = v[j1].min((v[j0].powi(2) + 2.0 * ax * step).max(0.25).sqrt());
        }
        for i in (1..=2 * n).rev() {
            let (j1, j0) = (i % n, (i - 1) % n);
            let ay = v[j1].powi(2) * k[j1];
            let room = (1.0 - (ay / alat).powi(2)).max(0.0).sqrt();
            v[j0] = v[j0].min((v[j1].powi(2) + 2.0 * (abrk * room + cs * ay) * step).sqrt());
        }
    }
    (v.iter().map(|x| step / x).sum(), v)
}

/// Nelder-Mead on a few parameters; enough for fitting the lap-time model.
fn nelder_mead(f: &dyn Fn(&[f64]) -> f64, x0: &[f64], scale: &[f64], iters: usize) -> Vec<f64> {
    let d = x0.len();
    let mut s: Vec<(Vec<f64>, f64)> = (0..=d)
        .map(|i| {
            let mut x = x0.to_vec();
            if i > 0 {
                x[i - 1] += scale[i - 1];
            }
            let fx = f(&x);
            (x, fx)
        })
        .collect();
    for _ in 0..iters {
        s.sort_by(|a, b| a.1.total_cmp(&b.1));
        let c: Vec<f64> = (0..d).map(|j| s[..d].iter().map(|p| p.0[j]).sum::<f64>() / d as f64).collect();
        let at = |t: f64| -> Vec<f64> { (0..d).map(|j| c[j] + t * (s[d].0[j] - c[j])).collect() };
        let xr = at(-1.0);
        let fr = f(&xr);
        if fr < s[0].1 {
            let xe = at(-2.0);
            let fe = f(&xe);
            s[d] = if fe < fr { (xe, fe) } else { (xr, fr) };
        } else if fr < s[d - 1].1 {
            s[d] = (xr, fr);
        } else {
            let xc = at(0.5);
            let fc = f(&xc);
            if fc < s[d].1 {
                s[d] = (xc, fc);
            } else {
                let b = s[0].0.clone();
                for p in s.iter_mut().skip(1) {
                    p.0 = (0..d).map(|j| b[j] + 0.5 * (p.0[j] - b[j])).collect();
                    p.1 = f(&p.0);
                }
            }
        }
    }
    s.sort_by(|a, b| a.1.total_cmp(&b.1));
    s[0].0.clone()
}

pub fn ideal(tr: &Trace, laps: &[Lap], cs: &[Corner], track: &Track) -> Option<Ideal> {
    let best = laps.iter().find(|l| l.best)?;
    let idx: Vec<usize> = (0..tr.t.len()).filter(|&i| tr.t[i] >= best.start && tr.t[i] <= best.start + best.time).collect();
    if idx.len() < 50 {
        return None;
    }
    let step = 0.5;
    // the best lap's own line, smoothed over 3 m: the solved path wanders by about that much, and to the lap-time model
    // that wander is extra curvature (tested against video-measured paths of the same laps)
    let raw: Vec<[f64; 2]> = idx.iter().map(|&i| [tr.x[i], tr.y[i]]).collect();
    let mut arc = vec![0.0];
    for w in raw.windows(2) {
        arc.push(arc[arc.len() - 1] + (w[1][0] - w[0][0]).hypot(w[1][1] - w[0][1]));
    }
    let even = closed_resample(&raw, step);
    let (sx, sy) = (
        smooth(&even.iter().map(|p| p[0]).collect::<Vec<_>>(), 3.0 / step, true),
        smooth(&even.iter().map(|p| p[1]).collect::<Vec<_>>(), 3.0 / step, true),
    );
    let drv = closed_resample(&sx.iter().zip(&sy).map(|(x, y)| [*x, *y]).collect::<Vec<_>>(), step);
    let total = arc[arc.len() - 1];
    let sp: Vec<f64> = idx.iter().map(|&i| tr.speed[i]).collect();
    let v_meas: Vec<f64> = (0..drv.len()).map(|i| lerp(i as f64 * total / drv.len() as f64, &arc, &sp)).collect();
    let on_line = |off: &[f64]| -> Vec<[f64; 2]> {
        (0..track.xy.len())
            .map(|i| {
                let (s, c) = track.heading[i].sin_cos();
                [track.xy[i][0] - s * off[i], track.xy[i][1] + c * off[i]]
            })
            .collect()
    };
    let k_drv = curvature(&drv, step);
    let st_drv = {
        let m = drv.len();
        (0..m).map(|i| (drv[(i + 1) % m][0] - drv[i][0]).hypot(drv[(i + 1) % m][1] - drv[i][1])).sum::<f64>() / m as f64
    };
    // fitted so the model drives this lap at this lap's speed
    let mv: Vec<f64> = (0..tr.t.len()).filter(|&i| tr.speed[i] > 4.0).map(|i| tr.forward_accel[i]).collect();
    let mut sorted = mv.clone();
    sorted.sort_by(f64::total_cmp);
    // the trace's own peak braking reads low (it is smoothed), so it is only a floor for the fitted value
    let floor = (-sorted.get((sorted.len() as f64 * 0.007) as usize).copied().unwrap_or(-0.4 * G) / G).clamp(0.3, 1.0);
    let top = sp.iter().fold(0.0f64, |a, b| a.max(*b)) * 3.6;
    let mk = |q: &[f64]| Model {
        lateral_g: q[0],
        braking_g: q[5],
        drive_g: q[1],
        drive_fade: q[2],
        scrub: q[3],
        top_kmh: q[4],
        speed_fit_kmh: 0.0,
    };
    let cost = |q: &[f64]| -> f64 {
        if q.iter().any(|x| *x < 0.0) || q[0] < 0.3 || q[4] < 10.0 || q[5] < floor || q[5] > 1.5 {
            return 1e9;
        }
        let (_, v) = simulate(&k_drv, &mk(q), st_drv);
        (v.iter().zip(&v_meas).map(|(a, b)| (a - b).powi(2)).sum::<f64>() / v.len() as f64).sqrt()
    };
    let q = nelder_mead(&cost, &[1.0, 0.45, 0.02, 0.05, top * 1.02, floor.max(0.6)], &[0.2, 0.1, 0.01, 0.03, 4.0, 0.15], 800);
    let mut model = mk(&q);
    model.speed_fit_kmh = cost(&q) * 3.6;
    // the ideal line through the same model
    let off = ideal_offsets(track);
    let ideal_line = closed_resample(&on_line(&off), step);
    let st_id = {
        let n = ideal_line.len();
        (0..n).map(|i| (ideal_line[(i + 1) % n][0] - ideal_line[i][0]).hypot(ideal_line[(i + 1) % n][1] - ideal_line[i][1])).sum::<f64>()
            / n as f64
    };
    let (t_drv, v_drv) = simulate(&k_drv, &model, st_drv);
    let (t_id, v_id) = simulate(&curvature(&ideal_line, st_id), &model, st_id);
    // time per corner zone (20 m before one corner to 20 m before the next), both lines placed by the track map
    let zone = |p: &[[f64; 2]], v: &[f64], st: f64| -> Vec<(f64, f64)> {
        let mut out = vec![(0.0, f64::INFINITY); cs.len()];
        for (i, q) in p.iter().enumerate() {
            let s = track.project(q[0], q[1]).s;
            let z = (0..cs.len()).rev().find(|&z| {
                (s - (cs[z].start - 20.0)).rem_euclid(track.length)
                    < ((cs[(z + 1) % cs.len()].start - 20.0) - (cs[z].start - 20.0)).rem_euclid(track.length).max(1.0)
            });
            if let Some(z) = z {
                out[z].0 += st / v[i];
                out[z].1 = out[z].1.min(v[i]);
            }
        }
        out
    };
    let (zd, zi) = (zone(&drv, &v_drv, st_drv), zone(&ideal_line, &v_id, st_id));
    Some(Ideal {
        offset: off.iter().map(|x| (x * 100.0).round() / 100.0).collect(),
        step: track.step,
        best_lap: best.number,
        best_time: best.time,
        model_time: t_drv,
        // the model's ratio, applied to the real lap: the model's own error on this lap then cancels
        // a lap already as good as the model's line: nothing to gain (never a "better" line that is slower)
        ideal_time: best.time * (t_id / t_drv).min(1.0),
        gain: best.time * (1.0 - t_id / t_drv).max(0.0),
        corners: cs
            .iter()
            .enumerate()
            .map(|(z, c)| CornerGain { corner: c.number, gain: zd[z].0 - zi[z].0, min_kmh: zd[z].1 * 3.6, ideal_min_kmh: zi[z].1 * 3.6 })
            .collect(),
        model,
    })
}
