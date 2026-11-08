# PROJECT_STATUS

**Goal:** Instant Replay Android app + signing + CI + in-app updates (repos: InstantReplay-Android private, InstantReplay-Updates public).

## Done (code written, NOT yet compiled)
Phases 1–9 source: Gradle, manifest, RollingEngine, ReplaySaver, RecorderService, OverlayService, Compose UI (Home/Library/Player/Settings/Storage/About), Updater, workflows, unit tests, keystore generated outside repo.

## Verified
- Keystore created (RSA 4096, alias instantreplay, 10000 days) and listed with keytool.
- Gradle wrapper generated.

## NOT verified
- Compilation, unit tests, lint, APK build, signing verification, on-device behaviour, update-over-update install.
  Reason: the session sandbox blocks Gradle/Maven/Google hosts, so nothing could be built locally. First CI run will reveal compile errors.

## Blocked on user
1. Add 5 GitHub secrets (see README).
2. Provide push access if the session push is denied.

## Next step
Push, run "Android Build" workflow, fix compile errors from the log, then test on the Galaxy A35.

## Must not change
applicationId com.deeper1deep.instantreplay; keystore instantreplay-release.jks / alias instantreplay.
