//! Whole-session solver. Ten times a second it estimates position, speed, the phone's 3D rotation, sensor bias,
//! GPS shift and barometer offset; plus one GPS delay for the session. The phone may sit any way up and may move.
//!
//! Each unknown only touches its neighbour in time, so the equations form a chain. Time and memory therefore grow
//! in step with session length, and the exact expected error of every position comes out of the same calculation.
use crate::{
    format::Session,
    track::{to_local, Track},
};
use nalgebra::{Matrix3, Rotation3, SMatrix, SVector, Vector2, Vector3};

pub const N: usize = 18;
const P: usize = 0;
const V: usize = 3;
const TH: usize = 6;
const BA: usize = 9;
const BG: usize = 12;
const SH: usize = 15;
const BO: usize = 17;
type Mat = SMatrix<f64, N, N>;
type Vect = SVector<f64, N>;
type V3 = Vector3<f64>;
const G: f64 = 9.81;
const M: usize = 20;
const DT: f64 = 0.005;
pub const T: f64 = M as f64 * DT;

#[derive(Clone)]
struct Node {
    p: V3,
    v: V3,
    r: Rotation3<f64>,
    ba: V3,
    bg: V3,
    shift: Vector2<f64>,
    baro: f64,
}

pub struct Solution {
    pub t: Vec<f64>,
    pub p: Vec<V3>,
    pub v: Vec<V3>,
    pub yaw_rate: Vec<f64>,
    pub sigma: Vec<f64>,
    pub delay: f64,
    pub iterations: usize,
    pub converged: bool,
    pub gps_used: usize,
    pub origin: [f64; 2],
}

struct Fix {
    t: f64,
    x: Vector2<f64>,
    v: Vector2<f64>,
    jitter: f64,
    speed_sd: f64,
}

struct System {
    d: Vec<Mat>,
    e: Vec<Mat>,
    g: Vec<Vect>,
    c: Vec<Vect>,
    dd: f64,
    dg: f64,
}
impl System {
    fn new(n: usize) -> Self {
        System {
            d: vec![Mat::identity() * 1e-9; n],
            e: vec![Mat::zeros(); n],
            g: vec![Vect::zeros(); n],
            c: vec![Vect::zeros(); n],
            dd: 1e-9,
            dg: 0.0,
        }
    }
    fn one<const D: usize>(&mut self, i: usize, j: SMatrix<f64, D, N>, r: SVector<f64, D>, sd: SVector<f64, D>) {
        let w = sd.map(|s| 1.0 / (s * s));
        let jw = SMatrix::<f64, D, N>::from_fn(|a, b| j[(a, b)] * w[a]);
        self.d[i] += j.tr_mul(&jw);
        self.g[i] += jw.tr_mul(&r);
    }
    /// A measurement linking node i, node i+1 and (through `q`) the GPS delay.
    fn two<const D: usize>(
        &mut self,
        i: usize,
        a: SMatrix<f64, D, N>,
        b: SMatrix<f64, D, N>,
        r: SVector<f64, D>,
        sd: SVector<f64, D>,
        q: Option<SVector<f64, D>>,
    ) {
        let w = sd.map(|s| 1.0 / (s * s));
        let sc = |m: &SMatrix<f64, D, N>| SMatrix::<f64, D, N>::from_fn(|x, y| m[(x, y)] * w[x]);
        let (aw, bw) = (sc(&a), sc(&b));
        self.d[i] += a.tr_mul(&aw);
        self.d[i + 1] += b.tr_mul(&bw);
        self.e[i] += a.tr_mul(&bw);
        self.g[i] += aw.tr_mul(&r);
        self.g[i + 1] += bw.tr_mul(&r);
        if let Some(q) = q {
            self.c[i] += aw.tr_mul(&q);
            self.c[i + 1] += bw.tr_mul(&q);
            let qw = q.component_mul(&w);
            self.dd += qw.dot(&q);
            self.dg += qw.dot(&r);
        }
    }
    /// Solve for the step; also returns each node's position variance.
    fn solve(mut self, cov: bool) -> Option<(Vec<Vect>, f64, Vec<f64>)> {
        // Worked out in place (d becomes the inverses, e the gains), so a long session needs no second copy.
        let n = self.d.len();
        for i in 0..n {
            let s = self.d[i].cholesky()?.inverse();
            let e = self.e[i];
            let ki = s * e;
            if i + 1 < n {
                self.d[i + 1] -= e.tr_mul(&ki);
                let sym = (self.d[i + 1] + self.d[i + 1].transpose()) * 0.5;
                self.d[i + 1] = sym;
                let (gi, ci) = (self.g[i], self.c[i]);
                self.g[i + 1] -= ki.tr_mul(&gi);
                self.c[i + 1] -= ki.tr_mul(&ci);
            }
            self.d[i] = s;
            self.e[i] = ki;
        }
        let (inv, k) = (&self.d, &self.e);
        let back = |b: &[Vect]| {
            let mut x = vec![Vect::zeros(); n];
            for i in (0..n).rev() {
                x[i] = inv[i] * b[i];
                if i + 1 < n {
                    let nx = x[i + 1];
                    x[i] -= k[i] * nx;
                }
            }
            x
        };
        // forward-reduced right-hand sides, so back-substitution gives H⁻¹g and H⁻¹c
        let (hg, hc) = (back(&self.g), back(&self.c));
        // c·H⁻¹·g from reduced vectors: sum over inv-weighted products
        let red = |a: &[Vect], b: &[Vect]| (0..n).map(|i| a[i].dot(&(inv[i] * b[i]))).sum::<f64>();
        let schur = self.dd - red(&self.c, &self.c);
        let dl = -(self.dg - red(&self.c, &self.g)) / schur;
        let x: Vec<Vect> = (0..n).map(|i| -hg[i] - hc[i] * dl).collect();
        let mut var = vec![];
        if cov {
            var = vec![0.0; n];
            let mut s = inv[n - 1];
            for i in (0..n).rev() {
                if i + 1 < n {
                    s = inv[i] + k[i] * s * k[i].transpose();
                }
                var[i] = 0.5 * (s[(0, 0)] + s[(1, 1)] + (hc[i][0].powi(2) + hc[i][1].powi(2)) / schur);
            }
        }
        Some((x, dl, var))
    }
}

/// Remove rounding error from a rotation in a fixed number of steps (the library's own version can loop forever).
fn tidy(r: &mut Rotation3<f64>) {
    let m = r.matrix();
    let a = m.column(0).normalize();
    let b = m.column(1).into_owned();
    let b = (b - a * a.dot(&b)).normalize();
    *r = Rotation3::from_matrix_unchecked(Matrix3::from_columns(&[a, b, a.cross(&b)]));
}

/// Rotation vector of a small rotation; exact at zero, where the library's version returns NaN.
fn turn(r: &Rotation3<f64>) -> V3 {
    let m = r.matrix();
    let v = V3::new(m[(2, 1)] - m[(1, 2)], m[(0, 2)] - m[(2, 0)], m[(1, 0)] - m[(0, 1)]) * 0.5;
    let s = v.norm();
    if s < 1e-9 {
        v
    } else {
        v * (s.atan2(0.5 * (m.trace() - 1.0)) / s)
    }
}

fn skew(v: &V3) -> Matrix3<f64> {
    v.cross_matrix()
}

/// Average sensor value in each 5 ms cell, from readings at any rate. Also reports the largest hole per 0.1 s.
fn resample(d: &[(f64, V3)], t0: f64, cells: usize) -> (Vec<V3>, Vec<f64>) {
    let mut cum = Vec::with_capacity(d.len());
    let mut acc = V3::zeros();
    cum.push(acc);
    for w in d.windows(2) {
        acc += (w[0].1 + w[1].1) * 0.5 * (w[1].0 - w[0].0);
        cum.push(acc);
    }
    let mut k = 0;
    let mut hole = vec![0.0f64; cells / M + 1];
    let mut at = |t: f64| -> V3 {
        if t <= d[0].0 {
            return d[0].1 * (t - d[0].0);
        }
        let l = d.len() - 1;
        if t >= d[l].0 {
            return cum[l] + d[l].1 * (t - d[l].0);
        }
        while d[k + 1].0 < t {
            k += 1;
        }
        let h = t - d[k].0;
        let w = d[k + 1].0 - d[k].0;
        cum[k] + d[k].1 * h + (d[k + 1].1 - d[k].1) * (0.5 * h * h / w)
    };
    let mut prev = at(t0);
    let mut out = Vec::with_capacity(cells);
    for i in 0..cells {
        let next = at(t0 + (i + 1) as f64 * DT);
        out.push((next - prev) / DT);
        prev = next;
    }
    for w in d.windows(2) {
        let g = w[1].0 - w[0].0;
        if g > 0.03 {
            let (a, b) = (((w[0].0 - t0) / T).max(0.0) as usize, ((w[1].0 - t0) / T).max(0.0) as usize);
            let end = b.min(hole.len() - 1);
            if a <= end {
                for h in &mut hole[a..=end] {
                    *h = h.max(g);
                }
            }
        }
    }
    (out, hole)
}

struct Pre {
    dr: Rotation3<f64>,
    dv: V3,
    dp: V3,
    jv: Matrix3<f64>,
    jp: Matrix3<f64>,
}
fn preintegrate(a: &[V3], w: &[V3], ba: &V3, bg: &V3) -> Pre {
    let mut o = Pre { dr: Rotation3::identity(), dv: V3::zeros(), dp: V3::zeros(), jv: Matrix3::zeros(), jp: Matrix3::zeros() };
    for (f, g) in a.iter().zip(w) {
        let h = Rotation3::new((g - bg) * (DT / 2.0));
        let mid = o.dr * h;
        let ac = mid * (f - ba);
        let m = mid.matrix();
        o.dp += o.dv * DT + ac * (0.5 * DT * DT);
        o.dv += ac * DT;
        o.jp += o.jv * DT + m * (0.5 * DT * DT);
        o.jv += m * DT;
        o.dr = mid * h;
    }
    tidy(&mut o.dr);
    o
}

fn interp(x: f64, t: &[f64], v: &[f64]) -> f64 {
    let i = t.partition_point(|a| *a <= x);
    if i == 0 {
        v[0]
    } else if i == t.len() {
        v[i - 1]
    } else {
        v[i - 1] + (v[i] - v[i - 1]) * (x - t[i - 1]) / (t[i] - t[i - 1])
    }
}

/// Gravity gives tilt, GPS speed changes give direction, then a slow correction limits gyro drift.
fn first_rotation(acc: &[V3], gyr: &[V3], bg: &V3, gv: &[Vector2<f64>], still: bool) -> Vec<Rotation3<f64>> {
    let n = gv.len();
    let k = if still { 200 } else { 2000 }.min(acc.len());
    let f0: V3 = acc[..k].iter().sum::<V3>();
    let r0 = Rotation3::rotation_between(&f0, &V3::z()).unwrap_or_else(|| Rotation3::from_axis_angle(&V3::x_axis(), std::f64::consts::PI));
    let pre: Vec<Pre> = (0..n - 1).map(|i| preintegrate(&acc[i * M..(i + 1) * M], &gyr[i * M..(i + 1) * M], &V3::zeros(), bg)).collect();
    let ga = |i: usize| {
        let (a, b) = (i.saturating_sub(1), (i + 1).min(n - 1));
        (gv[b] - gv[a]) / ((b - a) as f64 * T)
    };
    let run = |mut r: Rotation3<f64>, gain: f64| {
        let mut out = vec![r];
        let mut e = V3::zeros();
        for (i, p) in pre.iter().enumerate() {
            let f = r * p.dv / T;
            let a = ga(i);
            e = e * 0.9 + f.cross(&V3::new(a.x, a.y, G)) * (0.1 / (G * G));
            r = Rotation3::new(e * gain) * r * p.dr;
            tidy(&mut r);
            out.push(r);
        }
        out
    };
    let rs = run(r0, 0.0);
    let b = (1.0 / T).round() as usize;
    let (mut re, mut im) = (0.0, 0.0);
    let last = (n - 1).min((60.0 / T) as usize);
    let fw: Vec<Vector2<f64>> = (0..last).map(|i| (rs[i] * pre[i].dv).xy()).collect();
    for i in 0..last.saturating_sub(b) {
        let z: Vector2<f64> = fw[i..i + b].iter().sum();
        let q = gv[i + b] - gv[i];
        re += q.dot(&z);
        im += z.x * q.y - z.y * q.x;
    }
    run(Rotation3::from_axis_angle(&V3::z_axis(), im.atan2(re)) * r0, 0.04)
}

pub fn solve(s: &Session, track: Option<&Track>) -> Result<Solution, String> {
    if s.accel.len() < 400 || s.gyro.len() < 400 {
        return Err("recording has too little motion data (accelerometer and gyroscope are both needed)".into());
    }
    if s.gps.len() < 10 {
        return Err("recording has too few GPS points".into());
    }
    let origin = track.map_or([s.gps[0].lat, s.gps[0].lon], |t| t.origin);
    let t0 = s.accel[0].0.max(s.gyro[0].0);
    let end = s.accel.last().unwrap().0.min(s.gyro.last().unwrap().0);
    if end - t0 < 20.0 {
        return Err("recording is shorter than 20 seconds".into());
    }
    if end - t0 > 6.0 * 3600.0 {
        return Err("recording is longer than 6 hours; split it first".into());
    }
    let n = ((end - t0) / T) as usize + 1;
    let nt = |i: usize| t0 + i as f64 * T;
    let (acc, h1) = resample(&s.accel, t0, (n - 1) * M);
    let (gyr, h2) = resample(&s.gyro, t0, (n - 1) * M);
    let gt: Vec<f64> = s.gps.iter().map(|g| g.t).collect();
    let mut gaps: Vec<f64> = gt.windows(2).map(|w| w[1] - w[0]).collect();
    gaps.sort_by(f64::total_cmp);
    let close = if gaps[gaps.len() / 2] < 0.5 { 1.5 } else { 1.0 }; // neighbouring fast fixes share their errors
    let mut ha: Vec<f64> = s.gps.iter().map(|g| g.hacc).collect();
    ha.sort_by(f64::total_cmp);
    let hacc = ha[ha.len() / 2].max(0.05);
    let (shift_sd, drift_sd) = ((0.7 * hacc).hypot(track.map_or(0.0, |t| t.shift_sd)), 0.07 * hacc);
    let mut all: Vec<Fix> = s
        .gps
        .iter()
        .map(|g| {
            let x = to_local(origin, g.lat, g.lon);
            let b = g.bearing.to_radians();
            Fix {
                t: g.t,
                x: x.into(),
                v: Vector2::new(b.sin(), b.cos()) * g.speed,
                jitter: 0.28 * g.hacc.max(0.05) * close,
                speed_sd: (if g.sacc > 0.0 { g.sacc } else { 0.5 }).max(0.03) * close,
            }
        })
        .collect();
    // Some receivers report a stuck or wrong direction. If GPS speeds do not add up to the distance between GPS positions, ignore them.
    {
        let (mut wrong, mut moved) = (0, 0);
        let mut j = 0;
        for i in 0..all.len() {
            while j + 1 < all.len() && all[j].t - all[i].t < 4.0 {
                j += 1;
            }
            if all[j].t - all[i].t > 8.0 || all[i..=j].iter().any(|f| f.speed_sd > 100.0) {
                continue;
            }
            let (mut sum, mut far) = (Vector2::zeros(), 0.0);
            for w in all[i..=j].windows(2) {
                let m = (w[0].v + w[1].v) * (0.5 * (w[1].t - w[0].t));
                sum += m;
                far += m.norm();
            }
            if far > 4.0 {
                moved += 1;
                if (all[j].x - all[i].x - sum).norm() > 0.5 * far + 0.8 * hacc.min(5.0) {
                    wrong += 1;
                }
            }
        }
        if moved > 10 && wrong * 2 > moved {
            for f in &mut all {
                f.speed_sd = 1000.0;
            }
        }
    }
    // no usable speed or direction from GPS: take it from positions about 1.5 s either side (neighbours can be repeats of one fix)
    for i in 0..all.len() {
        if all[i].speed_sd > 100.0 {
            let t = all[i].t;
            let (mut a, mut b) = (i, i);
            while a > 0 && t - all[a].t < 1.5 {
                a -= 1;
            }
            while b + 1 < all.len() && all[b].t - t < 1.5 {
                b += 1;
            }
            all[i].v = (all[b].x - all[a].x) / (all[b].t - all[a].t).max(0.05);
        }
    }
    let col = |f: &dyn Fn(&Fix) -> f64| all.iter().map(f).collect::<Vec<f64>>();
    let (gx, gy, gvx, gvy) = (col(&|f| f.x.x), col(&|f| f.x.y), col(&|f| f.v.x), col(&|f| f.v.y));
    let gv: Vec<Vector2<f64>> = (0..n).map(|i| Vector2::new(interp(nt(i), &gt, &gvx), interp(nt(i), &gt, &gvy))).collect();
    let fixes: Vec<&Fix> = all.iter().filter(|f| f.t > nt(1) + 0.2 && f.t < nt(n - 2) - 0.2).collect();

    // standing still: slow GPS speed for a second either side and almost no rotation
    let spd: Vec<f64> = gv.iter().map(|v| v.norm()).collect();
    let w = (1.5 / T) as usize;
    let still: Vec<bool> = (0..n)
        .map(|i| {
            let (a, b) = (i.saturating_sub(w), (i + w).min(n - 1));
            nt(i) > gt[0] - 5.0 && spd[a..=b].iter().all(|v| *v < 0.7) && {
                let c = &gyr[a * M..b * M];
                let m = c.iter().sum::<V3>() / c.len() as f64;
                c.iter().map(|x| (x - m).norm_squared()).sum::<f64>() / (c.len() as f64) < 0.05f64.powi(2)
            }
        })
        .collect();
    let lead = still.iter().take_while(|x| **x).count();
    let (bg0, bg_sd) = if lead > 20 { (gyr[..lead * M].iter().sum::<V3>() / (lead * M) as f64, 0.004) } else { (V3::zeros(), 0.02) };
    let rs = first_rotation(&acc, &gyr, &bg0, &gv, lead > 20);
    let baro: Vec<Option<f64>> = {
        let mut a = vec![(0.0, 0usize); n];
        for (t, p) in &s.baro {
            let i = ((t - t0) / T).round();
            if i >= 0.0 && (i as usize) < n {
                a[i as usize].0 += 44330.0 * (1.0 - (p / 1013.25).powf(0.1903));
                a[i as usize].1 += 1;
            }
        }
        a.into_iter().map(|(v, c)| if c > 0 { Some(v / c as f64) } else { None }).collect()
    };
    let b0 = baro.iter().flatten().next().copied().unwrap_or(0.0);
    let mut x: Vec<Node> = (0..n)
        .map(|i| Node {
            p: V3::new(interp(nt(i), &gt, &gx), interp(nt(i), &gt, &gy), 0.0),
            v: V3::new(gv[i].x, gv[i].y, 0.0),
            r: rs[i],
            ba: V3::zeros(),
            bg: bg0,
            shift: Vector2::zeros(),
            baro: b0,
        })
        .collect();
    let (mut delay, mut its, mut converged, mut var) = (0.0, 0, false, vec![]);
    let gvec = V3::new(0.0, 0.0, -G);
    let eye = Matrix3::identity();
    const MAX: usize = 25;
    for it in 0..MAX {
        let mut y = System::new(n);
        for i in 0..n - 1 {
            let (a, b) = (&x[i], &x[i + 1]);
            let q = preintegrate(&acc[i * M..(i + 1) * M], &gyr[i * M..(i + 1) * M], &a.ba, &a.bg);
            let hole = h1[i].max(h2[i]);
            let loose = if hole > 0.0 { 1.0 + (hole / 0.02).powi(2) } else { 1.0 };
            let rt = a.r.inverse();
            let rm = *rt.matrix();
            let rel = rt * b.r;
            let z = SMatrix::<f64, 3, N>::zeros;
            let (mut ja, mut jb) = (z(), z());
            ja.fixed_view_mut::<3, 3>(0, TH).copy_from(&(-rel.matrix().transpose()));
            ja.fixed_view_mut::<3, 3>(0, BG).copy_from(&(eye * T));
            jb.fixed_view_mut::<3, 3>(0, TH).copy_from(&eye);
            y.two(i, ja, jb, turn(&(q.dr.inverse() * rel)), V3::repeat(0.0025 * loose), None);
            let u = rt * (b.v - a.v - gvec * T);
            let (mut ja, mut jb) = (z(), z());
            ja.fixed_view_mut::<3, 3>(0, TH).copy_from(&skew(&u));
            ja.fixed_view_mut::<3, 3>(0, V).copy_from(&(-rm));
            ja.fixed_view_mut::<3, 3>(0, BA).copy_from(&q.jv);
            jb.fixed_view_mut::<3, 3>(0, V).copy_from(&rm);
            y.two(i, ja, jb, u - q.dv, V3::repeat(0.025 * loose), None);
            let u = rt * (b.p - a.p - a.v * T - gvec * (0.5 * T * T));
            let (mut ja, mut jb) = (z(), z());
            ja.fixed_view_mut::<3, 3>(0, TH).copy_from(&skew(&u));
            ja.fixed_view_mut::<3, 3>(0, P).copy_from(&(-rm));
            ja.fixed_view_mut::<3, 3>(0, V).copy_from(&(-rm * T));
            ja.fixed_view_mut::<3, 3>(0, BA).copy_from(&q.jp);
            jb.fixed_view_mut::<3, 3>(0, P).copy_from(&rm);
            y.two(i, ja, jb, u - q.dp, V3::repeat(0.003 * loose), None);
            // slow changes: accelerometer bias, gyro bias, GPS shift, barometer offset
            let rt_t = T.sqrt();
            let sd = SVector::<f64, 9>::from_fn(|k, _| {
                rt_t * match k {
                    0..=2 => 0.0055,
                    3..=5 => 0.00027,
                    6..=7 => drift_sd,
                    _ => 0.3,
                }
            });
            let jb = SMatrix::<f64, 9, N>::from_fn(|r, c| if c == BA + r { 1.0 } else { 0.0 });
            let mut d = SVector::<f64, 9>::zeros();
            d.fixed_rows_mut::<3>(0).copy_from(&(b.ba - a.ba));
            d.fixed_rows_mut::<3>(3).copy_from(&(b.bg - a.bg));
            d.fixed_rows_mut::<2>(6).copy_from(&(b.shift - a.shift));
            d[8] = b.baro - a.baro;
            y.two(i, -jb, jb, d, sd, None);
        }
        {
            // starting expectations
            let a = &x[0];
            let sd = SVector::<f64, 9>::from_fn(|k, _| match k {
                0..=2 => 0.15,
                3..=5 => bg_sd,
                6..=7 => shift_sd,
                _ => 20.0,
            });
            let j = SMatrix::<f64, 9, N>::from_fn(|r, c| if c == BA + r { 1.0 } else { 0.0 });
            let mut d = SVector::<f64, 9>::zeros();
            d.fixed_rows_mut::<3>(0).copy_from(&a.ba);
            d.fixed_rows_mut::<3>(3).copy_from(&(a.bg - bg0));
            d.fixed_rows_mut::<2>(6).copy_from(&a.shift);
            d[8] = a.baro - b0;
            y.one(0, j, d, sd);
            y.dd += 400.0;
            y.dg += (delay - 0.05) * 400.0;
        }
        let huber = |e: f64, k: f64| if it > 2 && e > k { (e / k).sqrt() } else { 1.0 };
        for f in &fixes {
            let tq = f.t - delay;
            let j = (((tq - t0) / T).max(0.0) as usize).min(n - 2);
            let h = (tq - nt(j)) / T;
            let (a, b) = (&x[j], &x[j + 1]);
            let cv = 0.5 * T * h * (1.0 - h);
            let vel = a.v.xy() * (1.0 - h) + b.v.xy() * h;
            let ac = (b.v.xy() - a.v.xy()) / T;
            let pos = a.p.xy() * (1.0 - h) + b.p.xy() * h - (b.v.xy() - a.v.xy()) * cv;
            let r = pos + a.shift - f.x;
            let sd = f.jitter * huber(r.norm() / f.jitter, 4.0);
            let (mut ja, mut jb) = (SMatrix::<f64, 2, N>::zeros(), SMatrix::<f64, 2, N>::zeros());
            for k in 0..2 {
                ja[(k, P + k)] = 1.0 - h;
                ja[(k, V + k)] = cv;
                ja[(k, SH + k)] = 1.0;
                jb[(k, P + k)] = h;
                jb[(k, V + k)] = -cv;
            }
            y.two(j, ja, jb, r, Vector2::repeat(sd), Some(-vel));
            let r = vel - f.v;
            let sd = f.speed_sd * huber(r.norm() / f.speed_sd, 4.0);
            let (mut ja, mut jb) = (SMatrix::<f64, 2, N>::zeros(), SMatrix::<f64, 2, N>::zeros());
            for k in 0..2 {
                ja[(k, V + k)] = 1.0 - h;
                jb[(k, V + k)] = h;
            }
            y.two(j, ja, jb, r, Vector2::repeat(sd), Some(-ac));
        }
        // where each moment is on the track, followed round the lap (so a close, parallel part of the track never pulls the path to it)
        let spots: Option<Vec<_>> = track.map(|t| t.follow(x.iter().enumerate().map(|(i, a)| (nt(i), a.p.x, a.p.y))));
        for i in 0..n {
            let a = &x[i];
            if still[i] {
                let mut j = SMatrix::<f64, 3, N>::zeros();
                j.fixed_view_mut::<3, 3>(0, V).copy_from(&eye);
                y.one(i, j, a.v, V3::repeat(0.03));
            }
            let mut jz = SMatrix::<f64, 1, N>::zeros();
            jz[P + 2] = 1.0;
            let spot = spots.as_ref().map(|s| s[i]);
            match (track.is_some_and(|t| t.height.is_some()), spot) {
                (true, Some(q)) => y.one(i, jz, SVector::<f64, 1>::new(a.p.z - q.height), SVector::<f64, 1>::new(0.3)),
                _ => y.one(i, jz, SVector::<f64, 1>::new(a.p.z), SVector::<f64, 1>::new(3.0)),
            }
            if let Some(h) = baro[i] {
                let mut j = jz;
                j[BO] = 1.0;
                y.one(i, j, SVector::<f64, 1>::new(a.p.z + a.baro - h), SVector::<f64, 1>::new(1.0));
            }
            if let (Some(q), true) = (spot, it > 2) {
                // the edge pulls gently and lets go when the evidence says "off track"
                let over = q.n.abs() - (q.half_width - 0.6);
                if over > 0.0 {
                    // a kart is on the track: far over the edge for long means the GPS has shifted, so keep pulling (gently, the GPS
                    // shift takes it up); slow in the pits, let it be
                    let sd = if a.v.xy().norm() < 3.0 { 1e3 } else if it > 5 { 2.0 * (1.0 + over / 3.0) } else { 2.0 * (over / 1.2).max(1.0).sqrt() };
                    let mut j = SMatrix::<f64, 1, N>::zeros();
                    j[P] = -q.heading.sin() * q.n.signum();
                    j[P + 1] = q.heading.cos() * q.n.signum();
                    y.one(i, j, SVector::<f64, 1>::new(over), SVector::<f64, 1>::new(sd));
                }
            }
        }
        let last = it + 1 == MAX || converged;
        let (step, dl, v) = y.solve(last).ok_or("the recording is inconsistent and could not be solved")?;
        let mut big = 0.0f64;
        for (a, d) in x.iter_mut().zip(&step) {
            let g = |k: usize| V3::new(d[k], d[k + 1], d[k + 2]);
            a.p += g(P);
            a.v += g(V);
            a.r *= Rotation3::new(g(TH));
            tidy(&mut a.r);
            a.ba += g(BA);
            a.bg += g(BG);
            a.shift += Vector2::new(d[SH], d[SH + 1]);
            a.baro += d[BO];
            big = big.max(d[0].abs().max(d[1].abs()));
        }
        delay = (delay + dl).clamp(-0.18, 0.18);
        its = it + 1;
        if !big.is_finite() {
            return Err("the recording is inconsistent and could not be solved".into());
        }
        if last {
            var = v;
            break;
        }
        converged = it > 5 && big < 0.005;
    }
    let yaw_rate = (0..n)
        .map(|i| {
            let k = i.min(n - 2);
            let w = gyr[k * M..(k + 1) * M].iter().sum::<V3>() / M as f64;
            (x[k].r * (w - x[k].bg)).z
        })
        .collect();
    Ok(Solution {
        t: (0..n).map(nt).collect(),
        p: x.iter().map(|a| a.p).collect(),
        v: x.iter().map(|a| a.v).collect(),
        yaw_rate,
        sigma: var.iter().map(|v| v.max(0.0).sqrt()).collect(),
        delay,
        iterations: its,
        converged,
        gps_used: fixes.len(),
        origin,
    })
}

impl Solution {
    /// Smooth position and speed at any time.
    pub fn at(&self, t: f64) -> (Vector2<f64>, Vector2<f64>) {
        let u = ((t - self.t[0]) / T).clamp(0.0, (self.t.len() - 1) as f64 - 1e-9);
        let i = u as usize;
        let h = u - i as f64;
        let (h2, h3) = (h * h, h * h * h);
        let (p0, p1, v0, v1) = (self.p[i].xy(), self.p[i + 1].xy(), self.v[i].xy() * T, self.v[i + 1].xy() * T);
        (
            p0 * (2.0 * h3 - 3.0 * h2 + 1.0) + v0 * (h3 - 2.0 * h2 + h) + p1 * (3.0 * h2 - 2.0 * h3) + v1 * (h3 - h2),
            (p0 * (6.0 * h2 - 6.0 * h) + v0 * (3.0 * h2 - 4.0 * h + 1.0) + p1 * (6.0 * h - 6.0 * h2) + v1 * (3.0 * h2 - 2.0 * h)) / T,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rotation_helpers_are_stable() {
        for k in 0..20_000 {
            let v = V3::new((k as f64).sin(), (k as f64 * 1.7).cos(), (k as f64 * 0.3).sin()) * 10f64.powi(-(k % 18));
            let mut r = Rotation3::new(v);
            tidy(&mut r);
            assert!((turn(&r) - v).norm() < 1e-9, "{v:?}");
        }
        assert_eq!(turn(&Rotation3::identity()), V3::zeros());
    }
}
