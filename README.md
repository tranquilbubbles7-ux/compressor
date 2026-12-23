# Compressor

Android app that batch-compresses photos (JPG, PNG, WebP, HEIC) and videos (MP4 and other common formats),
shows before/after comparisons with zoom, and tracks how much space you've saved.

## Install on your phone

Open this link on your phone (bookmark it). It always downloads the newest version:

**https://github.com/tranquilbubbles7-ux/compressor/releases/latest/download/Compressor.apk**

Open the downloaded file and tap Install (the first time, Android asks you to allow installs from your browser).
The app checks for new releases when it starts and shows a **Download** button when one is out;
installing it updates the app in place and keeps your saved total and settings.

## Using it

- **Images / Videos / GIFs** pick many items at once. The folder icon at the top opens the files view, which also lists your gallery apps. You can also *Share* photos/videos to Compressor from your gallery.
- Compressing goes on with the app in the background or the screen off, with a notification showing progress.
- Pull the main screen down to check for an update.
- **Compress** runs the batch. The **Saving** setting decides what happens next: choose per file
  (default, where you can also keep both), replace the original in place, or keep it and save a copy to `Pictures/Compressor` / `Movies/Compressor`.
- Videos are saved as MP4. Replacing a WebM (or other non-MP4) video puts an MP4 in its folder and moves it to the trash.
- Replacing keeps a file's type, except with **Auto**, where PNGs become WebP files that take their place.
- Replacing backs up the original first. If the app is stopped partway, it offers to restore the original at the next launch.
- **GIFs** can be saved as a smaller GIF, an animated **WebP** (much smaller, still loops) or an **MP4** (smallest,
  plays as a video). With Replace, a WebP or MP4 is saved in the GIF's folder with its date and the GIF goes to the trash.
- Tap a finished item to **compare**: Slider (drag the line) or Side by side. Pinch to zoom, drag to pan,
  double-tap to zoom in/out. Zoom stays synced between the two sides; tap to hide everything but the comparison.
  If a video's audio had to be converted, you hear the side that shows more; side by side, long-press one to hear it. Videos play in sync, with 0.5×/0.25× speed.
- Each item shows MB saved and % reduced; the top card shows the all-time total (persisted, resettable).
- **Find duplicates** (the copy icon at the top) lists exact copies and, in the **Similar** tab, the same photo or video saved in other sizes or
  qualities. Nothing is selected for you, *See in folder* shows what is around a file, and deleted files go to the trash.
- The **Lock screen** tab finds the lock screen screenshots some phones take by themselves when charging stops to
  protect the battery, by reading the "Charging stopped to protect battery" line on them. *Select all* ticks them all,
  and *See all* lets you untick any worth keeping before deleting.
  To have new ones deleted by themselves, turn on *Auto-delete* in the scan options (the gear icon). It needs
  "All files access", and moves each one to the trash seconds after it's taken.
- The **trash** icon at the top of the main screen shows the files Compressor moved to the trash, where you can
  restore them or delete them for good.
- If a compressed file ends up *larger* than the original it is not saved and not counted.

## Releasing an update

```
.\release.ps1 -Notes "What changed"
```
Bumps the version, builds a signed APK, pushes, and publishes a GitHub release with `Compressor.apk` attached.

**Back up `keystore/`** (git-ignored). Android only installs updates signed with the same key; if it is lost,
the app must be uninstalled and reinstalled to switch to a new key.

## Build

```
gradlew.bat assembleRelease
```
Output: `app/build/outputs/apk/release/app-release.apk`. The SDK lives in `tools/android-sdk` (see `local.properties`).
