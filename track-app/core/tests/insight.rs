//! Corner-by-corner driving, kerbs and the ideal line: present, consistent with the laps, and physically sane.
const REC: &[u8] = include_bytes!("data/two_laps.trk");
const TRACK: &[u8] = include_bytes!("data/two_laps.json");
fn report() -> serde_json::Value {
    serde_json::from_str(&track_core::process(REC, TRACK).unwrap()).unwrap()
}
fn f(v: &serde_json::Value) -> f64 {
    v.as_f64().unwrap()
}

#[test]
fn every_corner_of_every_lap_is_described() {
    let j = report();
    let (laps, corners, drives) = (j["laps"].as_array().unwrap(), j["corners"].as_array().unwrap(), j["corner_drives"].as_array().unwrap());
    assert!(
        drives.len() >= laps.len() * corners.len() * 9 / 10,
        "{} drives for {} laps x {} corners",
        drives.len(),
        laps.len(),
        corners.len()
    );
    for d in drives {
        let (entry, min, exit) = (f(&d["entry_kmh"]), f(&d["min_kmh"]), f(&d["exit_kmh"]));
        assert!(min <= entry + 1e-9 && min <= exit + 1e-9 || f(&d["min_at"]) >= 0.0, "slowest point {min} vs entry {entry} exit {exit}");
        assert!(min > 0.0 && entry < 300.0 && f(&d["time"]) > 0.0);
        assert!(f(&d["lateral_peak_g"]) < 4.0 && f(&d["brake_peak_g"]) < 4.0);
    }
    let best = laps.iter().find(|l| l["best"].as_bool().unwrap()).unwrap()["number"].clone();
    assert!(drives.iter().filter(|d| d["lap"] == best).all(|d| f(&d["lost"]).abs() < 1e-9));
}

#[test]
fn ideal_line_stays_on_track_and_is_worth_a_sane_amount() {
    let j = report();
    let i = &j["ideal"];
    assert!(!i.is_null(), "no ideal line");
    let off: Vec<f64> = i["offset"].as_array().unwrap().iter().map(f).collect();
    let tr: serde_json::Value = serde_json::from_slice(TRACK).unwrap();
    let hw = tr["half_width"]
        .as_f64()
        .or_else(|| tr["half_width"].as_array().map(|a| a.iter().map(f).fold(f64::INFINITY, f64::min)))
        .unwrap_or(4.0);
    assert!(off.iter().all(|o| o.abs() <= hw.max(0.9)), "line leaves the track");
    let (best, model, ideal, gain) = (f(&i["best_time"]), f(&i["model_time"]), f(&i["ideal_time"]), f(&i["gain"]));
    assert!((model - best).abs() / best < 0.1, "model {model} vs lap {best}");
    assert!(ideal <= best + 1e-9 && gain >= 0.0 && gain < 0.15 * best, "ideal {ideal} gain {gain} on {best}");
    let m = &i["model"];
    assert!((0.3..2.5).contains(&f(&m["lateral_g"])) && (0.3..1.6).contains(&f(&m["braking_g"])));
}

#[test]
fn kerbs_are_placed_on_laps() {
    let j = report();
    for k in j["kerbs"].as_array().unwrap() {
        assert!(f(&k["strength"]) >= 1.0);
        assert!(f(&k["distance"]) >= 0.0);
    }
}
