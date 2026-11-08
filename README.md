# Instant Replay

Android app that keeps a rolling buffer of the last 1–15 minutes of your screen and lets you save a clip with one tap (floating button, notification, or in-app).

- Package: `com.deeper1deep.instantreplay` (never changes)
- Stack: Kotlin, Jetpack Compose, MediaProjection, MediaCodec, MediaMuxer, Foreground Service
- Target device: Samsung Galaxy A35 (Android 16), no root

## How it works
One VirtualDisplay feeds one hardware H.264 encoder for the whole session. Encoded frames are written into ~5 s MP4 segments that rotate on keyframes (optional device audio via AudioPlaybackCapture, AAC). Old segments are pruned by age and by a disk cap. **Save Replay** picks the newest segments covering the requested duration and remuxes them (no re-encode, A/V sync preserved) into `files/replays/` — the recorder is never touched, so recording continues. Saved clips live outside the buffer directory and are never pruned.

DRM / `FLAG_SECURE` apps appear black; this is not bypassed and the app says so.

## Build
CI (GitHub Actions) builds everything: `./gradlew testDebugUnitTest assembleRelease`.
Required repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, `UPDATES_REPO_TOKEN` (fine-grained PAT, Contents: read/write on `InstantReplay-Updates` only).

Run **Android Build → Run workflow** with `build` (artifact only) or `publish` (creates a release in `InstantReplay-Updates` and updates `release.json`). Publishing is skipped if tests, build or signature verification fail. CI version code = run number so every build is installable over the previous one.

## Signing
Create the keystore **once** (`scripts/generate-keystore.sh`), back it up, never commit it. A different key makes in-place updates impossible.

## Updates
The app reads `releases/latest` from `Deeper1deep/InstantReplay-Updates`, loads `release.json`, downloads the APK, checks SHA-256, package name, versionCode and signing certificate against the installed app, then opens the system installer (no silent install).
