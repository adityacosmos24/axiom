# "Reverse engineering repo setup": full session context

Source: Claude Code session `016312e2-72d3-4347-883d-4728e87598dc`, 26 Dec 2026, about 13:33 to 21:22 IST. The session compacted twice. It stopped while verifying the live lap timer because of a Claude billing error ("subscription … payment is past due").

Project folder: **`~/Desktop/aditya/lap-timer/`** (copied here on 27 Dec 2026; not a git repo). All paths below are relative to it.
The original copy is still in the Dec 26 session's scratch workspace, which is deleted along with that session.

Transcript: `~/.claude/projects/-Users-user-Library-Application-Support-Claude-scratch-workspaces-ef06d738-…-scratch-2026-12-26-f73c34/016312e2-….jsonl` (14 MB)

---

## 1. Timeline of what was asked and done

| # | Request | Outcome |
|---|---|---|
| 1 | Set up the REA reverse-engineering repo, give the GitHub link first | https://github.com/morluto/rea. REA 7.2.0 (`rea-agents`) installed globally at `/opt/homebrew/bin/rea`. Added to `~/.claude.json` (backup `~/.claude.json.rea.backup`). Skill at `~/.claude/skills/reverse-engineer-anything` |
| 2 | "Can we use Docker?" then "Build with Docker" | Image `rea-docker:7.2.0` (about 2.6 GB): REA, JDK 25 and Ghidra 12.2 with an arm64 decompiler compiled in. No network, non-root, `~/rea-targets` mounted read-only as `/targets`. Added as MCP server `rea-docker` (backup `~/.claude.json.bak-rea-docker`). Tested: decompiled `x*3==21` to `return param_1 == 7;` |
| 3 | Reverse engineer `~/Downloads/LapTrophy.apk` | Native Kotlin/Java app. All 5,940 of its own methods were decompiled with Ghidra. Report: `LapTrophy-analysis.md` |
| 4–14 | Q&A: IMU/INS/UWB, GPS drift off the track, post-session video, steering and pedals from data, LLM use, languages, Rust, co-driver, Commute and Trip modes | Answered. The decisions are in section 3 |
| 15 | "Start building the track version end to end, MD plan first." Then: "phone is in the **pocket**, not bolted" | `track-app/PLAN.md` plus a Python prototype, simulator and 3D replay |
| 16 | "Publish artifact for plan.md" | https://claude.ai/artifact/V2dZaxmL7QTVV19KKe3RnT (Claude Doc `e2fa2884-7dde-462d-9e85-66ae9b094f0c`, rev 7, matches PLAN.md) |
| 17 | "Not a prototype: final product, scalable, all sensors, listed in the plan" | Production Rust engine `track-core`. Plan updated with a sensor table |
| 18 | "Are we using Docker?" then "I approve" (Android SDK and licence) | Docker only for the Stage 4 server. Android SDK installed. Recorder app v0.1 built |
| 19 | "Build survey tool" | Track-edge walking → map → lap times in the app. `track-recorder-0.2.apk` |
| 20 | "Build the lap timer" (live laps, sectors, spoken times) | **In progress when the session stopped.** Code written, not fully verified, no APK built |

## 2. Key LapTrophy findings (from `LapTrophy-analysis.md`)

- GPS lap timer (about 1 Hz phone GPS). Line crossing is interpolated between two fixes. Three sectors plus an optimal lap. Live delta by matching to the best lap. Lean angle from the gravity sensor. Also rankings, live streaming, voice, ads and a subscription.
- Weaknesses: **the live delta is biased by +0.70 s** on an identical lap. Phone GPS only. Any fix with accuracy ≤50 m is accepted. No smoothing, so the kart is drawn off the track. A crash loses the session (saved only on stop). Shows hundredths with no error margin. Lean reads low in long corners.
- Simulation: better maths alone gave 3–10% less lap error; a 25 Hz receiver gave about 4× less.

## 3. Decisions made (keep these stable)

- **Final product, not a prototype.** Accuracy first, using all useful sensors.
- **The phone is in the driver's pocket** (a chest or sleeve pocket is best).
- Languages: **Rust** = accuracy engine/solver (Android, iPhone, server). **Kotlin** = Android app, recording, live timing, server (Ktor + PostgreSQL, **Docker** at Stage 4). **Python** = test bench. Three.js replay now; Filament + MediaCodec on Android later. **No C++.**
- The LLM only rewords coaching after the session, through your own server. It is never used for timing or for live turn calls.
- Modes: Track first, then Commute (reward smoothness, never speed), then Trip. Later: multi-racer rooms (racer ID, session ID and GPS time already in the format), a 3D replay with every racer, iPhone.

## 4. Artifacts on disk (inside the project folder)

### Top level
- `LapTrophy-analysis.md`: the full reverse-engineering report
- `rea-docker/Dockerfile`, `.dockerignore`, `build.log`

### `track-app/`
- `PLAN.md`: the 5-stage plan, accuracy targets, sensor table, algorithms, technology, risks
- `core/` (Rust `track-core`):
  - `format.rs` (crash-safe chunked recording; kinds include raw GNSS (8) and marks (9))
  - `solver.rs` (whole-session solver, 18 states per 0.1 s node, block-tridiagonal, in place, linear time and memory)
  - `track.rs`, `analysis.rs` (laps, sectors, controls, off-track, coaching), `survey.rs` (map from walked edges), `lib.rs`, `android.rs` (JNI), `ffi.rs`, `main.rs` (CLI: `track-core REC [TRACK]`, `track-core --survey WALK.trk NAME [WIDTH]`)
  - Tests: `tests/hard_cases.rs` (9), `tests/survey.rs` (5), 1 unit test, `tests/data/two_laps.*`
  - Build: `export PATH="$(brew --prefix rustup)/bin:$PATH"; cargo build --release`
- `android/` (package `app.tracklap`, "Track Recorder", minSdk 26, target 36, NDK 28.2):
  - `RecorderService`, `AutoRecorder` (starts by itself when you move, keeps the 30 s before, stops 3 min after parking), `Chunks`, `SessionFile`, `RawGnss`, `Engine` (JNI), `MainActivity`, `Screen`, `TrackMap`, `SurveyActivity`, `LapsActivity`
  - **Lap timer (unverified):** `LiveTimer.kt`, `LiveSession.kt`, `LiveActivity.kt`, `Announcer.kt`, `LiveTimerTest.kt`
  - `jniLibs/` with the Rust engine for arm64, armv7 and x86_64
  - Build: `export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home; ./gradlew --console=plain assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug`
- `release/track-recorder-0.1.apk` (recorder) and `track-recorder-0.2.apk` (adds survey and laps; it still reports versionName 0.1)
- `prototype/`: Python simulator, sensors, solver, evaluators (`evaluate_core.py`, `evaluate_survey.py`, `survey_sim.py`), reports
- `replay/`: Three.js 3D replay (`index.html`, `viewer.js`, `session.json`) with chase, driver and helicopter cameras, a ghost lap, co-driver calls, time-loss list, MP4 export. Preview config in `.claude/launch.json` (port 8123)

### Other
- Session memory: `track-app-product-decisions.md` (in that session's `memory/` folder)
- Published plan: https://claude.ai/artifact/V2dZaxmL7QTVV19KKe3RnT

## 5. Changes made to this Mac

REA (npm global) plus 2 MCP entries in `~/.claude.json`; Docker image `rea-docker:7.2.0`; `~/rea-targets`; rustup and Rust Android targets; Homebrew `android-commandlinetools`, `gradle`, openjdk upgrade; Android SDK at `/opt/homebrew/share/android-commandlinetools` (6.4 GB, only `android-sdk-license` accepted); AVD `track_test`. Test leftovers in `$TMPDIR` (`ui.py`, `flow.py`, `*.trk`, about 35 MB or more) were left in place because a safety check blocked the cleanup.

## 6. Accuracy so far (all simulated or on a virtual phone)

| | Position error | Lap time error |
|---|---|---|
| GPS only | 3.5 m | 0.067 s |
| Pocket phone | 0.61 m | 0.024 s |
| Bolted phone | 0.50 m | 0.019 s |
| Pocket + 25 Hz GPS | 0.18 m | 0.002 s |
| Walked map, 1 / 2 passes per edge | 0.74 / 0.68 m | 0.027 / 0.024 s |

Off-track detection on walked maps is weak: about half are found, and about 1 in 7 clean laps is flagged, so the app says "Possibly off track". A one-hour session takes about 389 MB on the Mac and about 500 MB on the phone.

## 7. Open items as of 26 Dec (most now settled, see section 8)

1. ~~Finish verifying the live lap timer~~: done 27 Dec, 140/140 laps on the virtual phone.
2. ~~Engine slowdown~~: it came from the virtual phone loading the Mac. A 5-minute session takes 0.55 s again.
3. ~~Rebuild and retest after the solver changes~~: done; `evaluate_survey.py` matches the earlier results.
4. Not verified in the UI: map → Save → track list, LapsActivity on the virtual phone, failed screenshots in `android/build/shots/`.
5. **Real-world test**: map a real track, drive with the phone in a pocket, and compare against official times. Nothing has run on a real phone or kart yet.

## 8. Work on 27 Dec 2026

- **Project moved** to `~/Desktop/aditya/lap-timer/`; the old scratch copy was deleted. Plan republished under the claude5 account: https://claude.ai/artifact/2Jp4FVpLPuSYrJ9qnvdbQz (the 26 Dec link belongs to the other app's account).
- **Live lap timer checked** with `prototype/live_data.py` (10 sessions of 8 laps with known times) and `prototype/live_phone.py` (replays them on the virtual phone at 8× speed). Results in `prototype/live-test/results.txt`: 140/140 laps; spoken (engine-refined) lap times 15–43 ms off per session with a pocket phone, 2–5 ms with 25 Hz GPS; GPS alone 37–87 ms.
- **Spoken turn calls built** (`Codriver.kt`): corners and calls come from the engine (`track_core::corners`, JNI `Engine.codriver`). The live position is carried forward 20 times a second from motion readings and corrected for the GPS shift and delay the engine finds after each lap. Time to the corner uses the engine's speed profile of earlier laps. A call interrupts a time; a cut time is repeated afterwards. "Turn calls: on/off" is on the live screen. Final check (`prototype/live-test/results-calls.txt`, 13 sessions): 592/592 calls made; words end on average 1.47 s before the corner (target 1.6 s), spread ±0.1–0.2 s, closest 0.65 s (first lap, before anything is learned).
- GoPro items added to the plan (Stage 2 timing check; Stage 3 import, video overlay and steering from video).
- `release/track-recorder-0.3.apk`: recorder, survey, laps, live timer and turn calls.
- Track importer (Google Earth KML, GPX, GeoJSON, CSV) added to Stage 3 of the plan, to build later. GoPro uses explained in chat (finish-line frames as a ±10 ms timing check, video overlay, extra sensors, steering from video); not in the plan yet.

## 9. Axiom (27 Dec 2026, later)

The app is now **Axiom**: Android app id `app.axiom` (code package stays `app.tracklap`, because the engine's JNI names depend on it).
- **Engine:** track importer `core/src/import.rs` (KML, GPX, GeoJSON, CSV, track JSON; edges, centre line with width, or polygon with direction), CLI `track-core --import`. The lap result also returns GPS shift, delay and a speed profile for live turn calls.
- **Server** `server/`: Kotlin Ktor + PostgreSQL in Docker, `docker compose up -d --build`, **port 8090** (8080 was taken by another program on this Mac). It covers accounts with two roles (owner, rider) and PBKDF2 passwords with JWT; tracks; sessions with codes and QR (`axiom://join/CODE`); live timing; uploads processed by the Rust engine inside the image; results, leaderboards and track history; rooms; the combined replay JSON; Open-Meteo weather and sun position; and coaching (`Coach.kt`: Claude Opus 5.5 at low effort with the `fallbacks: "default"` refusal fallback when `ANTHROPIC_API_KEY` is set, used only if every number matches; otherwise fixed rules). Seed data and test accounts: `server/seed/test-accounts.md`. Tests: `FlowTest.kt` (3). Load test: `server/load_test.py` (60 riders: 0 errors, median 7 ms). The load test left `load-*@axiom.test` accounts and six ended "Load heat" sessions in the database.
- **Replay** `replay/`: new Axiom viewer (`index.html`, `app.js`, `world.js`, `kart.js`, `logo.svg`) with sky, sun and clouds from the real weather, rain, trees, grandstand, kerbs, tyre walls and gantry; detailed karts and drivers (steering, lean); TV, chase, onboard, aerial and free cameras; timing tower, delta, co-driver captions, ghost and moments; MP4 export (verified: valid 1080p MP4). Sample: `replay/samples/saturday-sprint.json`. Old prototype in `replay/legacy/`.
- **App:** Jetpack Compose UI in `android/app/src/main/java/app/tracklap/ui/` (Theme, Welcome, Nav, Home, Session, Tracks, Rooms, Qr, Replay, Common), plus `net/Api.kt`, `net/SessionLink.kt` and `ExternalGps.kt` (Bluetooth NMEA receivers). The old screens survive as Practice tools (`ToolsActivity`). The replay is bundled into the app by the Gradle task `replayAssets`. Test logins appear as one-tap chips in debug builds. Build: `release/axiom-1.0.apk`.
- **Not built:** steering calibration, UWB, GoPro import and timing check, tests on 10 real phones, release signing, privacy policy, HTTPS hosting, Play Store. Nothing has run on a real phone or kart.
