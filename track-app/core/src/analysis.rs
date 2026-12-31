//! From solved motion to what the driver sees: laps, sectors, control estimates, turn calls and coaching.
use crate::{
    solver::{Solution, T},
    track::Track,
};
use serde::Serialize;

const G: f64 = 9.81;
const WHEELBASE: f64 = 1.05;
const DRAG: f64 = 0.003;
const ROLL: f64 = 0.25;
const ENGINE_BRAKE: f64 = 0.30; // generic kart, m/s² terms

/// Gaussian smoothing with mirrored ends, or wrapped for a closed track.
pub fn smooth(x: &[f64], sigma: f64, closed: bool) -> Vec<f64> {
    let (r, n) = ((4.0 * sigma).ceil() as isize, x.len() as isize);
    let k: Vec<f64> = (-r..=r).map(|i| (-0.5 * (i as f64 / sigma).powi(2)).exp()).collect();
    let sum: f64 = k.iter().sum();
    (0..n)
        .map(|i| {
            (-r..=r)
                .map(|d| {
                    let j = i + d;
                    let j = if closed {
                        j.rem_euclid(n)
                    } else {
                        let m = j.rem_euclid(2 * n);
                        if m < n {
                            m
                        } else {
                            2 * n - 1 - m
                        }
                    };
                    x[j as usize] * k[(d + r) as usize]
                })
                .sum::<f64>()
                / sum
        })
        .collect()
}
pub fn lerp(x: f64, t: &[f64], v: &[f64]) -> f64 {
    let i = t.partition_point(|a| *a <= x);
    if i == 0 {
        v[0]
    } else if i == t.len() {
        v[i - 1]
    } else {
        v[i - 1] + (v[i] - v[i - 1]) * (x - t[i - 1]) / (t[i] - t[i - 1]).max(1e-12)
    }
}
fn grad(x: &[f64]) -> Vec<f64> {
    let n = x.len();
    (0..n)
        .map(|i| {
            let (a, b) = (i.saturating_sub(1), (i + 1).min(n - 1));
            (x[b] - x[a]) / ((b - a) as f64 * T)
        })
        .collect()
}
fn pct(mut v: Vec<f64>, q: f64) -> f64 {
    if v.is_empty() {
        return 0.0;
    }
    v.sort_by(f64::total_cmp);
    let u = q * (v.len() - 1) as f64;
    let i = u as usize;
    v[i] + (v[(i + 1).min(v.len() - 1)] - v[i]) * (u - i as f64)
}

#[derive(Serialize, Default)]
pub struct Trace {
    pub t: Vec<f64>,
    pub x: Vec<f64>,
    pub y: Vec<f64>,
    pub speed: Vec<f64>,
    pub course: Vec<f64>,
    pub distance: Vec<f64>,
    pub offset: Vec<f64>,
    pub side_accel: Vec<f64>,
    pub forward_accel: Vec<f64>,
    pub steer_est: Vec<f64>,
    pub throttle_est: Vec<f64>,
    pub brake_est: Vec<f64>,
    pub position_sd: Vec<f64>,
}
#[derive(Serialize)]
pub struct Lap {
    pub number: usize,
    pub start: f64,
    pub time: f64,
    pub sectors: Vec<f64>,
    pub best: bool,
    pub off_track: bool,
    /// A lap with a stop in it (the pits, a spin and restart) or far slower than the rest: not a racing lap, never the best
    pub pit: bool,
}
#[derive(Serialize, Clone)]
pub struct Corner {
    pub number: usize,
    pub start: f64,
    pub length: f64,
    pub side: &'static str,
    pub grade: u8,
    pub radius: f64,
    pub call: String,
}
#[derive(Serialize)]
pub struct Call {
    pub t: f64,
    pub corner: usize,
    pub text: String,
}
#[derive(Serialize)]
pub struct Tip {
    pub lap: usize,
    pub corner: usize,
    pub loss: f64,
    pub reasons: Vec<String>,
}
#[derive(Serialize)]
pub struct Report {
    pub track: String,
    pub trace: Trace,
    pub laps: Vec<Lap>,
    pub corners: Vec<Corner>,
    pub calls: Vec<Call>,
    pub tips: Vec<Tip>,
}

pub fn trace(sol: &Solution, track: &Track) -> Trace {
    let n = sol.t.len();
    let mut o = Trace { t: sol.t.clone(), position_sd: sol.sigma.clone(), ..Default::default() };
    let spots = track.follow(sol.t.iter().zip(&sol.p).map(|(t, p)| (*t, p.x, p.y)));
    let sm = |f: &dyn Fn(usize) -> f64| grad(&smooth(&(0..n).map(f).collect::<Vec<_>>(), 0.7, false));
    let (ax, ay) = (sm(&|i| sol.v[i].x), sm(&|i| sol.v[i].y));
    let mut course = 0.0;
    for i in 0..n {
        let v = sol.v[i].xy();
        let sp = v.norm();
        let u = v / sp.max(0.5);
        if sp > 1.0 {
            course = v.y.atan2(v.x);
        }
        o.x.push(sol.p[i].x);
        o.y.push(sol.p[i].y);
        o.speed.push(sp);
        o.course.push(course);
        o.offset.push(spots[i].n);
        o.side_accel.push(u.x * ay[i] - u.y * ax[i]);
        o.forward_accel.push(u.x * ax[i] + u.y * ay[i] + G * spots[i].grade);
    }
    o.distance = track.unwrap(spots.iter().map(|s| s.s));
    controls(&mut o);
    o
}

fn controls(o: &mut Trace) {
    let n = o.t.len();
    let v: Vec<f64> = o.speed.iter().map(|v| v.max(3.0)).collect();
    o.steer_est = (0..n).map(|i| if o.speed[i] > 3.0 { (WHEELBASE * o.side_accel[i] / v[i].powi(2)).atan() } else { 0.0 }).collect();
    // push = engine force per kg, after adding back drag, rolling loss and tyre scrub
    let push: Vec<f64> =
        (0..n).map(|i| o.forward_accel[i] + (o.side_accel[i] * o.steer_est[i].sin()).abs() * 0.57 + ROLL + DRAG * v[i].powi(2)).collect();
    let go: Vec<usize> = (0..n).filter(|&i| o.speed[i] > 5.0 && push[i] > ROLL + DRAG * v[i].powi(2)).step_by((n / 4000).max(1)).collect();
    // today's own full-throttle limit: min(a0, power / speed), fitted to the strongest 7% of moments
    let mut best = (f64::INFINITY, 4.0, 45.0);
    for a in 0..26 {
        let a0 = 2.0 + 0.2 * a as f64;
        for p in 0..36 {
            let pw = 20.0 + 2.0 * p as f64;
            let c: f64 = go
                .iter()
                .map(|&i| {
                    let e = push[i] - a0.min(pw / v[i]);
                    if e > 0.0 {
                        0.93 * e
                    } else {
                        -0.07 * e
                    }
                })
                .sum();
            if c < best.0 {
                best = (c, a0, pw);
            }
        }
    }
    let slow: Vec<f64> = push.iter().map(|p| (-(p + ENGINE_BRAKE) - 0.15).max(0.0)).collect();
    let hard = pct((0..n).filter(|&i| o.speed[i] > 5.0).map(|i| slow[i]).collect(), 0.995).max(1.0);
    for i in 0..n {
        let m = o.speed[i] > 1.5;
        let b = (slow[i] / hard).clamp(0.0, 1.0);
        let top = best.1.min(best.2 / v[i]);
        o.brake_est.push(if m { b } else { 0.0 });
        o.throttle_est.push(if m && b <= 0.05 { ((push[i] + ENGINE_BRAKE) / (top + ENGINE_BRAKE)).clamp(0.0, 1.0) } else { 0.0 });
    }
}

/// Exact moments of passing a line at `at` metres, once per lap: from the drive's distance round the track (the same followed distance as
/// everything else), sampled every 20 ms.
fn passes(tr: &Trace, track: &Track, at: f64) -> Vec<(i64, f64)> {
    let (t0, t1) = (tr.t[0], tr.t[tr.t.len() - 1]);
    let m = ((t1 - t0) / 0.02) as usize;
    let ts: Vec<f64> = (0..m).map(|i| t0 + i as f64 * 0.02).collect();
    let d: Vec<f64> = ts.iter().map(|&t| lerp(t, &tr.t, &tr.distance)).collect();
    let (mut out, mut top) = (vec![], d[0]);
    for i in 1..m {
        // far behind the furthest point reached: not driving backwards, but placed afresh (out of the pits, found again); count on from
        // here
        if d[i] < top - 50.0 {
            top = d[i];
        }
        if d[i] > top {
            let (a, b) = (((top - at) / track.length).floor() as i64, ((d[i] - at) / track.length).floor() as i64);
            for k in a + 1..=b {
                let goal = k as f64 * track.length + at;
                out.push((k, ts[i - 1] + 0.02 * ((goal - d[i - 1]) / (d[i] - d[i - 1])).clamp(0.0, 1.0)));
            }
            top = d[i];
        }
    }
    out
}

pub fn laps(_sol: &Solution, tr: &Trace, track: &Track) -> Vec<Lap> {
    let line = passes(tr, track, 0.0);
    let marks: Vec<_> = track.sectors.iter().map(|&s| passes(tr, track, s)).collect();
    let mut out: Vec<Lap> = line
        .windows(2)
        .enumerate()
        .map(|(i, w)| {
            let ((k, a), (_, b)) = (w[0], w[1]);
            let mut cut = vec![a];
            for m in &marks {
                if let Some(x) = m.iter().find(|x| x.0 == k) {
                    cut.push(x.1);
                }
            }
            cut.push(b);
            // off the track: well beyond the edge (more than a phone's position is uncertain) for over 1.5 s; one wild reading is not a
            // lap cut
            let (mut run, mut off) = (0.0, false);
            let mut stop = (0.0, 0.0f64);
            for i in 1..tr.t.len() {
                let t = tr.t[i];
                if t < a || t >= b {
                    continue;
                }
                let dt = t - tr.t[i - 1];
                let hw = track.half_width[(tr.distance[i].rem_euclid(track.length) / track.step) as usize % track.half_width.len()];
                if tr.offset[i].abs() > hw + track.edge_sd + (3.0 * tr.position_sd[i]).max(2.5) {
                    run += dt;
                    off |= run > 1.5;
                } else {
                    run = 0.0;
                }
                if tr.speed[i] < 1.5 {
                    stop.0 += dt;
                    stop.1 = stop.1.max(stop.0);
                } else {
                    stop.0 = 0.0;
                }
            }
            Lap {
                number: i + 1,
                start: a,
                time: b - a,
                sectors: cut.windows(2).map(|c| c[1] - c[0]).collect(),
                best: false,
                off_track: off,
                pit: stop.1 > 4.0,
            }
        })
        .collect();
    let mut times: Vec<f64> = out.iter().filter(|l| !l.pit).map(|l| l.time).collect();
    times.sort_by(|a, b| a.total_cmp(b));
    if let Some(&median) = times.get(times.len() / 2) {
        for l in out.iter_mut() {
            l.pit |= l.time > 1.4 * median;
        }
    }
    if let Some(i) = (0..out.len()).filter(|&i| !out[i].pit).min_by(|&a, &b| out[a].time.total_cmp(&out[b].time)) {
        out[i].best = true;
    }
    out
}

pub fn corners(track: &Track) -> Vec<Corner> {
    let k = smooth(&track.curvature, 3.0 / track.step, true);
    let n = k.len();
    let z = (0..n).min_by(|&a, &b| k[a].abs().total_cmp(&k[b].abs())).unwrap(); // start on a straight, so no corner is split
    let kk = |i: usize| k[(z + i) % n];
    let lab = |i: usize| if kk(i).abs() > 1.0 / 75.0 { kk(i).signum() } else { 0.0 };
    let (mut out, mut i) = (vec![], 0);
    while i < n {
        let l = lab(i);
        if l == 0.0 {
            i += 1;
            continue;
        }
        let mut j = i;
        while j < n && lab(j) == l {
            j += 1;
        }
        let seg: Vec<f64> = (i..j).map(|q| kk(q).abs()).collect();
        i = j;
        let start = j - seg.len();
        if (seg.iter().sum::<f64>() * track.step).to_degrees() < 18.0 {
            continue;
        }
        let r = 1.0 / seg.iter().fold(0.0f64, |a, b| a.max(*b));
        let th = (seg.len() / 3).max(1);
        let mean = |s: &[f64]| s.iter().sum::<f64>() / s.len() as f64;
        let (a, b) = (mean(&seg[..th]), mean(&seg[seg.len() - th..]));
        let grade = [14.0, 21.0, 29.0, 39.0, 52.0].iter().position(|x| r < *x).unwrap_or(5) as u8 + 1;
        let side = if l > 0.0 { "Left" } else { "Right" };
        let length = seg.len() as f64 * track.step;
        let call = format!(
            "{side} {grade}{}{}",
            if length > 55.0 { ", long" } else { "" },
            if b > 1.35 * a {
                ", tightens"
            } else if a > 1.35 * b {
                ", opens"
            } else {
                ""
            }
        );
        out.push(Corner { number: 0, start: (z + start) as f64 * track.step % track.length, length, side, grade, radius: r, call });
    }
    out.sort_by(|a, b| a.start.total_cmp(&b.start));
    let m = out.len();
    let next: Vec<_> = (0..m)
        .map(|i| {
            let q = &out[(i + 1) % m];
            (q.start, q.side, q.grade)
        })
        .collect();
    for (i, c) in out.iter_mut().enumerate() {
        c.number = i + 1;
        if m > 1 && (next[i].0 - c.start - c.length).rem_euclid(track.length) < 15.0 {
            c.call += &format!(", into {} {}", next[i].1.to_lowercase(), next[i].2);
        }
    }
    out
}

/// Each call ends about 1.6 s before its corner.
pub fn calls(tr: &Trace, cs: &[Corner], track: &Track) -> Vec<Call> {
    let mut out = vec![];
    for c in cs {
        let talk = 0.35 * c.call.split_whitespace().count() as f64 + 0.2;
        let gap = |i: usize| (c.start - tr.distance[i]).rem_euclid(track.length);
        let lead = |i: usize| tr.speed[i] * (talk + 1.6);
        let mut last = -99.0;
        for i in 1..tr.t.len() {
            if tr.speed[i] > 4.0
                && gap(i) <= lead(i)
                && gap(i - 1) > lead(i - 1)
                && gap(i - 1) < 0.5 * track.length
                && tr.t[i] - last > 10.0
            {
                last = tr.t[i];
                out.push(Call { t: last, corner: c.number, text: c.call.clone() });
            }
        }
    }
    out.sort_by(|a, b| a.t.total_cmp(&b.t));
    out
}

/// Compare every corner with the best lap. Differences smaller than the likely error are left out.
pub fn tips(tr: &Trace, laps: &[Lap], cs: &[Corner], track: &Track) -> Vec<Tip> {
    let Some(best) = laps.iter().position(|l| l.best) else { return vec![] };
    let mut d = tr.distance.clone();
    for i in 1..d.len() {
        d[i] = d[i].max(d[i - 1]);
    }
    let base: Vec<f64> = laps.iter().map(|l| (lerp(l.start, &tr.t, &d) / track.length).round() * track.length).collect();
    let look = |l: usize, c: &Corner| {
        let (a, b) = (c.start - 35.0, c.start + c.length + 15.0);
        let g: Vec<f64> = (0..120).map(|i| a + (b - a) * i as f64 / 119.0).collect();
        let t: Vec<f64> = g.iter().map(|x| lerp(base[l] + x, &d, &tr.t)).collect();
        let v: Vec<f64> = t.iter().map(|x| lerp(*x, &tr.t, &tr.speed) * 3.6).collect();
        let on = t.iter().position(|x| lerp(*x, &tr.t, &tr.brake_est) > 0.2);
        (t[119] - t[0], v.iter().fold(f64::INFINITY, |a, b| a.min(*b)), on.map(|i| c.start - g[i]), v[119])
    };
    let mut out = vec![];
    for c in cs {
        if c.start < 35.0 || c.start + c.length + 15.0 > track.length {
            continue;
        }
        let y = look(best, c);
        for l in 0..laps.len() {
            if l == best {
                continue;
            }
            let x = look(l, c);
            let loss = x.0 - y.0;
            if loss < 0.06 {
                continue;
            }
            let mut reasons = vec![];
            if let (Some(a), Some(b)) = (x.2, y.2) {
                if a - b > 3.0 {
                    reasons.push(format!("braked {:.0} m earlier", a - b));
                }
            }
            if y.1 - x.1 > 1.5 {
                reasons.push(format!("minimum speed {:.0} km/h lower", y.1 - x.1));
            }
            if y.3 - x.3 > 1.5 {
                reasons.push(format!("exit {:.0} km/h slower", y.3 - x.3));
            }
            if reasons.is_empty() {
                reasons.push("longer or slower line".into());
            }
            out.push(Tip { lap: l + 1, corner: c.number, loss, reasons });
        }
    }
    out.sort_by(|a, b| b.loss.total_cmp(&a.loss));
    out
}

pub fn report(sol: &Solution, track: &Track) -> Report {
    let tr = trace(sol, track);
    let l = laps(sol, &tr, track);
    let c = corners(track);
    Report { track: track.name.clone(), calls: calls(&tr, &c, track), tips: tips(&tr, &l, &c, track), trace: tr, laps: l, corners: c }
}
