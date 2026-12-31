//! Track map: closed centreline, width and optional height, in metres around a GPS origin.
use serde::Deserialize;
use std::collections::HashMap;

#[derive(Deserialize)]
struct TrackFile {
    name: String,
    origin: [f64; 2],
    centre: Vec<[f64; 2]>,
    half_width: Vec<f64>,
    #[serde(default)]
    height: Option<Vec<f64>>,
    #[serde(default)]
    sectors: Vec<f64>,
    #[serde(default)]
    shift_sd: f64,
    #[serde(default)]
    edge_sd: f64,
}

pub struct Track {
    /// How far the whole map may be shifted, in metres (surveyed with a phone: a few metres; drawn from precise data: 0).
    pub shift_sd: f64,
    /// Expected error of the edges themselves. A kart must be this far outside before a lap is called off track.
    pub edge_sd: f64,
    pub name: String,
    pub origin: [f64; 2],
    pub length: f64,
    pub step: f64,
    pub sectors: Vec<f64>,
    pub xy: Vec<[f64; 2]>,
    pub heading: Vec<f64>,
    pub curvature: Vec<f64>,
    pub half_width: Vec<f64>,
    pub height: Option<Vec<f64>>,
    grid: HashMap<(i32, i32), Vec<u32>>,
}
#[derive(Clone, Copy, Debug)]
pub struct Spot {
    pub s: f64,
    pub n: f64,
    pub heading: f64,
    pub half_width: f64,
    pub height: f64,
    pub grade: f64,
}
const CELL: f64 = 8.0;

pub fn wrap(a: f64) -> f64 {
    (a + std::f64::consts::PI).rem_euclid(2.0 * std::f64::consts::PI) - std::f64::consts::PI
}

impl Track {
    pub fn from_json(j: &[u8]) -> Result<Track, String> {
        let f: TrackFile = serde_json::from_slice(j).map_err(|e| format!("track file: {e}"))?;
        let m = f.centre.len();
        if m < 20 || f.half_width.len() != m || f.height.as_ref().is_some_and(|h| h.len() != m) {
            return Err("track file: needs 20+ points, with a width (and height, if given) for each".into());
        }
        if f.centre.iter().flatten().chain(&f.half_width).chain(&f.origin).any(|v| !v.is_finite()) {
            return Err("track file: not a number".into());
        }
        // even spacing of about half a metre
        let mut cum = vec![0.0];
        for i in 0..m {
            let (a, b) = (f.centre[i], f.centre[(i + 1) % m]);
            cum.push(cum[i] + (b[0] - a[0]).hypot(b[1] - a[1]));
        }
        let length = cum[m];
        if !(50.0..100_000.0).contains(&length) {
            return Err("track file: length must be 50 m to 100 km".into());
        }
        let n = (length / 0.5).round() as usize;
        let step = length / n as f64;
        let mut k = 0;
        let (mut xy, mut hw, mut z) = (vec![], vec![], vec![]);
        for i in 0..n {
            let s = i as f64 * step;
            while cum[k + 1] < s {
                k += 1;
            }
            let q = (s - cum[k]) / (cum[k + 1] - cum[k]).max(1e-9);
            let l = (k + 1) % m;
            let mix = |a: f64, b: f64| a + (b - a) * q;
            xy.push([mix(f.centre[k][0], f.centre[l][0]), mix(f.centre[k][1], f.centre[l][1])]);
            hw.push(mix(f.half_width[k], f.half_width[l]));
            if let Some(h) = &f.height {
                z.push(mix(h[k], h[l]));
            }
        }
        let at = |i: usize, d: isize| xy[(i as isize + d).rem_euclid(n as isize) as usize];
        let heading: Vec<f64> = (0..n)
            .map(|i| {
                let (a, b) = (at(i, -1), at(i, 1));
                (b[1] - a[1]).atan2(b[0] - a[0])
            })
            .collect();
        let curvature = (0..n).map(|i| wrap(heading[(i + 2) % n] - heading[(i + n - 2) % n]) / (4.0 * step)).collect();
        let mut grid: HashMap<(i32, i32), Vec<u32>> = HashMap::new();
        for (i, p) in xy.iter().enumerate() {
            grid.entry(((p[0] / CELL).floor() as i32, (p[1] / CELL).floor() as i32)).or_default().push(i as u32);
        }
        let sane = |v: f64| if v.is_finite() { v.clamp(0.0, 20.0) } else { 0.0 };
        Ok(Track {
            shift_sd: sane(f.shift_sd),
            edge_sd: sane(f.edge_sd),
            name: f.name,
            origin: f.origin,
            length,
            step,
            sectors: f.sectors,
            xy,
            heading,
            curvature,
            half_width: hw,
            height: f.height.map(|_| z),
            grid,
        })
    }

    pub fn local(&self, lat: f64, lon: f64) -> [f64; 2] {
        to_local(self.origin, lat, lon)
    }

    pub fn project(&self, x: f64, y: f64) -> Spot {
        self.spot(self.nearest(x, y), x, y)
    }

    /// Positions in order along a drive (time, x, y), each placed near where the last one was: where two parts of the track run close
    /// together (the top straight and the one inside it, 12 m apart), a position a few metres off the line is not taken for the other
    /// part. Searches from 20 m behind to 40 m ahead; only when the kart is clearly lost there (the pits, a wild jump) is it found
    /// anywhere.
    pub fn follow(&self, points: impl Iterator<Item = (f64, f64, f64)>) -> Vec<Spot> {
        let n = self.xy.len() as isize;
        let (back, ahead) = ((20.0 / self.step).ceil() as isize, (40.0 / self.step).ceil() as isize);
        let mut cur: Option<usize> = None;
        points
            .map(|(_, x, y)| {
                let d2 = |i: usize| (self.xy[i][0] - x).powi(2) + (self.xy[i][1] - y).powi(2);
                let i = match cur {
                    None => self.nearest(x, y),
                    Some(c) => {
                        let (bd, bi) = (-back..=ahead)
                            .map(|k| (c as isize + k).rem_euclid(n) as usize)
                            .map(|i| (d2(i), i))
                            .min_by(|a, b| a.0.total_cmp(&b.0))
                            .unwrap();
                        // lost: far from where it was followed, and another part of the track is much nearer (the pits, a wild jump)
                        let g = if bd > 15.0 * 15.0 { Some(self.nearest(x, y)) } else { None };
                        match g {
                            Some(g) if d2(g) < 0.25 * bd => g,
                            _ => bi,
                        }
                    }
                };
                cur = Some(i);
                self.spot(i, x, y)
            })
            .collect()
    }

    fn nearest(&self, x: f64, y: f64) -> usize {
        let d2 = |i: usize| (self.xy[i][0] - x).powi(2) + (self.xy[i][1] - y).powi(2);
        let (cx, cy) = ((x / CELL).floor() as i32, (y / CELL).floor() as i32);
        let near = (-1..=1)
            .flat_map(|a| (-1..=1).map(move |b| (cx + a, cy + b)))
            .filter_map(|c| self.grid.get(&c))
            .flatten()
            .map(|&i| (d2(i as usize), i as usize))
            .min_by(|a, b| a.0.total_cmp(&b.0))
            .filter(|b| b.0 < CELL * CELL);
        near.unwrap_or_else(|| (0..self.xy.len()).map(|i| (d2(i), i)).min_by(|a, b| a.0.total_cmp(&b.0)).unwrap()).1
    }

    fn spot(&self, i: usize, x: f64, y: f64) -> Spot {
        let (sh, ch) = self.heading[i].sin_cos();
        let (dx, dy) = (x - self.xy[i][0], y - self.xy[i][1]);
        let along = (dx * ch + dy * sh).clamp(-self.step, self.step);
        let n = self.xy.len();
        let (height, grade) = self.height.as_ref().map_or((0.0, 0.0), |h| {
            let g = (h[(i + 4) % n] - h[(i + n - 4) % n]) / (8.0 * self.step);
            (h[i] + g * along, g)
        });
        Spot {
            s: (i as f64 * self.step + along).rem_euclid(self.length),
            n: -dx * sh + dy * ch,
            heading: self.heading[i] + self.curvature[i] * along,
            half_width: self.half_width[i],
            height,
            grade,
        }
    }

    /// Continuous distance from wrapped positions.
    pub fn unwrap(&self, s: impl Iterator<Item = f64>) -> Vec<f64> {
        let (mut out, mut add, mut prev): (Vec<f64>, f64, Option<f64>) = (vec![], 0.0, None);
        for v in s {
            if let Some(p) = prev {
                add -= ((v - p) / self.length).round() * self.length;
            }
            prev = Some(v);
            out.push(v + add);
        }
        out
    }
}

/// Metres east and north of the origin, on the WGS-84 ellipsoid (good to millimetres over a track).
pub fn to_local(o: [f64; 2], lat: f64, lon: f64) -> [f64; 2] {
    let s2 = o[0].to_radians().sin().powi(2);
    let w = 1.0 - 0.006_694_379_990_14 * s2;
    let (rn, rm) = (6_378_137.0 / w.sqrt(), 6_378_137.0 * (1.0 - 0.006_694_379_990_14) / w.powf(1.5));
    [(lon - o[1]).to_radians() * rn * o[0].to_radians().cos(), (lat - o[0]).to_radians() * rm]
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A stadium: two 200 m straights 12 m apart, joined by tight half circles (like Aruani's top straight and the one inside it).
    fn stadium() -> Track {
        let mut c = vec![];
        for i in 0..200 {
            c.push([i as f64, 0.0]); // east along y = 0
        }
        for k in 0..30 {
            let a = std::f64::consts::PI / 2.0 - std::f64::consts::PI * k as f64 / 30.0;
            c.push([200.0 + 6.0 * a.cos(), -6.0 + 6.0 * a.sin()]);
        }
        for i in 0..200 {
            c.push([200.0 - i as f64, -12.0]); // back west along y = -12
        }
        for k in 0..30 {
            let a = -std::f64::consts::PI / 2.0 - std::f64::consts::PI * k as f64 / 30.0;
            c.push([6.0 * a.cos(), -6.0 + 6.0 * a.sin()]);
        }
        let j = serde_json::json!({"name": "stadium", "origin": [0.0, 0.0], "half_width": vec![4.0; c.len()], "centre": c});
        Track::from_json(j.to_string().as_bytes()).unwrap()
    }

    #[test]
    fn a_kart_off_its_line_stays_on_its_own_straight() {
        let tr = stadium();
        // along the bottom straight (going west), 6.5 m towards the top one: nearer the wrong straight
        let drive: Vec<(f64, f64, f64)> = (0..150).map(|i| (i as f64 * 0.1, 180.0 - i as f64, -12.0 + 6.5)).collect();
        let first = tr.project(drive[0].1, -12.0).s; // where it really is, on the bottom straight
        assert!(tr.project(drive[10].1, drive[10].2).s < 200.0, "the plain projection takes the other straight (the old fault)");
        let s = tr.follow(std::iter::once((-0.1, 181.0, -12.0)).chain(drive.iter().copied()));
        for (k, p) in s.iter().enumerate().skip(1) {
            let want = (first + (k - 1) as f64 + 1.0 - 1.0).rem_euclid(tr.length);
            assert!((p.s - want).abs() < 2.0 || (p.s - want).abs() > tr.length - 2.0, "point {k} at {} not {}", p.s, want);
        }
    }

    #[test]
    fn a_kart_found_again_after_the_pits() {
        let tr = stadium();
        // followed on the bottom straight, then 60 m away (the pits), then back on the top straight: found there
        let s = tr.follow([(0.0, 100.0, -12.0), (1.0, 100.0, -80.0), (2.0, 50.0, 0.0)].into_iter());
        assert!((s[2].s - 50.0).abs() < 1.0, "found at {}", s[2].s);
    }
}
