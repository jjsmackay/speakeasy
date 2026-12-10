# Tasks

## 1. Dependencies and manifest

- [x] 1.1 Add Room (runtime, ktx, compiler via KSP), the KSP plugin, navigation-compose and work-testing to `gradle/libs.versions.toml` at current stable versions, and wire them plus WorkManager into `app/build.gradle.kts`; verify `./gradlew assembleDebug` builds
- [x] 1.2 Remove `FOREGROUND_SERVICE` and WorkManager's `SystemForegroundService` from the merged manifest with `tools:node="remove"`; verify by reading the merged debug manifest and listing its permissions in the PR
- [x] 1.3 Reword the permissions rule in `CLAUDE.md` and `CONTRIBUTING.md` as the design says, naming the merged normal permissions; verify both files say the same

## 2. Engine

- [x] 2.1 Define `RecordingSource`, `SyncStore` and `Uploader` interfaces and the `SyncEngine` with candidate filtering, handled-key skip, 20-second settle, SHA-256 dedupe and per-response handling; verify with JVM tests using fakes, one per scenario in `specs/recording-upload/spec.md` from "Candidate recordings" through "Run-stopping failures"
- [x] 2.2 Add the process-wide `Mutex` around `run`; verify with a JVM test that two concurrent `run` calls never upload the same candidate twice

## 3. Android adapters

- [x] 3.1 Implement `RecordingSource` on MediaStore, reusing the `mediastore-check` query with pending rows excluded and the `.m4a` filter, and streaming hashes from the content URI; verify with a Robolectric test against a shadowed content provider, or a JVM test of the filter if the shadow can't do it
- [ ] 3.2 Implement `SyncStore` on Room (`recording` and `run` tables, hash index); verify DAO behaviour with Robolectric in-memory database tests
- [ ] 3.3 Add `upload()` to `SpeakrClient` with the multipart fields from the spec and the error mapping; verify with MockWebServer tests for the exact form fields (tag set and unset, folder set and unset), 202, 200 replay, 400, 413, 401, 403, 429 with `Retry-After`, 507, 500 and a dropped connection, and that no error result carries the raw body

## 4. Work scheduling

- [ ] 4.1 Add `SyncWorker` with the result mapping, the `sync` unique work with `KEEP`, the expedited "Sync now" request, the 30-second `sync-settle` follow-up, the `Retry-After` follow-up, and the network constraint from settings; verify with work-testing under Robolectric for each stop reason and both network settings
- [ ] 4.2 Add the backlog choice and `backlogCutoff` to `SettingsStore`, a skip worker that records current candidates as SKIPPED with hashes, and omit `file_last_modified` for candidates added at or before the cutoff; verify with JVM engine tests that nothing uploads before a choice, that backlog uploads lack `file_last_modified` and later ones carry it, and a worker test for skip

## 5. Home screen

- [ ] 5.1 Add navigation (Home, Settings, Diagnostics), move the permission gate to Home, and remove the temporary Settings button from the diagnostic screen; verify `./gradlew assembleDebug` builds and the diagnostic screen still opens
- [ ] 5.2 Build Home and its ViewModel: connection state, backlog choice card, last run with trigger and outcome, 50 recent recordings with states, "Sync now" with running state, retry on rejected rows; all strings in `strings.xml`; verify ViewModel tests with fake stores for each state in `specs/sync-status/spec.md`, then `./gradlew lint testDebugUnitTest assembleDebug`
- [ ] 5.3 Grep the diff for any log, string template or UI text that could include the token or a raw response body, and confirm none does; verify by recording the grep and its empty result in the PR description

## Workflow follow-up

- On the Pixel 8 Pro against his Speakr: choose skip, make a recording, press Sync now, and confirm it arrives once with the tag and folder; then turn the server off, record again, and confirm the run stops and retries.
- Archive the change after the device check.
