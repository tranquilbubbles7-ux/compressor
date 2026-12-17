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

- Android emulator: SDK at `C:\Users\RaamC\Android\Sdk`, AVD `ctest` (Android 15), driven with
  `platform-tools\adb.exe` (screenshots with `adb exec-out screencap -p`).
- Keep it out of the way: always start it hidden with `emulator\emulator.exe -avd ctest -no-window`, and shut it
  down when done testing (`adb emu kill`) so it doesn't need closing by hand.
- The emulator has the release-signed app installed, so install `app-release.apk` (a debug APK fails with a signature
  mismatch). Build it with `.\gradlew.bat assembleRelease -Pemulator`: releases only include the phone's processor type
  (arm64) to keep the text reading model small, so a plain release build can't read text on the x86_64 emulator.
- `examples/` holds the user's own screenshots for testing. It is git-ignored; never commit it.
- In Git Bash, set `MSYS_NO_PATHCONV=1` before adb commands with device paths like `/sdcard/...`.
- To test quickly: chain each step's taps, waits and checks in one `adb shell '...'` call. Check text with
  `uiautomator dump` + grep (toybox grep: no `\|` alternation), read scan progress from `dumpsys notification`, and
  only take screenshots for visual checks, scaled down.
- Test data on the emulator: ~6,000 photos in `Pictures/gen*` and ~2,400 in `Pictures/Screenshots`, so scans take
  about as long as on a big phone library.
- Keep turns short: run the one test that settles a question first, before building fixes for guesses, and keep
  emulator waits tight. Ask before starting long investigations.
- `uiautomator dump` fails while something animates (a playing GIF or video): check those screens with screenshots.
  Builds older than the latest release show an update banner that moves the main screen's buttons down.
