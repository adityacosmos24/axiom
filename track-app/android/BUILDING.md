# Building the Axiom app (APK)

You need a Mac or Linux machine; on Windows, use WSL. The build makes the Rust engine for phones, copies in the 3D replay, and builds the app.

## 1. Tools, once

| What | Version | How |
|---|---|---|
| JDK | 17 or newer (21 is fine) | e.g. `brew install openjdk@21`, or Android Studio's bundled JDK |
| Android SDK platform | 36 | Android Studio → SDK Manager, or `sdkmanager "platforms;android-36"` |
| Android build tools | 36.1.0 | `sdkmanager "build-tools;36.1.0"` |
| Android NDK | 28.2.13676358 | `sdkmanager "ndk;28.2.13676358"` |
| Rust | stable, through rustup | https://rustup.rs |
| Rust phone targets | | `rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android` |
| Node.js and npm | 18 or newer | for the replay's Three.js files |

Tell Gradle where the SDK is: set `ANDROID_HOME`, or write `sdk.dir=/path/to/Android/sdk` in `track-app/android/local.properties`.

## 2. Build

```sh
cd track-app/replay && npm ci            # Three.js and the MP4 encoder used by the replay
cd ../android
./gradlew assembleDebug -Paxiom.server=http://SERVER:8090
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. Share that file; the phone needs "install unknown apps" allowed for whatever opens it.

- `-Paxiom.server` is only the starting server address; it can be changed on the sign-in screen. Leave it out and the app points at `10.0.2.2:8090`, which only works on the Android emulator.
- A debug build allows plain `http://` to any address (so a phone can reach a test server on the same Wi-Fi) and shows the test accounts on the sign-in screen. A release build needs HTTPS and a signing key, which this project does not include yet.
- Optional checks: `./gradlew testDebugUnitTest` (runs on the computer), `./gradlew connectedDebugAndroidTest` (needs a phone or emulator).

## 3. At the track, with no server

"Practise on my own, without an account" on the first screen works entirely on the phone:

- **Aruani Grid comes with the app** (surveyed from video and GPS), so there is no need to walk the track first.
- Live lap timing and turn calls while driving.
- After the session: laps and sectors, where time was lost, the ideal line and target lap, and kerb hits, all worked out on the phone by the same engine the server uses.

Sessions with friends, the coach, rankings and the 3D replay need the server. Run it with Docker (`track-app/server`, `docker compose up -d --build`) on a computer the phone can reach, and enter that address on the sign-in screen.

## Troubleshooting

- `buildEngine` fails: check the NDK version folder exists at `$ANDROID_HOME/ndk/28.2.13676358`, and that `rustup target list --installed` shows the three targets.
- `replayAssets` copies nothing / the replay is blank: run `npm ci` in `track-app/replay` first.
