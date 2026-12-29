pub mod analysis;
#[cfg(target_os = "android")]
mod android;
pub mod ffi;
pub mod format;
pub mod import;
pub mod insight;
pub mod solver;
pub mod survey;
pub mod track;

/// One call for the app and the server: recording bytes + track file in, JSON report out.
pub fn process(recording: &[u8], track: &[u8]) -> Result<String, String> {
    let s = format::Session::parse(recording)?;
    let tr = track::Track::from_json(track)?;
    let mut far: Vec<f64> = s
        .gps
        .iter()
        .map(|g| {
            let p = tr.local(g.lat, g.lon);
            let i = (tr.project(p[0], p[1]).s / tr.step) as usize % tr.xy.len();
            (tr.xy[i][0] - p[0]).hypot(tr.xy[i][1] - p[1])
        })
        .collect();
    far.sort_by(f64::total_cmp);
    if far.get(far.len() / 2).is_some_and(|d| *d > 150.0) {
        return Err(format!("This recording was not made at {}.", tr.name));
    }
    let sol = solver::solve(&s, Some(&tr))?;
    let rep = analysis::report(&sol, &tr);
    let drives = insight::corner_drives(&rep.trace, &rep.laps, &rep.corners, &tr);
    let kerbs = insight::kerbs(&s.accel, &rep.trace, &rep.laps, &rep.corners, &tr);
    let ideal = insight::ideal(&rep.trace, &rep.laps, &rep.corners, &tr);
    let mut j = serde_json::to_value(&rep).map_err(|e| e.to_string())?;
    j["corner_drives"] = serde_json::json!(drives);
    j["kerbs"] = serde_json::json!(kerbs);
    j["ideal"] = serde_json::json!(ideal);
    j["meta"] = s.meta.unwrap_or_default();
    j["clock"] = serde_json::json!(s.clock);
    j["quality"] = serde_json::json!({ "converged": sol.converged, "iterations": sol.iterations, "gps_points": sol.gps_used, "gps_delay_s": sol.delay, "file": s.health,
        "mean_position_sd_m": sol.sigma.iter().sum::<f64>() / sol.sigma.len() as f64 });
    Ok(j.to_string())
}

/// Quality check of a recording without a track map: what each sensor delivered and how well the path could be solved.
pub fn check(recording: &[u8]) -> Result<String, String> {
    let s = format::Session::parse(recording)?;
    let sensor = |t: Vec<f64>| {
        let long = t.windows(2).map(|w| w[1] - w[0]).fold(0.0, f64::max);
        let span = t.last().zip(t.first()).map_or(0.0, |(b, a)| b - a);
        serde_json::json!({ "readings": t.len(), "per_second": if span > 0.0 { (t.len() - 1) as f64 / span } else { 0.0 }, "longest_gap_s": long })
    };
    let first = |v: &[(f64, nalgebra::Vector3<f64>)]| v.iter().map(|x| x.0).collect::<Vec<_>>();
    let mut acc: Vec<f64> = s.gps.iter().map(|g| g.hacc).collect();
    acc.sort_by(f64::total_cmp);
    let mut j = serde_json::json!({ "duration_s": s.accel.last().map_or(0.0, |x| x.0), "accelerometer": sensor(first(&s.accel)), "gyroscope": sensor(first(&s.gyro)), "magnetometer": sensor(first(&s.mag)),
        "barometer": sensor(s.baro.iter().map(|x| x.0).collect()), "gps": sensor(s.gps.iter().map(|g| g.t).collect()), "gps_reported_accuracy_m": acc.get(acc.len() / 2), "raw_satellite_epochs": s.raw_gnss, "file": s.health, "meta": s.meta });
    match solver::solve(&s, None) {
        Ok(x) => {
            let speed: Vec<f64> = x.v.iter().map(|v| v.xy().norm()).collect();
            j["path"] = serde_json::json!({ "converged": x.converged, "distance_m": speed.iter().sum::<f64>() * solver::T, "top_speed_kmh": speed.iter().fold(0.0f64, |a, b| a.max(*b)) * 3.6, "gps_delay_s": x.delay, "mean_position_sd_m": x.sigma.iter().sum::<f64>() / x.sigma.len() as f64 });
        }
        Err(e) => j["path_error"] = e.into(),
    }
    Ok(j.to_string())
}

/// A track's corners and what the co-driver says for each, for live turn calls.
pub fn corners(track: &[u8]) -> Result<String, String> {
    let tr = track::Track::from_json(track)?;
    Ok(serde_json::json!({ "length": tr.length, "corners": analysis::corners(&tr) }).to_string())
}

/// Laps only, for refining a lap just after it ends from the last minute or two of recording.
pub fn laps(recording: &[u8], track: &[u8]) -> Result<String, String> {
    let s = format::Session::parse(recording)?;
    let tr = track::Track::from_json(track)?;
    let sol = solver::solve(&s, Some(&tr))?;
    let trace = analysis::trace(&sol, &tr);
    let l = analysis::laps(&sol, &trace, &tr);
    // speed at each place round the lap, every 0.1 s, so live turn calls know where this driver brakes and speeds up
    let profile: Vec<[f64; 2]> = trace
        .distance
        .iter()
        .zip(&trace.speed)
        .map(|(d, v)| [(d.rem_euclid(tr.length) * 10.0).round() / 10.0, (v * 100.0).round() / 100.0])
        .collect();
    // how far GPS sits from the solved path, so the live timer can allow for it: the median, as some fixes are wild
    let (t0, t1) = (sol.t[0], sol.t[sol.t.len() - 1]);
    let (mut dx, mut dy) = (vec![], vec![]);
    for g in s.gps.iter().filter(|g| g.t - sol.delay > t0 && g.t - sol.delay < t1 && g.hacc < 30.0) {
        let p = tr.local(g.lat, g.lon);
        let q = sol.at(g.t - sol.delay).0;
        dx.push(p[0] - q.x);
        dy.push(p[1] - q.y);
    }
    let mid = |mut v: Vec<f64>| {
        v.sort_by(f64::total_cmp);
        v.get(v.len() / 2).copied().unwrap_or(0.0)
    };
    Ok(serde_json::json!({ "laps": l, "converged": sol.converged, "gps_shift": [mid(dx), mid(dy)], "gps_delay_s": sol.delay, "profile": profile }).to_string())
}
