# LapTrophy 2.12.4: how it works, and how to beat it

Source: `LapTrophy.apk`, versionCode 61, SHA-256 `b6afb7e3…8cd2f8`.
Method: static decompilation of the app's own classes (5,940 methods), plus a replay and a simulation. The app was never run and its servers were never contacted.

Labels: **Observed** = read in the code. **Tested** = I reproduced it. **Inferred** = likely, not proven.

## 1. What it is

A GPS lap timer for cars, bikes and karts. Native Kotlin with classic Android Views, Google Maps, OkHttp, AdMob ads and a Google Play subscription. Android 6+ (SDK 23), targets SDK 35.

| Area | What the app has |
|---|---|
| Record | Lap and 3-sector timing, live delta, voice announcements, lean angle, map |
| Review | Lap table, laps on a map, optimal lap, lean view, progress over time |
| Tracks | Nearby/search, create your own, events, videos, weather, rankings |
| Social | Live streaming to other users, session sharing |
| Money | Ads for free users, subscription for premium features |

## 2. How a lap is timed (Observed)

1. `LocationTrackingService` asks the phone's GPS for updates every 500 ms and 0.2 m. The three sessions bundled in the app all run at about **1 fix per second**.
2. A fix is kept if accuracy is 50 m or better and speed is not negative. Starting with accuracy worse than 10 m shows a warning.
3. Each pair of fixes forms a segment. If it crosses the finish line, the app checks that travel is within 90° of the right direction.
4. Crossing time = previous fix time + (distance to line / distance between fixes) x interval. This assumes constant speed between fixes. The result is rounded to 0.01 s.
5. A lap under 8 s or 20 m is ignored.
6. Sector 1 and 2 lines work the same way. Optimal lap = best S1 + best S2 + best S3.

**Live delta:** the best lap is the reference. The app searches 10 segments either side of the last match and scores each: 50% distance off line, 30% distance travelled, 20% heading. It then averages the last three results with weights 0.2 / 0.3 / 0.5.

**Lean angle:** `asin(sideways gravity / 9.81)`, whole degrees. It uses the gravity sensor, or the raw accelerometer if there is none.

**Storage:** each session is a CSV trace (time, lat, lon, accuracy, speed, lean).

**Server:** JSON posted to a PHP-style endpoint, with a separate WebSocket for live positions.

## 3. Weaknesses

| # | Problem | Status | Effect |
|---|---|---|---|
| 1 | Live delta averages the *reference time* instead of the *delta*, so it lags | **Tested** | Shows **+0.70 s** for an identical lap at 1 Hz, about +0.07 s at 10 Hz |
| 2 | Only the phone's GPS is used. No external receiver, Bluetooth or USB code found | Observed | Largest limit on accuracy, see section 4 |
| 3 | The trace is written only when you press stop | Observed | A crash or a killed app loses the session |
| 4 | The location service does not restart after being killed (`START_NOT_STICKY`) | Observed | Recording ends silently |
| 5 | Lap times show 0.01 s with no error estimate | Observed | Suggests precision the GPS cannot deliver |
| 6 | Lean ignores cornering force | Inferred | In a steady corner, force lines up with the bike, so lean can read far too low. Worst on the accelerometer fallback |
| 7 | Delta matching treats degrees of latitude and longitude as equal lengths | Observed | Skews matching away from the equator |
| 8 | Matching only searches nearby segments | Inferred | Can lose its place after a GPS gap |
| 9 | If the finish and a sector line fall between the same two fixes, only the finish counts | Observed | Missing sector on short tracks |
| 10 | Requests are signed with a key shipped inside the app, and I saw no per-user login token | Observed | Weak protection for accounts and rankings, depending on server checks |
| 11 | Unencrypted HTTP is allowed, and live tracking uses a dynamic-DNS host | Observed | Fragile and less private |

## 4. What really improves accuracy (simulation)

Error in one lap time, in milliseconds, mean / 95th percentile:

| Situation | Phone 1 Hz, their method | Phone 1 Hz, better maths | 25 Hz receiver, better maths |
|---|---|---|---|
| Fast straight, 45 m/s | 27 / 70 | 26 / 64 | 6 / 16 |
| Kart, 18 m/s | 67 / 170 | 65 / 157 | 16 / 40 |
| Braking, 40 m/s | 32 / 80 | 29 / 70 | 7 / 17 |

Assumed noise: phone 1.0 m drift + 0.5 m jitter; receiver 0.25 m + 0.1 m. Real devices vary, so treat these as relative.

**Takeaway:** better maths alone gains about 3-10%. A 25 Hz external receiver is about **4x better**. Accuracy should be sold on hardware support and honest error bars.

## 5. Plan for a better app

### Phase 1: trustworthy core
- Timing engine as a pure Kotlin module, with no Android code, tested by replaying recorded sessions
- External GPS over Bluetooth LE (RaceBox and similar), phone GPS as fallback
- Position + speed crossing fit, monotonic clock, and a shown margin such as `1:42.31 ±0.05`
- Correct delta: match by distance along the track in metres, smooth the delta itself, recover after gaps
- Save every fix immediately, and resume after a crash

### Phase 2: help drivers get faster
- Unlimited sectors and automatic corner detection
- Speed, delta and G-force charts for any two laps, with time lost per corner
- Lean from gyroscope, speed and GPS turn rate combined
- Predicted lap time, plus a rolling best lap from many small segments
- Automatic track detection and pit stop detection

### Phase 3: stand out
- Video with data overlay
- OBD-II for RPM and throttle
- Coaching: "you brake 12 m earlier than your best lap at turn 4"
- Wear OS, and import/export (GPX, VBO, CSV)
- Rankings that separate phone from 25 Hz results and verify the uploaded trace

### Technology

| Part | LapTrophy | Suggested |
|---|---|---|
| UI | Views + Activities | Jetpack Compose |
| Logic | Inside screens | Kotlin Multiplatform engine, ready for iOS |
| Storage | CSV + preferences | Room, with an append-only trace per session |
| Matching | Nearby segment search | Local metre grid + distance along track |
| Position | Raw GPS fixes | Kalman filter live, smoother after the session |
| Maps | Google Maps | MapLibre with offline tracks |
| Server | Shared signing key | Per-user tokens, server-side checks |

## 6. Building it legally

Use this to understand ideas and behaviour, then write your own code. Don't reuse LapTrophy's code, name, logo, images, track database or servers unless you own it or have permission.

## 7. Not verified

- Behaviour on a real phone, or anything the server does
- Items marked Inferred, especially how far off lean angle is
- Real GPS rate on modern phones, since the bundled samples may be old
