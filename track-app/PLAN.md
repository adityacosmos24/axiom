# Axiom: build plan (track version)

Axiom gives accurate lap times from the phone in a driver's pocket, a co-driver in their ear, and a 3D replay of every session. Track owners run sessions that riders join with a QR code; individuals ride with friends.

Published copy: https://claude.ai/artifact/2Jp4FVpLPuSYrJ9qnvdbQz (keep both in step).

## Goal

1. Accurate laps, sectors and racing line
2. Estimated steering, throttle and brake, always labelled as estimates
3. A 3D replay of the whole session, with every racer and the real weather, exportable as video
4. A co-driver that calls the turns, plus coaching after the session
5. Several racers in one session, live and in one shared replay

It works offline with the phone alone; sessions, results and replays need the Axiom server. Later versions: Commute, Trip, motorcycles, iPhone.

## Two kinds of account

| | Track owner | Individual (rider) |
|---|---|---|
| Sessions | Starts sessions at their tracks; riders join by QR code or code, or are added by email | Joins by scanning the owner's QR code; starts sessions with friends |
| Tracks | Uploads track maps in any supported format | Can upload tracks too (not marked official) |
| After the session | Results, live board, every previous race at their tracks | Results, laps, coaching and the 3D replay of the whole session |
| Rooms | – | Rooms: the same friends compete across sessions, with a room leaderboard |

**Plans:** Rooms will move to a premium plan later. The app does not mention plans or premium anywhere yet.

## Accuracy targets

No sensor is perfect, so the app shows its expected error. A feature ships only when it meets its target on a real track, checked against a transponder, survey-grade GPS or finish-line video.

| Measure | Pocket phone, simulated today | Pocket phone, real target | With 25 Hz GPS, simulated today | With 25 Hz GPS, real target |
|---|---|---|---|---|
| Average position error | 0.6 m | under 1 m | 0.2 m | under 0.3 m |
| Average lap time error | 0.024 s | under 0.05 s | 0.002 s | under 0.01 s |

Live timing on a virtual phone, 10 simulated sessions of 7 laps: every lap found; the spoken lap time is 15–43 ms off on average per session with a pocket phone, and 2–5 ms off with 25 Hz GPS. Turn calls: 592 of 592 made; the words end on average 1.47 s before the corner (target 1.6 s), spread ±0.1–0.2 s, never less than 0.65 s.

The simulated results are optimistic: the map is exact, and GPS noise and body movement are assumed values. There are no bumps, kerbs, rain or other karts.

## Every sensor and its job

| Sensor | Job | Status |
|---|---|---|
| Accelerometer (IMU/MEMS) | Braking, acceleration, cornering force; fills the gaps between GPS points | In the engine |
| Gyroscope (IMU/MEMS) | The phone's 3D rotation, corner shape, slides | In the engine |
| GPS position and Doppler speed | Stops drift; exact line crossing times | In the engine |
| Barometer | Height; low weight, because airflow disturbs it | In the engine; no gain in simulation |
| External 10–25 Hz GPS (Bluetooth) | Best accuracy upgrade | In the app: receivers that send NMEA over Bluetooth serial; not yet tried with real hardware |
| Raw dual-frequency GPS (L1 + L5) | Correct GPS shift after the session using a base station | Recorded; correction is research and hard from a pocket |
| Magnetometer | Direction check; metal and motors disturb it | Recorded; used only if real data shows a gain |
| UWB beacon at the finish line | Very precise line crossing on phones with UWB | Not started: needs beacon hardware |
| Second phone on the steering wheel | One calibration session to improve steering | Not started: needs a real calibration recording to design against |
| GPS time | Lines up every racer's recording | In the file format; the shared replay uses it |
| GoPro (GPS 10–18 Hz, motion 200 Hz, GPS time, video) | Lap-time check from finish-line frames; video with data on top; extra sensors when fixed to the kart; steering seen on video | Not started |

## The algorithms

| Part | Method |
|---|---|
| Inertial navigation (INS) | Combines 200 Hz motion data into position, speed and 3D rotation. Any pocket, any way up |
| Whole-session solver | Uses all sensors together, past and future, to find the most likely path. Also solves sensor bias, GPS shift and GPS delay |
| Bad data | Bad GPS points lose influence; sensor gaps are bridged |
| Track map | Edges pull gently and let go when the evidence says "off track" |
| Track import | KML, GPX, GeoJSON, CSV or a track file: two named edges, a centre line with a width, or a polygon with a direction; checked for gaps, crossings and impossible widths |
| Expected error | Calculated for every position and shown in the replay |
| Steering | From side force and speed; calibration later |
| Throttle, brake | Forward force compared with the kart's own limits that day |
| Live lap timer | GPS spots the line crossing; the engine then refines that lap with every sensor before the time is spoken |
| Turn calls | Corners from the map. The live position is corrected for the GPS shift and delay the engine finds after each lap, and the time to each corner comes from this driver's own speed on earlier laps |
| Coaching | Fixed rules and calculated numbers. Claude (Opus 5.5) may reword them into sentences; its text is used only if every number in it appears in the facts |
| Several racers | One GPS clock lines up every recording in the shared replay; order and gaps from distance round the lap |

## Technology

| Part | Choice |
|---|---|
| Accuracy engine (solver, laps, controls, corners, import) | **Rust**: one engine for the phone and the server |
| Android app, recording, live timing | **Kotlin**, Jetpack Compose |
| Server and APIs | **Kotlin** (Ktor), PostgreSQL, all in Docker; the Rust engine runs inside it |
| 3D replay | **Three.js**, the same page on the web and inside the app (WebView), with MP4 export. Chosen over Filament: one codebase for app and web, already proven with real data, and much faster to make realistic |
| Weather for the replay | Open-Meteo (free, no key): temperature, cloud, rain, wind at the track and time of the session; sun position computed |
| Accuracy test bench | Python |

## Built to scale

- Each phone does its own live processing; the server processes each uploaded recording once.
- Solving time grows in step with session length: 0.55 s for a 5-minute session on a Mac.
- Server jobs keep no state, so more machines can be added behind a queue.
- Load test: 60 riders in 6 sessions sending live timing every second, with 12 screens watching, for 30 s: 2,154 requests, 0 errors, median 7 ms, 95% under 36 ms.
- Recordings are saved in one-second chunks with error checks. A crash or damaged part loses only that part.

## Stages

Stages 1 to 4 are built, apart from the items that need hardware or real track data. Every accuracy number so far comes from simulation or a virtual phone; the real-track proof in Stage 2 decides go or no-go.

Latest test build: `release/axiom-1.0.apk`. Server: `server/` (`docker compose up -d --build`, port 8090). Test accounts: `server/seed/test-accounts.md`.

### Stage 1: Accuracy engine

- [x] Simulator and test bench with known true answers
- [x] Production Rust engine: solver, laps, sectors, control estimates, turn calls, coaching
- [x] Crash-safe recording format
- [x] Tests: GPS loss, sensor loss, damaged and cut files, start while driving, long sessions
- [x] 3D replay with video export

### Stage 2: Android recorder and real-track proof

- [x] Background recording of every sensor, with automatic start and stop (virtual phone only)
- [x] Track survey tool: walk both edges, the app makes the map (simulated walks only)
- [x] Lap times, sectors and coaching tips for each recording
- [x] First real track: Aruani Grid (Sarjapura Road), surveyed from action-camera video and phone GPS (see survey/)
- [x] Aruani Grid ships inside the app, so practice there works with no server and no walk round (android/BUILDING.md)
- [x] Corner by corner: entry, slowest and exit speed, braking point and peak, trail braking, coasting, throttle point, peak grip, time lost to the best lap
- [x] Kerb strikes from sharp vertical jolts, placed on the corner and marked apex or track-out
- [x] Ideal line (minimum curvature inside the measured edges) and a lap-time model fitted to the driver's best lap: target lap, and where the time is; shown in the replay (Line) and the coach
- [ ] Check these against a session filmed and phone-recorded at the same time (tuned so far on recordings rebuilt from the video)
- [x] Live lap timer in the pocket, refined by the engine and spoken through a headset (virtual phone only)
- [ ] Sensor check for each phone, and a comparison of chest, sleeve and trouser pockets
- [ ] Real kart sessions compared with a transponder, survey-grade GPS or GoPro finish-line frames
- [ ] GoPro as a cheap timing check: the video frame where the kart crosses the finish line gives each lap to about ±10 ms at 60 fps
- [ ] Tune the engine on real data; test raw dual-frequency GPS

**Go or no-go:** the real targets above must be met before public release.

### Stage 3: Full Android app

- [x] Axiom design, logo and theme; welcome, sign-in and both homes
- [x] Track library, and the live timer inside sessions
- [x] Track import: Google Earth (KML), GPX, GeoJSON, CSV or a track file, checked and turned into a track map
- [x] Spoken turn calls through a helmet speaker (virtual phone only; detail levels and Indian languages still to come)
- [x] 3D replay of the whole session in the app, with MP4 export to Movies/Axiom
- [x] External GPS receiver over Bluetooth (NMEA); not yet tried with a real receiver
- [x] Session history, results with podium, lap chart, sectors and coaching
- [ ] Steering calibration with a second phone on the wheel
- [ ] GoPro import: read its GPS and motion data from the original MP4, line the video up with the session to within one frame, and draw speed, laps, delta, turn calls and the track map over it
- [ ] Steering angle measured from GoPro video, to calibrate the steering estimate

### Stage 4: Accounts and multi-racer

- [x] Accounts with two roles (track owner, individual); sign-in kept on the phone
- [x] Sessions with QR code and join code; owners add riders by email; start and end
- [x] Live board, about one second behind
- [x] Recordings uploaded and processed by the engine on the server; results, leaderboards and each track's previous races
- [x] Combined 3D replay of all racers, with the session's real weather and sun
- [x] Rooms for friends, with a room leaderboard (premium later)
- [x] Coaching worded by Claude when an API key is set; fixed rules otherwise
- [ ] UWB finish beacon experiment

### Stage 5: Release

- [x] Load test of race rooms (60 riders, see above)
- [x] Server safeguards: sign-in lockout after repeated wrong passwords, refuses to start in production with the development secret or test accounts, upload limits
- [x] Code formatted with standard tools (rustfmt, ktfmt, Prettier); 20 engine, 7 server and 33 app tests
- [ ] Privacy, security and battery tests on at least 10 phone models
- [ ] Release signing, a privacy policy, and hosting the server with HTTPS
- [ ] Play Store beta, then public release

## Project rules

- Estimated values are never shown as measured.
- The driver never touches or watches the phone while driving.
- Original code only: nothing copied from LapTrophy (code, brand, track data or servers).

## Main risks

| Risk | Response |
|---|---|
| Body movement or vibration spoils motion data | Compare pockets in Stage 2; recommend a tight, zipped chest pocket |
| The body blocks GPS | Chest or sleeve pocket; support an external receiver |
| The track map is metres out of place | Import or survey, checked against several sessions; the engine allows for a map shift |
| Tyre slip makes steering wrong | Calibration session; show confidence |
| Phones differ in sensor quality | Check at first launch; tell the driver what that phone can do |
| Coaching text invents numbers | Text used only if every number matches the engine's facts; rules otherwise |
