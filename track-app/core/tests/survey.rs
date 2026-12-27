//! Map making, tested on a made-up bean-shaped track with known edges. The phone is held level and never turns.
use track_core::survey::survey;
const KX: f64 = 108_500.0;
const KY: f64 = 110_660.0;
const TURN: f64 = std::f64::consts::TAU;

/// Edge position at angle u, `side` metres left of the centre line (driving anticlockwise).
fn at(u: f64, side: f64) -> [f64; 2] {
    let r = |u: f64| 40.0 + 10.0 * (2.0 * u).cos();
    let p = |u: f64| [r(u) * u.cos(), r(u) * u.sin()];
    let (a, b, c) = (p(u - 1e-4), p(u), p(u + 1e-4));
    let (dx, dy) = (c[0] - a[0], c[1] - a[1]);
    let l = dx.hypot(dy);
    [b[0] - dy / l * side, b[1] + dx / l * side]
}

struct Walk {
    rec: Vec<u8>,
    pos: Vec<[f64; 2]>,
    marks: Vec<(f64, &'static str)>,
    shift: Vec<[f64; 2]>,
    no_direction: bool,
    stuck_north: bool,
    repeats: bool,
}
impl Walk {
    fn new() -> Self {
        Walk { rec: vec![], pos: vec![], marks: vec![], shift: vec![], no_direction: false, stuck_north: false, repeats: false }
    }
    fn t(&self) -> f64 {
        self.pos.len() as f64 * 0.005
    }
    fn stand(&mut self, p: [f64; 2], s: f64, gps: [f64; 2]) {
        for _ in 0..(s / 0.005) as usize {
            self.pos.push(p);
            self.shift.push(gps);
        }
    }
    fn go(&mut self, sec: f64, gps: [f64; 2], f: impl Fn(f64) -> [f64; 2]) {
        let n = (sec / 0.005) as usize;
        for i in 0..n {
            let q = i as f64 / n as f64;
            let ease = q - (TURN * q).sin() / TURN * 0.5;
            self.pos.push(f(ease));
            self.shift.push(gps);
        }
    }
    /// One loop of an edge; `part` below 1 stops early; `dir` -1 walks backwards.
    fn edge(&mut self, name: &'static str, side: f64, part: f64, dir: f64, gps: [f64; 2]) {
        let s = at(0.0, side);
        if let Some(&p) = self.pos.last() {
            self.go(12.0, gps, |q| [p[0] + (s[0] - p[0]) * q, p[1] + (s[1] - p[1]) * q]);
        }
        self.stand(s, 10.0, gps);
        self.marks.push((self.t() - 2.0, name));
        let t = self.t();
        self.go(170.0 * part, gps, |q| at(TURN * q * part * dir, side));
        self.marks.push((t + 85.0, "sector"));
        let e = *self.pos.last().unwrap();
        self.stand(e, 5.0, gps);
        self.marks.push((self.t() - 2.0, "end"));
    }
    fn bytes(mut self) -> Vec<u8> {
        let ns = |t: f64| (1e12 + t * 1e9) as i64;
        let n = self.pos.len();
        let mut b = vec![];
        for i in 0..n {
            let (a, p, c) = (self.pos[i.saturating_sub(4)], self.pos[i], self.pos[(i + 4).min(n - 1)]);
            let t = i as f64 * 0.005;
            let acc = |k: usize| (a[k] - 2.0 * p[k] + c[k]) / 0.0004;
            for (kind, v) in [(1u8, [acc(0) as f32, acc(1) as f32, 9.81]), (2, [0.0, 0.0, 0.0f32])] {
                b.push(kind);
                b.extend(ns(t).to_le_bytes());
                for x in v {
                    b.extend(x.to_le_bytes());
                }
            }
            if i % 200 == 100 || (self.repeats && i % 200 < 100 && i % 50 == 10 && i > 200) {
                let i = if self.repeats { i - i % 200 } else { i };
                let (a, p, c) = (self.pos[i.saturating_sub(4)], self.pos[i], self.pos[(i + 4).min(n - 1)]);
                let v = [(c[0] - a[0]) / 0.04, (c[1] - a[1]) / 0.04];
                let s = self.shift[i];
                b.push(5);
                b.extend(ns(t).to_le_bytes());
                for x in [
                    10.0 + (p[1] + s[1]) / KY,
                    77.0 + (p[0] + s[0]) / KX * (12.9716f64.to_radians().cos() / 10f64.to_radians().cos()),
                    0.0f64,
                ] {
                    b.extend(x.to_le_bytes());
                }
                let brg = if self.no_direction || self.stuck_north { 0.0 } else { v[0].atan2(v[1]).to_degrees().rem_euclid(360.0) as f32 };
                for x in [v[0].hypot(v[1]) as f32, brg, 3.0, if self.no_direction { 1000.0 } else { 0.2 }] {
                    b.extend(x.to_le_bytes());
                }
            }
        }
        for (t, m) in &self.marks {
            b.push(9);
            b.extend(ns(*t).to_le_bytes());
            b.extend((m.len() as u16).to_le_bytes());
            b.extend(m.as_bytes());
        }
        for c in [b] {
            self.rec.extend(b"TKC1");
            self.rec.extend((c.len() as u32).to_le_bytes());
            self.rec.extend(crc32fast::hash(&c).to_le_bytes());
            self.rec.extend(c);
        }
        self.rec
    }
}
fn make(w: Walk, width: Option<f64>) -> Result<serde_json::Value, String> {
    survey(&w.bytes(), "Bean", width).map(|j| serde_json::from_str(&j).unwrap())
}
fn mean(v: &serde_json::Value) -> f64 {
    let a = v.as_array().unwrap();
    a.iter().map(|x| x.as_f64().unwrap()).sum::<f64>() / a.len() as f64
}

#[test]
fn finds_width_finish_and_removes_gps_error_between_edges() {
    let mut w = Walk::new();
    w.edge("left", 3.5, 1.0, 1.0, [1.0, 1.0]);
    w.edge("right", -3.5, 1.0, 1.0, [-1.0, 0.0]);
    let j = make(w, None).unwrap();
    assert!((mean(&j["half_width"]) - 3.5).abs() < 0.2, "{}", mean(&j["half_width"]));
    let shift = j["survey"]["edge_shift_m"].as_f64().unwrap();
    assert!((shift - 5f64.sqrt()).abs() < 1.0, "{shift}");
    let half: Vec<f64> = j["half_width"].as_array().unwrap().iter().map(|x| x.as_f64().unwrap()).collect();
    assert!(half.iter().all(|h| (h - 3.5).abs() < 0.8));
    // the shape: every centre point sits on the true centre line, after removing the shift of the whole map
    let c: Vec<[f64; 2]> = serde_json::from_value(j["centre"].clone()).unwrap();
    let truth: Vec<[f64; 2]> = (0..4000).map(|i| at(TURN * i as f64 / 4000.0, 0.0)).collect();
    let (mut m, mut worst) = ([c[0][0] - truth[0][0], c[0][1] - truth[0][1]], 0.0f64);
    for _ in 0..30 {
        let mut s = [0.0, 0.0];
        worst = 0.0;
        for p in &c {
            let q = [p[0] - m[0], p[1] - m[1]];
            let b = truth.iter().min_by(|a, b| (a[0] - q[0]).hypot(a[1] - q[1]).total_cmp(&(b[0] - q[0]).hypot(b[1] - q[1]))).unwrap();
            let e = [q[0] - b[0], q[1] - b[1]];
            worst = worst.max(e[0].hypot(e[1]));
            s[0] += e[0];
            s[1] += e[1];
        }
        m[0] += 2.0 * s[0] / c.len() as f64;
        m[1] += 2.0 * s[1] / c.len() as f64;
    }
    assert!(worst < 0.8, "worst {worst}");
    assert!((c[0][0] - m[0] - 50.0).abs() < 1.0 && (c[0][1] - m[1]).abs() < 2.5, "finish {:?} {:?}", c[0], m);
    let s = j["sectors"].as_array().unwrap();
    assert_eq!(s.len(), 1);
    assert!((s[0].as_f64().unwrap() - j["survey"]["length_m"].as_f64().unwrap() / 2.0).abs() < 8.0, "{s:?}");
}
#[test]
fn repeat_laps_cancelled_laps_and_a_measured_width() {
    let mut w = Walk::new();
    w.edge("left", 3.5, 1.0, 1.0, [1.0, 0.0]);
    w.edge("left", 3.5, 1.0, 1.0, [-1.0, 0.0]);
    w.edge("right", -3.5, 0.4, 1.0, [0.0, 0.0]);
    w.marks.last_mut().unwrap().1 = "cancel";
    w.edge("right", -3.5, 1.0, 1.0, [0.0, 0.0]);
    w.edge("right", -3.5, 0.6, 1.0, [0.0, 0.0]); // a lap that was not finished is ignored when there is a good one
    let j = make(w, Some(8.0)).unwrap();
    assert_eq!(j["survey"]["laps_left"], 2);
    assert_eq!(j["survey"]["laps_right"], 1);
    assert!((mean(&j["half_width"]) - 4.0).abs() < 0.05);
}
#[test]
fn works_when_gps_gives_no_direction() {
    let mut w = Walk::new();
    w.no_direction = true;
    w.edge("left", 3.5, 1.0, 1.0, [0.0, 0.0]);
    w.edge("right", -3.5, 1.0, 1.0, [0.0, 0.0]);
    let j = make(w, None).unwrap();
    assert!((mean(&j["half_width"]) - 3.5).abs() < 0.3);
    let mut w = Walk::new();
    w.no_direction = true;
    w.repeats = true;
    w.edge("left", 3.5, 1.0, 1.0, [0.0, 0.0]);
    w.edge("right", -3.5, 1.0, 1.0, [0.0, 0.0]);
    let j = make(w, None).unwrap();
    assert!((mean(&j["half_width"]) - 3.5).abs() < 0.3);
}
#[test]
fn works_when_gps_direction_is_stuck() {
    let mut w = Walk::new();
    w.stuck_north = true;
    w.edge("left", 3.5, 1.0, 1.0, [0.0, 0.0]);
    w.edge("right", -3.5, 1.0, 1.0, [0.0, 0.0]);
    let j = make(w, None).unwrap();
    assert!((mean(&j["half_width"]) - 3.5).abs() < 0.3);
}
#[test]
fn mistakes_are_explained() {
    let two = |a: (&'static str, f64, f64, f64), b: (&'static str, f64, f64, f64)| {
        let mut w = Walk::new();
        w.edge(a.0, a.1, a.2, a.3, [0.0, 0.0]);
        w.edge(b.0, b.1, b.2, b.3, [0.0, 0.0]);
        make(w, None).unwrap_err()
    };
    assert!(two(("left", 3.5, 1.0, 1.0), ("left", 3.5, 1.0, 1.0)).contains("right edge is missing"));
    assert!(two(("left", -3.5, 1.0, 1.0), ("right", 3.5, 1.0, 1.0)).contains("swapped"));
    assert!(two(("left", 3.5, 1.0, -1.0), ("right", -3.5, 1.0, -1.0)).contains("swapped"));
    assert!(two(("left", 3.5, 1.0, 1.0), ("right", -3.5, 1.0, -1.0)).contains("driving direction"));
    assert!(two(("left", 3.5, 0.6, 1.0), ("right", -3.5, 1.0, 1.0)).contains("from where it started"));
    assert!(survey(b"junk", "x", None).is_err());
    assert!(survey(b"junk", "x", Some(0.5)).unwrap_err().contains("width"));
}
