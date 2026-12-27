//! Makes a track map from a recording of someone going round both edges, starting and ending at the finish line.
//! Marks in the recording: "left" or "right" (a loop of that edge starts), "end" (back at the line), "cancel", "sector".
//!
//! Every loop has its own GPS error. Loops of one edge are averaged. The error between the two edges shows up as a
//! track that looks wider in one compass direction and narrower in the opposite one, so it can be measured and removed.
use crate::{
    analysis::{lerp, smooth},
    format::Session,
    solver::{self, Solution},
    track::{to_local, Track},
};
use nalgebra::{Matrix3, Vector2, Vector3};
use serde_json::json;

type P = Vector2<f64>;
const STEP: f64 = 0.5;

struct Loop {
    left: bool,
    line: Vec<P>,
    gap: f64,
    height: Option<Vec<f64>>,
    sectors: Vec<P>,
}

fn normal(l: &[P], i: usize) -> (P, P) {
    let n = l.len();
    let d = (l[(i + 2) % n] - l[(i + n - 2) % n]).normalize();
    (d, P::new(-d.y, d.x))
}

/// Evenly spaced points round a closed line, with values carried along.
fn even(l: &[P], z: Option<&[f64]>) -> (Vec<P>, Option<Vec<f64>>) {
    let n = l.len();
    let mut c = vec![0.0];
    for i in 0..n {
        c.push(c[i] + (l[(i + 1) % n] - l[i]).norm());
    }
    let ext = |f: &dyn Fn(usize) -> f64| (0..=n).map(|i| f(i % n)).collect::<Vec<_>>();
    let m = (c[n] / STEP).round().max(20.0) as usize;
    let at: Vec<f64> = (0..m).map(|i| i as f64 * c[n] / m as f64).collect();
    let (x, y) = (ext(&|i| l[i].x), ext(&|i| l[i].y));
    (
        at.iter().map(|&s| P::new(lerp(s, &c, &x), lerp(s, &c, &y))).collect(),
        z.map(|z| {
            let z = ext(&|i| z[i]);
            at.iter().map(|&s| lerp(s, &c, &z)).collect()
        }),
    )
}
fn soften(l: &[P], metres: f64) -> Vec<P> {
    let f = |k: usize| smooth(&l.iter().map(|p| p[k]).collect::<Vec<_>>(), metres / STEP, true);
    f(0).into_iter().zip(f(1)).map(|(x, y)| P::new(x, y)).collect()
}

/// Sideways distance (left positive) from each point of `a` to line `b`, looking straight across. None where nothing is found.
fn across(a: &[P], b: &[P], reach: f64) -> Vec<Option<(f64, usize)>> {
    (0..a.len())
        .map(|i| {
            let (d, n) = normal(a, i);
            let mut best: Option<(f64, usize)> = None;
            for k in 0..b.len() {
                let (q, r) = (b[k] - a[i], b[(k + 1) % b.len()] - a[i]);
                let (u, v) = (q.dot(&d), r.dot(&d));
                if u <= 0.0 && v > 0.0 {
                    let s = q.dot(&n) + (r - q).dot(&n) * (-u / (v - u));
                    if s.abs() < reach && best.is_none_or(|x| s.abs() < x.0.abs()) {
                        best = Some((s, k));
                    }
                }
            }
            best
        })
        .collect()
}
/// Fill holes from their neighbours round the loop.
fn fill(v: &[Option<f64>]) -> Option<Vec<f64>> {
    let n = v.len();
    let known: Vec<(f64, f64)> = (0..3 * n).filter_map(|i| v[i % n].map(|x| (i as f64, x))).collect();
    if known.len() < 3 * n / 2 {
        return None;
    }
    let (t, x): (Vec<f64>, Vec<f64>) = known.into_iter().unzip();
    Some((0..n).map(|i| lerp((i + n) as f64, &t, &x)).collect())
}
fn nearest(l: &[P], p: &P) -> usize {
    (0..l.len()).min_by(|&a, &b| (l[a] - p).norm_squared().total_cmp(&(l[b] - p).norm_squared())).unwrap()
}
fn median(mut v: Vec<f64>) -> f64 {
    v.sort_by(f64::total_cmp);
    v[v.len() / 2]
}
/// Average of positions round a loop of length n.
fn round_mean(v: &[f64], n: f64) -> f64 {
    let k = std::f64::consts::TAU / n;
    let (s, c) = v.iter().fold((0.0, 0.0), |a, x| (a.0 + (x * k).sin(), a.1 + (x * k).cos()));
    (s.atan2(c) / k).rem_euclid(n)
}

fn one_loop(s: &Session, sol: &Solution, left: bool, a: f64, b: f64, sectors: &[f64], reach: f64) -> Result<Loop, String> {
    let side = if left { "left" } else { "right" };
    let m = ((b - a) / 0.1).max(1.0) as usize;
    let t: Vec<f64> = (0..=m).map(|i| a + (b - a) * i as f64 / m as f64).collect();
    let raw: Vec<P> = t.iter().map(|&t| sol.at(t).0).collect();
    let sm = |k: usize| smooth(&raw.iter().map(|p| p[k]).collect::<Vec<_>>(), 8.0, false);
    let (x, y) = (sm(0), sm(1));
    // start and end: averages while standing at the line
    let ends = |i: usize| {
        let w = &raw[i.saturating_sub(10)..(i + 10).min(raw.len())];
        w.iter().sum::<P>() / w.len() as f64
    };
    let (first, last) = (ends(0), ends(m));
    let gap = last - first;
    let (mut line, mut time) = (vec![first], vec![a]);
    for i in 0..=m {
        let p = P::new(x[i], y[i]);
        if (p - line[line.len() - 1]).norm() >= STEP {
            line.push(p);
            time.push(t[i]);
        }
    }
    let n = line.len();
    let length = n as f64 * STEP;
    if length < 60.0 {
        return Err(format!("The {side} edge is only {length:.0} m long. Go all the way round before pressing Back at the finish line."));
    }
    if gap.norm() > reach {
        return Err(format!(
            "The {side} edge ended {:.0} m from where it started. Start and end every lap standing at the finish line.",
            gap.norm()
        ));
    }
    for (i, p) in line.iter_mut().enumerate() {
        *p -= gap * (i as f64 / (n - 1) as f64 - 0.5);
    } // spread the closing error evenly, without moving the loop as a whole
    let marks = sectors.iter().filter(|q| **q > a && **q < b).map(|q| line[time.partition_point(|x| x < q).min(n - 1)]).collect();
    let (bt, bh): (Vec<f64>, Vec<f64>) =
        s.baro.iter().filter(|q| q.0 > a - 5.0 && q.0 < b + 5.0).map(|q| (q.0, 44330.0 * (1.0 - (q.1 / 1013.25).powf(0.1903)))).unzip();
    let height = (bt.len() > 50 && bt.windows(2).all(|w| w[1] - w[0] < 5.0)).then(|| {
        let rate = bt.len() as f64 / (bt[bt.len() - 1] - bt[0]);
        let h = smooth(&bh, 2.0 * rate, false);
        let z: Vec<f64> = time.iter().map(|&q| lerp(q, &bt, &h)).collect();
        let ramp = z[n - 1] - z[0];
        (0..n).map(|i| z[i] - z[0] - ramp * i as f64 / (n - 1) as f64).collect::<Vec<_>>()
    });
    let (line, height) = even(&line, height.as_deref());
    Ok(Loop { left, line: soften(&line, 1.0), gap: gap.norm(), height, sectors: marks })
}

/// Average several loops of one edge onto the first.
fn average(ls: &[&Loop]) -> Vec<P> {
    let a = &ls[0].line;
    let mut sum = vec![0.0; a.len()];
    for l in &ls[1..] {
        if let Some(o) = fill(&across(a, &l.line, 12.0).into_iter().map(|x| x.map(|x| x.0)).collect::<Vec<_>>()) {
            for (s, o) in sum.iter_mut().zip(o) {
                *s += o;
            }
        }
    }
    let sum = smooth(&sum, 2.0, true);
    (0..a.len()).map(|i| a[i] + normal(a, i).1 * (sum[i] / ls.len() as f64)).collect()
}

/// `width`: the usual track width in metres if someone measured it with a tape.
pub fn survey(recording: &[u8], name: &str, width: Option<f64>) -> Result<String, String> {
    if width.is_some_and(|w| !(2.0..=40.0).contains(&w)) {
        return Err("The track width must be between 2 and 40 metres.".into());
    }
    let s = Session::parse(recording)?;
    let sol = solver::solve(&s, None)?;
    let mut acc: Vec<f64> = s.gps.iter().map(|g| g.hacc).collect();
    acc.sort_by(f64::total_cmp);
    let hacc = acc[acc.len() / 2];
    let sectors: Vec<f64> = s.marks.iter().filter(|m| m.1 == "sector").map(|m| m.0).collect();
    let (mut open, mut loops, mut bad) = (None, vec![], vec![]);
    for (t, m) in &s.marks {
        match m.as_str() {
            "left" | "right" => open = Some((m == "left", *t)),
            "cancel" => open = None,
            "end" => {
                if let Some((l, a)) = open.take() {
                    match one_loop(&s, &sol, l, a, *t, &sectors, (4.5 * hacc).clamp(10.0, 30.0)) {
                        Ok(x) => loops.push(x),
                        Err(e) => bad.push((l, e)),
                    }
                }
            }
            _ => {}
        }
    }
    let (l, r): (Vec<&Loop>, Vec<&Loop>) = loops.iter().partition(|l| l.left);
    if let Some((_, e)) = bad.into_iter().find(|(side, _)| if *side { l.is_empty() } else { r.is_empty() }) {
        return Err(e);
    }
    if l.is_empty() || r.is_empty() {
        return Err(format!("The {} edge is missing. Go once round each edge.", if l.is_empty() { "left" } else { "right" }));
    }
    let (mut left, mut right) = (average(&l), average(&r));

    // GPS error between the edges: offset = -width + normal · error
    let off = across(&left, &right, 45.0);
    let seen: Vec<(P, f64)> = off.iter().enumerate().filter_map(|(i, o)| o.map(|o| (normal(&left, i).1, o.0))).collect();
    if seen.len() < left.len() * 6 / 10 {
        return Err("The two edges do not match. Go round both edges in the driving direction.".into());
    }
    let mid = median(seen.iter().map(|x| x.1).collect());
    if mid > 0.0 {
        return Err("Left and right are swapped. Go round in the driving direction, with the track on your right for the left edge.".into());
    }
    let mut e = Vector3::new(mid, 0.0, 0.0);
    let mut spread = 0.0;
    for _ in 0..8 {
        let (mut a, mut b) = (Matrix3::from_diagonal(&(Vector3::new(1e-6, 1.0, 1.0) * hacc.max(0.3).powi(-2))), Vector3::zeros());
        let (mut q, mut w0) = (0.0, 0.0);
        for (n, o) in &seen {
            let j = Vector3::new(1.0, n.x, n.y);
            let d = o - j.dot(&e);
            let w = 1.0 / (1.0 + (d / 1.5).powi(2));
            q += w * d * d;
            w0 += w;
            let k = w / 40.0;
            a += j * j.transpose() * k;
            b += j * (o * k);
        }
        spread = (q / w0).sqrt();
        e = a.cholesky().ok_or("The edges could not be matched.")?.solve(&b);
    }
    let shift = P::new(e.y, e.z);
    for p in &mut left {
        *p += shift / 2.0;
    }
    for p in &mut right {
        *p -= shift / 2.0;
    }

    // centre: start on the left edge and move to the middle
    let mut c = left.clone();
    let reach = 1.6 * mid.abs() + 4.0;
    let (mut lo, mut ro) = (vec![], vec![]);
    for k in 0..9 {
        let get = |b: &[P]| {
            fill(&across(&c, b, reach).into_iter().map(|x| x.map(|x| x.0)).collect::<Vec<_>>())
                .ok_or("The two edges do not match. Go round both edges in the driving direction.")
        };
        lo = get(&left)?;
        ro = get(&right)?;
        if k == 8 {
            break;
        }
        let m = smooth(&lo.iter().zip(&ro).map(|(a, b)| (a + b) / 2.0).collect::<Vec<_>>(), 2.0, true);
        let moved: Vec<P> = (0..c.len()).map(|i| c[i] + normal(&c, i).1 * m[i]).collect();
        c = even(&soften(&moved, 1.0), None).0;
    }
    let w = smooth(&lo.iter().zip(&ro).map(|(a, b)| (a - b).max(1.0)).collect::<Vec<_>>(), 5.0 / STEP, true);
    let mean = w.iter().sum::<f64>() / w.len() as f64;
    // believe width changes only as far as they stand out from what GPS error alone would cause
    let seen_var = w.iter().map(|x| (x - mean).powi(2)).sum::<f64>() / w.len() as f64;
    let noise = (0.25 * hacc).powi(2) * (1.0 / l.len() as f64 + 1.0 / r.len() as f64);
    let keep = (1.0 - noise / seen_var.max(1e-9)).clamp(0.0, 1.0);
    let typical = width.unwrap_or(mean);
    let half: Vec<f64> = w.iter().map(|x| ((typical + (x - mean) * keep) / 2.0).clamp(1.0, 25.0)).collect();

    // finish line and sectors
    let n = c.len();
    let fix = |l: &Loop, p: &P| nearest(&c, &(p + if l.left { shift } else { -shift } / 2.0)) as f64;
    let starts: Vec<f64> = loops.iter().map(|l| fix(l, &l.line[0])).collect();
    let zero = round_mean(&starts, n as f64);
    let away = |a: f64, b: f64| {
        let d = (a - b).rem_euclid(n as f64);
        d.min(n as f64 - d)
    };
    let scatter = starts.iter().map(|x| away(*x, zero)).fold(0.0, f64::max) * STEP;
    if scatter > 20.0 {
        return Err("The laps did not start at the same place. Start every lap standing at the finish line.".into());
    }
    let mut marks: Vec<f64> =
        loops.iter().flat_map(|l| l.sectors.iter().map(|p| (fix(l, p) - zero).rem_euclid(n as f64) * STEP).collect::<Vec<_>>()).collect();
    marks.sort_by(f64::total_cmp);
    let mut groups: Vec<Vec<f64>> = vec![];
    for m in marks {
        match groups.last_mut() {
            Some(g) if m - g[g.len() - 1] < 20.0 => g.push(m),
            _ => groups.push(vec![m]),
        }
    }
    let length = (0..n).map(|i| (c[(i + 1) % n] - c[i]).norm()).sum::<f64>();
    let mut lines: Vec<f64> =
        groups.iter().map(|g| g.iter().sum::<f64>() / g.len() as f64).filter(|s| *s > 20.0 && *s < length - 20.0).collect();
    if lines.is_empty() {
        lines = vec![length / 3.0, 2.0 * length / 3.0];
    }
    let z0 = zero.round() as usize % n;
    let turn = |i: usize| (i + z0) % n;

    // height from air pressure, averaged over all loops
    let height = loops.iter().all(|l| l.height.is_some()).then(|| {
        let mut h = vec![0.0; n];
        for l in &loops {
            let z = l.height.as_ref().unwrap();
            let o = fill(&across(&c, &l.line, reach).into_iter().map(|x| x.map(|x| z[x.1])).collect::<Vec<_>>());
            if let Some(o) = o {
                for (a, b) in h.iter_mut().zip(o) {
                    *a += b / loops.len() as f64;
                }
            }
        }
        let h = smooth(&h, 4.0 / STEP, true);
        (0..n).map(|i| ((h[turn(i)] - h[z0]) * 100.0).round() / 100.0).collect::<Vec<_>>()
    });
    let mm = |v: f64| (v * 1000.0).round() / 1000.0;
    let origin = [s.gps[0].lat, s.gps[0].lon];
    debug_assert!(to_local(origin, origin[0], origin[1])[0].abs() < 1e-9);
    let expect = (sol.sigma.iter().sum::<f64>() / sol.sigma.len() as f64) / 2f64.sqrt();
    let out = json!({ "name": name, "origin": origin, "centre": (0..n).map(|i| { let p = c[turn(i)]; [mm(p.x), mm(p.y)] }).collect::<Vec<_>>(), "half_width": (0..n).map(|i| mm(half[turn(i)])).collect::<Vec<_>>(), "height": height, "shift_sd": mm(0.7 * hacc), "edge_sd": mm(0.17 * hacc), "sectors": lines.iter().map(|x| mm(*x)).collect::<Vec<_>>(),
        "survey": { "length_m": mm(length), "width_m": mm(typical), "laps_left": l.len(), "laps_right": r.len(), "closing_gaps_m": loops.iter().map(|l| mm(l.gap)).collect::<Vec<_>>(), "width_scatter_m": mm(spread), "finish_scatter_m": mm(scatter), "edge_shift_m": mm(shift.norm()), "expected_position_error_m": mm(expect), "gps_accuracy_m": mm(hacc) } }).to_string();
    Track::from_json(out.as_bytes())?;
    Ok(out)
}
