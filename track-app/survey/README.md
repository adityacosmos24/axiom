# Track survey and telemetry from an action camera

These tools turn filmed laps into an Axiom track map with the same fields as `core/src/track.rs`: centre line, width at every point, height, sectors and the error terms. They also pull ground-truth telemetry out of the same footage, to check and tune the engine. They built **Aruani Grid** (`server/seed/aruani-grid.json`) from two DJI Osmo Action 4 sessions (4K, 60 fps, 4:3), placed using the rider's own phone GPS.

Results for Aruani Grid:

| | |
|---|---|
| Centre line | 905 m, 1,806 points, a true middle of the tarmac (not the driving line) |
| Width | measured at every point, median 8.5 m (kerbs count as track) |
| Repeatability | edges measured on two days agree to 0.7 m median, 1.5–1.9 m at the 90th percentile |
| Height | 0.6 m of rise and fall; the two days agree to 3 cm median (r 0.95) |
| Position | placed on 33 phone GPS fixes from two sessions: about ±2 m (`shift_sd` 2.0) |
| Corners (engine rule) | 15 |
| Third day (17 Oct, not used to build the map) | its laps fit the map with 96% of the path inside the edges; centre-line length within 0.8%; width within 0.2-0.5 m. Its edges agree to 1.2-1.7 m median (`compare_days.py`), against 0.5 m between the two map days: its own model is bent by 2-3.6 m in three stretches, where both edges move together |
| Engine check | a `.trk` built from the 26 Dec session (`make_trk.py`) gives laps within 0.02–0.23 s of the video timing |

![road map](results/aruani-grid-road-map.png)

## Pipeline

Work in a data folder (`SURVEY_DIR`, the default is the current folder) laid out as `s<id>/images`, `s<id>/txtf` (COLMAP text model) and so on. Copy `sessions.example.json` to `sessions.json` there. The data folder is never committed (see `.gitignore`).

1. **Camera motion** (the DJI `djmd` track: attitude quaternion and accelerometer at 60 Hz):
   `ffmpeg -i V.MP4 -map 0:d:0 -c copy -f data V.djmd && python3 imu.py V.djmd V.imu.csv && python3 laps.py V.imu.csv` (writes the heading, used for pairing).
2. **Camera path (COLMAP)**: `run_session.sh` extracts frames at 3 fps (1600×1200, bottom 46% masked), runs fisheye features, builds lap-to-lap pairs from the heading (`pairs_yaw.py`) and matches them. Then `chunk_map.sh` maps in overlapping 600-frame chunks, merges them, drops cameras a bad join left far from the rest (`drop_far.py`), re-triangulates, bundle-adjusts and drops runaway points (set `PY` to a Python with the requirements). COLMAP 4's `global_mapper` was tried on the 17 Oct session: 21 min against about 75 and nearly every frame placed, with lap times within 0.3 s, but parts of the track came out bent by several metres (66% of the laps inside the edges against 96%, even after a full bundle adjustment). Keep the chunked mapper for surveys. Hardware decode (`-hwaccel videotoolbox`) makes extraction about 15× faster on a Mac.
3. **Scale and orientation**: `topview.py MODEL OSM_WAYS.json SCALE OUT.png` fits the camera path to the OpenStreetMap outline (scale, rotation, mirror, ICP). It writes `OUT.png.npy`, the 2D path in metres. `imuscale.py` cross-checks the scale against the accelerometer, and `laps_gate.py` times laps at a gate.
4. **Reference line**: `build_track.py` averages the laps into a first centre line (v1). It's only the starting point for step 5.
5. **Road edges**: `ground_points.py` segments road with SegFormer-B5 (ADE20K) and projects road and not-road pixels onto the ground. Camera height comes from the 3D points; `hcal.py` checks it by near/far consistency. `edges.py REF.json OUT ground_A.npz@k,ground_B.npz@k [gps_fit.json]` builds a road-probability grid at 0.2 m and finds both edges every 0.5 m along the normals. It guards against hairpins and junctions, iterates the centre line and writes the track JSON and KML. `@k` corrects one session's camera height.
6. **Height**: `heights.py` (camera height along the ground normal, per session; the two sessions and scales are inline for now), then `add_height.py`.
7. **GPS placement** (optional): `timeline_extract.py` reads a Google Timeline export and keeps fixes near the track. `gps_fit.py` solves each session's phone-to-camera clock offset and fits a rigid transform to the fixes; scale is kept, because pocket GPS biases it. Location history stays local.
8. **Corners**: `corners.py` is a line-for-line port of `track.rs` resampling and `analysis::corners`, so corners can be checked without building the engine.

## Telemetry from the same footage

- `telemetry.py SESSION IMU_CSV` splits the 60 Hz IMU into longitudinal and lateral g. The camera's heading drifts 110–255° in a session, so it is re-aligned to the video every 10 s. Speed fuses the video (below 0.5 Hz) with the integrated IMU (above). Checked against the video: lateral r 0.98–0.99, longitudinal r 0.6–0.74 (rms about 0.09 g), laps within 0.08 s. It writes per-corner, per-lap stats: brake point, peak decel, trail braking, coasting, minimum speed and where, throttle pickup, peak lateral g, time lost against the best lap. Print them with `corner_report.py`; plot them with `plot_corner.py`.
- `jolts.py`: vertical jolts (3–25 Hz band, rolling RMS). On both days they cluster on the inside of the same corners, so they are **apex-kerb strikes**: kerb use per corner and lap, and an independent check of the edges.
- `raceline.py [SESSION]`: a minimum-curvature ideal line inside the edges, with a 0.8 m margin. Both lines go through one quasi-steady lap-time model fitted to the rider's own speed trace; for Aruani it reproduces the best lap to 0.06 s. `plot_raceline.py OUT.png` draws the bird's-eye comparison.
- `make_trk.py`: builds an Axiom `.trk` from a filmed session (DJI accelerometer, gyro from the attitude, 1 Hz GPS from the placed video path with phone-like error) to test the engine end to end:
  `docker run --rm --entrypoint /usr/local/bin/track-core -v $PWD:/w <server image> /w/s.trk /w/aruani-grid.json`.

![race line](results/aruani-grid-raceline.png)

## Known limits
- The absolute position is about ±2 m. A 1 Hz GPS log from the Axiom recorder during a lap would tighten it, and would settle the open scale question: timeline GPS suggests +4 ± 1%; the IMU agrees with the current scale.
- `edge_sd` is 1.0 m, from the day-to-day agreement. With 0.5 m, the engine flagged clean laps as off track when fed phone-like GPS error.
- Footage at dusk segments less cleanly (19 Dec). Calibrate camera height on a daylight session.
