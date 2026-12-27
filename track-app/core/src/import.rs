//! Track maps from files people already have: edges drawn in Google Earth (KML), GPX, GeoJSON or CSV, or a track file.
//! Names say what each line is: "Left edge" and "Right edge" (as the driver sees them), or one "Centre line" with a width,
//! or a polygon whose outer and inner rings are the edges. Points named "Finish", "Sector 1", "Sector 2"... are optional.
use crate::track::{to_local, Track};
use serde_json::{json, Value};

type P = [f64; 2];
#[derive(Default, Debug)]
struct Drawn {
    left: Vec<P>,
    right: Vec<P>,
    centre: Vec<P>,
    rings: Vec<Vec<P>>,
    finish: Option<P>,
    sectors: Vec<(String, P)>,
    unnamed: Vec<Vec<P>>,
}

/// Options the file itself cannot say. `width` for a centre line; `clockwise` for a polygon or unnamed edges; `accuracy` in metres.
pub struct Options {
    pub width: Option<f64>,
    pub clockwise: Option<bool>,
    pub accuracy: Option<f64>,
}

/// Reads `data` (format found from its content), checks it and returns a track file. `name` overrides any name in the file.
pub fn import(data: &[u8], name: &str, o: &Options) -> Result<String, String> {
    let text = std::str::from_utf8(data)
        .map_err(|_| "The file is not text. Send a .kml, .gpx, .geojson, .csv or track .json file.")?
        .trim_start_matches('\u{feff}');
    let t = text.trim_start();
    if t.starts_with('{') {
        let v: Value = serde_json::from_str(t).map_err(|e| format!("The JSON file could not be read: {e}"))?;
        if v.get("centre").is_some() {
            let mut v = v;
            v["name"] = json!(name);
            let s = v.to_string();
            Track::from_json(s.as_bytes())?;
            return Ok(s);
        }
        return build(geojson(&v)?, name, o, "geojson");
    }
    let lower = t.to_ascii_lowercase();
    if lower.contains("<kml") {
        return build(kml(t)?, name, o, "kml");
    }
    if lower.contains("<gpx") {
        return build(gpx(t)?, name, o, "gpx");
    }
    build(csv(t)?, name, o, "csv")
}

fn role(d: &mut Drawn, name: &str, line: Vec<P>) {
    let n = name.trim().to_ascii_lowercase();
    if n.contains("left") {
        d.left = line
    } else if n.contains("right") {
        d.right = line
    } else if n.contains("centre") || n.contains("center") || n.contains("racing") || n.contains("middle") {
        d.centre = line
    } else if !line.is_empty() {
        d.unnamed.push(line)
    }
}
fn point(d: &mut Drawn, name: &str, p: P) {
    let n = name.trim().to_ascii_lowercase();
    if n.contains("finish") || n.contains("start") {
        d.finish = Some(p)
    } else if n.contains("sector") || n.contains("split") {
        d.sectors.push((n, p))
    }
}

// --- KML and GPX: a small tag reader is enough, both are flat lists of named lines and points ---
fn blocks<'a>(s: &'a str, tag: &str) -> Vec<&'a str> {
    let (open, close) = (format!("<{tag}"), format!("</{tag}>"));
    let low = s.to_ascii_lowercase();
    let (lo, lc) = (open.to_ascii_lowercase(), close.to_ascii_lowercase());
    let mut out = vec![];
    let mut i = 0;
    while let Some(a) = low[i..].find(&lo) {
        let a = i + a;
        let after = low.as_bytes().get(a + lo.len()).copied().unwrap_or(b'>');
        if !(after == b'>' || after == b' ' || after == b'\n' || after == b'\t' || after == b'\r') {
            i = a + 1;
            continue;
        }
        let Some(b) = low[a..].find(&lc) else { break };
        out.push(&s[a..a + b]);
        i = a + b + lc.len();
    }
    out
}
fn inner<'a>(s: &'a str, tag: &str) -> Option<&'a str> {
    blocks(s, tag).first().map(|b| b.find('>').map_or("", |k| &b[k + 1..]))
}
fn text(s: &str) -> String {
    s.replace("<![CDATA[", "").replace("]]>", "").trim().to_string()
}
fn attr(s: &str, a: &str) -> Option<f64> {
    let k = s.find(&format!("{a}=\""))? + a.len() + 2;
    s[k..].split('"').next()?.parse().ok()
}

fn kml(s: &str) -> Result<Drawn, String> {
    let coords = |b: &str| -> Vec<P> {
        inner(b, "coordinates")
            .map(text)
            .unwrap_or_default()
            .split_whitespace()
            .filter_map(|c| {
                let v: Vec<f64> = c.split(',').filter_map(|x| x.parse().ok()).collect();
                (v.len() >= 2).then(|| [v[1], v[0]])
            })
            .collect()
    };
    let mut d = Drawn::default();
    for pm in blocks(s, "Placemark") {
        let name = inner(pm, "name").map(text).unwrap_or_default();
        if let Some(poly) = blocks(pm, "Polygon").first() {
            for tag in ["outerBoundaryIs", "innerBoundaryIs"] {
                for b in blocks(poly, tag) {
                    let r = coords(b);
                    if r.len() > 3 {
                        d.rings.push(r)
                    }
                }
            }
        } else if let Some(l) = blocks(pm, "LineString").first().or(blocks(pm, "LinearRing").first()) {
            role(&mut d, &name, coords(l));
        } else if let Some(p) = blocks(pm, "Point").first() {
            if let Some(c) = coords(p).first() {
                point(&mut d, &name, *c)
            }
        }
    }
    Ok(d)
}

fn gpx(s: &str) -> Result<Drawn, String> {
    let pts = |b: &str, tag: &str| -> Vec<P> { blocks(b, tag).iter().filter_map(|p| Some([attr(p, "lat")?, attr(p, "lon")?])).collect() };
    let mut d = Drawn::default();
    for t in blocks(s, "trk") {
        let name = inner(t, "name").map(text).unwrap_or_default();
        role(&mut d, &name, pts(t, "trkpt"));
    }
    for r in blocks(s, "rte") {
        let name = inner(r, "name").map(text).unwrap_or_default();
        role(&mut d, &name, pts(r, "rtept"));
    }
    for w in blocks(s, "wpt") {
        if let (Some(la), Some(lo)) = (attr(w, "lat"), attr(w, "lon")) {
            point(&mut d, &inner(w, "name").map(text).unwrap_or_default(), [la, lo])
        }
    }
    Ok(d)
}

fn geojson(v: &Value) -> Result<Drawn, String> {
    let ll = |c: &Value| -> Option<P> { Some([c.get(1)?.as_f64()?, c.get(0)?.as_f64()?]) };
    let line = |c: &Value| -> Vec<P> { c.as_array().map(|a| a.iter().filter_map(ll).collect()).unwrap_or_default() };
    let feats: Vec<Value> = match v["type"].as_str() {
        Some("FeatureCollection") => v["features"].as_array().cloned().unwrap_or_default(),
        Some("Feature") => vec![v.clone()],
        _ => return Err("GeoJSON must be a Feature or FeatureCollection.".into()),
    };
    let mut d = Drawn::default();
    for f in feats {
        let name = f["properties"]["name"].as_str().or(f["properties"]["role"].as_str()).unwrap_or("").to_string();
        let g = &f["geometry"];
        match g["type"].as_str() {
            Some("LineString") => role(&mut d, &name, line(&g["coordinates"])),
            Some("Point") => {
                if let Some(p) = ll(&g["coordinates"]) {
                    point(&mut d, &name, p)
                }
            }
            Some("Polygon") => {
                for r in g["coordinates"].as_array().into_iter().flatten() {
                    let r = line(r);
                    if r.len() > 3 {
                        d.rings.push(r)
                    }
                }
            }
            _ => {}
        }
    }
    Ok(d)
}

/// Rows of `side,lat,lon` (side: left, right, centre, finish, sector 1...), with or without a header.
fn csv(s: &str) -> Result<Drawn, String> {
    let mut d = Drawn::default();
    let (mut l, mut r, mut c) = (vec![], vec![], vec![]);
    for row in s.lines().map(str::trim).filter(|x| !x.is_empty() && !x.starts_with('#')) {
        let f: Vec<&str> = row.split([',', ';', '\t']).map(str::trim).collect();
        if f.len() < 3 {
            continue;
        }
        let (Ok(la), Ok(lo)) = (f[1].parse::<f64>(), f[2].parse::<f64>()) else { continue };
        let side = f[0].to_ascii_lowercase();
        if side.starts_with('l') {
            l.push([la, lo])
        } else if side.starts_with('r') {
            r.push([la, lo])
        } else if side.starts_with('c') || side.starts_with('m') {
            c.push([la, lo])
        } else {
            point(&mut d, &side, [la, lo])
        }
    }
    if l.is_empty() && r.is_empty() && c.is_empty() {
        return Err("No track found. Each CSV row should be side,lat,lon with side left, right, centre, finish or sector.".into());
    }
    d.left = l;
    d.right = r;
    d.centre = c;
    Ok(d)
}

// --- geometry ---
fn sub(a: P, b: P) -> P {
    [a[0] - b[0], a[1] - b[1]]
}
fn len(a: P) -> f64 {
    a[0].hypot(a[1])
}
fn area(r: &[P]) -> f64 {
    (0..r.len())
        .map(|i| {
            let (a, b) = (r[i], r[(i + 1) % r.len()]);
            a[0] * b[1] - b[0] * a[1]
        })
        .sum::<f64>()
        / 2.0
}
/// Closed loop, evenly spaced every `step` metres.
fn even(r: &[P], step: f64) -> Vec<P> {
    let n = r.len();
    let total: f64 = (0..n).map(|i| len(sub(r[(i + 1) % n], r[i]))).sum();
    let m = (total / step).round().max(8.0) as usize;
    let step = total / m as f64;
    let (mut out, mut k, mut done) = (Vec::with_capacity(m), 0, 0.0);
    for i in 0..m {
        let want = i as f64 * step;
        loop {
            let seg = len(sub(r[(k + 1) % n], r[k]));
            if done + seg >= want || k == n - 1 {
                let q = if seg > 0.0 { (want - done) / seg } else { 0.0 };
                let (a, b) = (r[k], r[(k + 1) % n]);
                out.push([a[0] + (b[0] - a[0]) * q, a[1] + (b[1] - a[1]) * q]);
                break;
            }
            done += seg;
            k += 1;
        }
    }
    out
}
fn nearest(r: &[P], p: P) -> (usize, f64) {
    r.iter().enumerate().map(|(i, q)| (i, len(sub(*q, p)))).min_by(|a, b| a.1.total_cmp(&b.1)).unwrap()
}
fn smooth(v: &[P], k: usize) -> Vec<P> {
    let n = v.len();
    (0..n)
        .map(|i| {
            let mut s = [0.0, 0.0];
            for d in 0..=2 * k {
                let q = v[(i + n + d - k) % n];
                s[0] += q[0];
                s[1] += q[1];
            }
            [s[0] / (2 * k + 1) as f64, s[1] / (2 * k + 1) as f64]
        })
        .collect()
}
fn crosses(c: &[P]) -> bool {
    let n = c.len();
    let side = |a: P, b: P, p: P| (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0]);
    for i in 0..n {
        for j in i + 2..n {
            if i == 0 && j == n - 1 {
                continue;
            }
            let (a, b, p, q) = (c[i], c[(i + 1) % n], c[j], c[(j + 1) % n]);
            if side(a, b, p) * side(a, b, q) < 0.0 && side(p, q, a) * side(p, q, b) < 0.0 {
                return true;
            }
        }
    }
    false
}

fn build(mut d: Drawn, name: &str, o: &Options, source: &str) -> Result<String, String> {
    // unnamed lines: two make the edges, one is a centre line
    if d.left.is_empty() && d.right.is_empty() && d.centre.is_empty() {
        match d.unnamed.len() {
            1 => d.centre = d.unnamed.remove(0),
            2 => {
                d.rings.push(d.unnamed.remove(0));
                d.rings.push(d.unnamed.remove(0))
            }
            _ => {}
        }
    }
    let all: Vec<P> = d.left.iter().chain(&d.right).chain(&d.centre).chain(d.rings.iter().flatten()).copied().collect();
    if all.len() < 6 {
        return Err("No track found. Draw the left and right edges as two paths (or one centre line), and name them.".into());
    }
    if all.iter().any(|p| !(p[0].abs() <= 90.0 && p[1].abs() <= 180.0)) {
        return Err("Some points are not valid latitude and longitude.".into());
    }
    let origin = d.finish.unwrap_or(all[0]);
    let loc = |v: &[P]| -> Vec<P> { v.iter().map(|p| to_local(origin, p[0], p[1])).collect() };
    let fin = d.finish.map(|p| to_local(origin, p[0], p[1]));
    let close = |v: Vec<P>| -> Result<Vec<P>, String> {
        if v.len() < 4 {
            return Err("A line has too few points.".into());
        }
        let gap = len(sub(v[0], v[v.len() - 1]));
        if gap > 40.0 {
            return Err(format!("A line does not go all the way round: its ends are {gap:.0} m apart. Draw each edge as a full loop."));
        }
        Ok(v)
    };

    // edges as loops 0.5 m apart; left edge on the left of the driving direction
    let (left, right) = if !d.left.is_empty() || !d.right.is_empty() {
        if d.left.is_empty() || d.right.is_empty() {
            return Err(format!(
                "The {} edge is missing. Draw both edges and name them \"Left edge\" and \"Right edge\".",
                if d.left.is_empty() { "left" } else { "right" }
            ));
        }
        (even(&close(loc(&d.left))?, 0.5), even(&close(loc(&d.right))?, 0.5))
    } else if !d.centre.is_empty() {
        let w = o.width.ok_or("A centre line needs the track width in metres.")?;
        if !(3.0..=30.0).contains(&w) {
            return Err("The width must be 3 to 30 metres.".into());
        }
        let c = even(&close(loc(&d.centre))?, 0.5);
        let n = c.len();
        let nrm = |i: usize| {
            let t = sub(c[(i + 2) % n], c[(i + n - 2) % n]);
            let l = len(t).max(1e-9);
            [-t[1] / l, t[0] / l]
        };
        (
            (0..n)
                .map(|i| {
                    let q = nrm(i);
                    [c[i][0] + q[0] * w / 2.0, c[i][1] + q[1] * w / 2.0]
                })
                .collect(),
            (0..n)
                .map(|i| {
                    let q = nrm(i);
                    [c[i][0] - q[0] * w / 2.0, c[i][1] - q[1] * w / 2.0]
                })
                .collect(),
        )
    } else {
        if d.rings.len() < 2 {
            return Err("A polygon needs an outer and an inner edge.".into());
        }
        let mut rings: Vec<Vec<P>> = d.rings.iter().map(|r| loc(r)).collect();
        rings.sort_by(|a, b| area(b).abs().total_cmp(&area(a).abs()));
        let (mut outer, mut inner) = (even(&rings[0], 0.5), even(&rings[1], 0.5));
        let cw = o.clockwise.ok_or("Say which way round the track is driven: clockwise or anticlockwise.")?;
        // anticlockwise driving: outer edge on the right
        if area(&outer) < 0.0 {
            outer.reverse();
        }
        if area(&inner) < 0.0 {
            inner.reverse();
        }
        if cw {
            outer.reverse();
            inner.reverse();
            (outer, inner)
        } else {
            (inner, outer)
        }
    };

    // centre line: walk the left edge, half way to the right edge
    let mut centre: Vec<P> = left
        .iter()
        .step_by(2)
        .map(|p| {
            let (j, _) = nearest(&right, *p);
            [(p[0] + right[j][0]) / 2.0, (p[1] + right[j][1]) / 2.0]
        })
        .collect();
    centre = even(&smooth(&centre, 3), 0.5);
    // driving direction: the left edge must lie to the left
    let lside = |c: &[P]| -> f64 {
        let n = c.len();
        (0..n)
            .step_by(10)
            .map(|i| {
                let t = sub(c[(i + 1) % n], c[i]);
                let (j, _) = nearest(&left, c[i]);
                let v = sub(left[j], c[i]);
                t[0] * v[1] - t[1] * v[0]
            })
            .sum()
    };
    if lside(&centre) < 0.0 {
        centre.reverse();
    }
    if let Some(f) = fin {
        let (k, dist) = nearest(&centre, f);
        if dist > 30.0 {
            return Err(format!("The finish line point is {dist:.0} m from the track."));
        }
        centre.rotate_left(k);
    }
    let n = centre.len();
    let half: Vec<f64> = centre.iter().map(|p| (nearest(&left, *p).1 + nearest(&right, *p).1) / 2.0).collect();
    let length: f64 = (0..n).map(|i| len(sub(centre[(i + 1) % n], centre[i]))).sum();
    let mean_w = 2.0 * half.iter().sum::<f64>() / n as f64;
    if !(3.0..=30.0).contains(&mean_w) {
        return Err(format!("The track comes out {mean_w:.1} m wide. Check that both edges are of the same track."));
    }
    if crosses(&centre.iter().step_by(10).copied().collect::<Vec<_>>()) {
        return Err("The track crosses itself. Check the order of the points, or that left and right are not swapped.".into());
    }
    let at = |p: P| {
        let (k, _) = nearest(&centre, p);
        (0..k).map(|i| len(sub(centre[i + 1], centre[i]))).sum::<f64>()
    };
    let mut sec: Vec<(String, f64)> = d
        .sectors
        .iter()
        .map(|(nm, p)| (nm.clone(), at(to_local(origin, p[0], p[1]))))
        .filter(|x| x.1 > 20.0 && x.1 < length - 20.0)
        .collect();
    sec.sort_by(|a, b| a.1.total_cmp(&b.1));
    let lines: Vec<f64> = if sec.is_empty() { vec![length / 3.0, 2.0 * length / 3.0] } else { sec.iter().map(|x| x.1).collect() };
    let acc = o.accuracy.unwrap_or(if source == "csv" { 1.0 } else { 1.5 }).clamp(0.02, 10.0);
    let mm = |v: f64| (v * 1000.0).round() / 1000.0;
    let out = json!({ "name": name, "origin": origin, "centre": centre.iter().map(|p| [mm(p[0]), mm(p[1])]).collect::<Vec<_>>(), "half_width": half.iter().map(|h| mm(h.clamp(1.0, 15.0))).collect::<Vec<_>>(),
        "shift_sd": mm(acc), "edge_sd": mm(0.3 * acc), "sectors": lines.iter().map(|x| mm(*x)).collect::<Vec<_>>(),
        "import": { "source": source, "length_m": mm(length), "width_m": mm(mean_w), "finish_given": fin.is_some(), "sectors_given": !sec.is_empty() } }).to_string();
    Track::from_json(out.as_bytes())?;
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    /// An oval 120 m by 60 m round its centre line, 8 m wide, driven anticlockwise, near Bengaluru.
    fn ring(r: f64) -> Vec<P> {
        (0..200)
            .map(|i| {
                let a = i as f64 / 200.0 * std::f64::consts::TAU;
                [12.97 + (30.0 + r) * a.sin() / 111_000.0, 77.59 + (60.0 + r) * a.cos() / 108_000.0]
            })
            .collect()
    }
    fn coords(v: &[P]) -> String {
        v.iter().map(|p| format!("{},{},0", p[1], p[0])).collect::<Vec<_>>().join(" ")
    }
    fn opts() -> Options {
        Options { width: None, clockwise: None, accuracy: None }
    }
    fn track(s: &str) -> Track {
        Track::from_json(s.as_bytes()).unwrap()
    }

    #[test]
    fn kml_edges_make_a_track() {
        let k = format!("<kml><Document><Placemark><name>Left edge</name><LineString><coordinates>{}</coordinates></LineString></Placemark><Placemark><name>Right edge</name><LineString><coordinates>{}</coordinates></LineString></Placemark><Placemark><name>Finish</name><Point><coordinates>77.5905556,12.97,0</coordinates></Point></Placemark></Document></kml>", coords(&ring(-4.0)), coords(&ring(4.0)));
        let t = track(&import(k.as_bytes(), "Oval", &opts()).unwrap());
        assert!((t.length - 290.0).abs() < 30.0, "{}", t.length);
        let w = 2.0 * t.half_width.iter().sum::<f64>() / t.half_width.len() as f64;
        assert!((w - 8.0).abs() < 1.0, "{w}");
    }
    #[test]
    fn swapped_or_missing_edges_are_explained() {
        let one = format!(
            "<kml><Placemark><name>Left edge</name><LineString><coordinates>{}</coordinates></LineString></Placemark></kml>",
            coords(&ring(-4.0))
        );
        assert!(import(one.as_bytes(), "x", &opts()).unwrap_err().contains("right edge is missing"));
        assert!(import(b"hello", "x", &opts()).unwrap_err().contains("No track found"));
    }
    #[test]
    fn gpx_geojson_csv_and_centre_line() {
        let g = format!(
            "<gpx><trk><name>Centre line</name><trkseg>{}</trkseg></trk></gpx>",
            ring(0.0).iter().map(|p| format!("<trkpt lat=\"{}\" lon=\"{}\"></trkpt>", p[0], p[1])).collect::<String>()
        );
        assert!(import(g.as_bytes(), "x", &opts()).unwrap_err().contains("width"));
        track(&import(g.as_bytes(), "x", &Options { width: Some(9.0), ..opts() }).unwrap());
        let line = |v: &[P]| serde_json::to_string(&v.iter().map(|p| [p[1], p[0]]).collect::<Vec<_>>()).unwrap();
        let gj = format!(
            r#"{{"type":"FeatureCollection","features":[{{"type":"Feature","properties":{{"name":"Left edge"}},"geometry":{{"type":"LineString","coordinates":{}}}}},{{"type":"Feature","properties":{{"name":"Right edge"}},"geometry":{{"type":"LineString","coordinates":{}}}}}]}}"#,
            line(&ring(-4.0)),
            line(&ring(4.0))
        );
        track(&import(gj.as_bytes(), "x", &opts()).unwrap());
        let c: String = ring(-4.0)
            .iter()
            .map(|p| format!("left,{},{}\n", p[0], p[1]))
            .chain(ring(4.0).iter().map(|p| format!("right,{},{}\n", p[0], p[1])))
            .collect();
        track(&import(format!("side,lat,lon\n{c}").as_bytes(), "x", &opts()).unwrap());
    }
    #[test]
    fn polygon_needs_a_direction() {
        let k = format!("<kml><Placemark><name>Track</name><Polygon><outerBoundaryIs><LinearRing><coordinates>{}</coordinates></LinearRing></outerBoundaryIs><innerBoundaryIs><LinearRing><coordinates>{}</coordinates></LinearRing></innerBoundaryIs></Polygon></Placemark></kml>", coords(&ring(4.0)), coords(&ring(-4.0)));
        assert!(import(k.as_bytes(), "x", &opts()).unwrap_err().contains("clockwise"));
        track(&import(k.as_bytes(), "x", &Options { clockwise: Some(false), ..opts() }).unwrap());
    }
}
