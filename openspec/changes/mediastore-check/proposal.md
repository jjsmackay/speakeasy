# Proposal

## Why

The upload design rests on two unverified facts: that Pixel Recorder copies every new recording to `Recordings/` promptly, and that those copies are indexed in `MediaStore.Audio`. The WorkManager content-URI trigger only works if the second holds. Checking both on a real device now is cheaper than building the trigger and upload path on a guess.

## What Changes

- Replace the placeholder home screen with a diagnostic screen that asks for `READ_MEDIA_AUDIO`.
- Once granted, the screen lists every `MediaStore.Audio` row whose relative path starts with `Recordings/`: display name, size, MIME type, date added, date modified, relative path, pending flag and owner package.
- The screen registers a `ContentObserver` on the audio collection and re-queries when it fires, so a new recording appears without a manual refresh.
- The screen keeps an on-screen log of observer events with their time and URI, so the delay between stopping a recording and the app hearing about it can be read off the device.
- Adds `READ_MEDIA_AUDIO` to the manifest. `INTERNET` is not needed yet and is not added.

Out of scope: WorkManager, settings, network access and upload. Once the upload path exists, the sync status screen becomes the home screen and this one moves behind a Diagnostics entry, where it stays useful for checking the device.

## Capabilities

### New Capabilities
- `recording-discovery`: how the app finds Pixel Recorder copies on the device. This change adds the permission request and the diagnostic listing.

### Modified Capabilities

None.

## Impact

- `app/src/main/AndroidManifest.xml`: one permission.
- `MainActivity.kt` and new Kotlin files for the query, the observer and the screen.
- No new dependencies expected beyond what the scaffold has.
- Acceptance is manual: Jono installs the CI debug APK on his Pixel 8 Pro, makes a test recording, and reports what the screen shows. The answer goes into `CLAUDE.md` under "Facts the design rests on".
