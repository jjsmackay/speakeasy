# Tasks

## 1. Permission

- [x] 1.1 Add `READ_MEDIA_AUDIO` to `AndroidManifest.xml` and no other permission; verify with `./gradlew lint` and by reading the merged manifest under `app/build/intermediates/merged_manifests/debug/`
- [x] 1.2 Add a permission gate composable: request on first open, denied state with "Ask again" and "Open settings" buttons, re-check on resume; verify `./gradlew assembleDebug` builds and the strings live in `strings.xml`

## 2. Query and observer

- [x] 2.1 Add a `RecordingRow` data class and a mapping from cursor values to display fields (null owner gives "unknown", seconds since epoch to local time to the second); verify with JUnit tests in `app/src/test/`
- [x] 2.2 Add `RecordingsMonitor` with the `RELATIVE_PATH LIKE 'Recordings/%'` query on `VOLUME_EXTERNAL`, `MATCH_INCLUDE` for pending rows, sorted `DATE_ADDED DESC`, run on `Dispatchers.IO`; verify `./gradlew assembleDebug` builds
- [ ] 2.3 Add the `ContentObserver` on `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` with descendants, logging time, URI and insert/update/delete flags into a list capped at 50, and a 500 ms debounced re-query; verify the cap and newest-first order with a JUnit test on the event buffer

## 3. Screen

- [ ] 3.1 Replace the placeholder in `MainActivity` with the diagnostic screen: permission gate, then the listing (or the "no recordings under `Recordings/`" message), then the event log; start and stop the monitor with `LifecycleStartEffect`; verify `./gradlew lint testDebugUnitTest assembleDebug` passes

## Workflow follow-up

- Jono installs the CI debug APK on his Pixel 8 Pro, grants the permission, makes a test recording with the screen visible (split screen helps), and reports what the listing and log show.
- Record the result in `CLAUDE.md` under "Facts the design rests on", replacing the "Unverified" line with what was observed, on which device and Recorder version.
- If MediaStore does not index the copies, stop and revisit the plan before `recording-upload` and `background-sync` are built.
- Archive the change once the device result is recorded.
