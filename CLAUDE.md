# Compressor

Android app (Kotlin, Jetpack Compose) that compresses photos and videos and finds duplicates. See README.md.

## Testing and pushing

- Changes that can only be tested on the phone: push them without asking for confirmation first. The phone gets
  updates from GitHub releases, so pushing means publishing a release: `.\release.ps1 -Notes "What changed"`
  (bumps the version, builds the signed APK, commits, pushes, and creates the GitHub release).
- Before releasing, make sure it builds: `.\gradlew.bat assembleRelease`.
