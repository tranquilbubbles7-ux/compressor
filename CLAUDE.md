# Compressor

Android app (Kotlin, Jetpack Compose) that compresses photos and videos and finds duplicates. See README.md.

## Testing and pushing

- Changes that can only be tested on the phone: push them without asking for confirmation first. The phone gets
  updates from GitHub releases, so pushing means publishing a release: `.\release.ps1 -Notes "What changed"`
  (bumps the version, builds the signed APK, commits, pushes, and creates the GitHub release).
- Before releasing, make sure it builds: `.\gradlew.bat assembleRelease`.

## Writing in-app text

- Keep it concise and natural, like a person wrote it: "Scan starts after similar scan is finished", not long
  explanatory sentences.

## Emulator

- Android emulator: SDK at `C:\Users\RaamC\Android\Sdk`, AVD `ctest` (Android 15). Start it with
  `emulator\emulator.exe -avd ctest`, use `platform-tools\adb.exe`.
- The emulator has the release-signed app installed, so install `app-release.apk` (a debug APK fails with a signature
  mismatch).
- In Git Bash, set `MSYS_NO_PATHCONV=1` before adb commands with device paths like `/sdcard/...`.
