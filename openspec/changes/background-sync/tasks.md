# Tasks

## 1. Scheduler

- [x] 1.1 Add `SyncScheduler.armAtStart()` and `armAfterSettingsSaved()` enqueuing `sync-on-audio` (content-URI trigger on the audio collection with descendants, 5 s update delay, 60 s max delay; `KEEP` at start, `REPLACE` after a settings save) and `sync-periodic` (1 hour, 15-minute flex, `UPDATE`), both with the network constraint from settings; verify with work-testing under Robolectric that both are enqueued with the right constraints for each Wi-Fi-only value
- [x] 1.2 Add an `Application` subclass that calls `armAtStart()` on start, register it in the manifest, and call `armAfterSettingsSaved()` after settings are saved; verify with tests that saving settings re-arms with the new constraint and that app start keeps an armed trigger

## 2. Workers

- [x] 2.1 Add the content-triggered worker: run the engine with trigger `NEW_AUDIO` and re-arm `sync-on-audio` in `finally` on every exit path; verify with work-testing that it re-arms after success, a transient stop and a thrown exception
- [x] 2.2 Run the periodic worker through the engine with trigger `PERIODIC`; verify with a work-testing run that the recorded run carries `PERIODIC`

## 3. Readiness and status

- [x] 3.1 Extend the engine's readiness check so a run after an auth stop does nothing until settings are saved again; verify with JVM engine tests for each "Held until ready" scenario, including that no request reaches the fake uploader
- [x] 3.2 Add `NEW_AUDIO`, `PERIODIC` and `BACKOFF` to the trigger enum with Home strings; verify with a ViewModel test that the last-run line names each trigger, then `./gradlew lint testDebugUnitTest assembleDebug`

## Workflow follow-up

- On the Pixel 8 Pro with Speakeasy swiped away: make a recording and time its arrival in Speakr; turn on Wi-Fi-only, record on mobile data and confirm it waits for Wi-Fi; reboot without opening the app and confirm a new recording still uploads.
- Record the observed latency in CLAUDE.md next to the `mediastore-check` result.
- Archive the change after the device check.
