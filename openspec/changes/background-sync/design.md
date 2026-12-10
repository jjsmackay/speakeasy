# Design

## Context

`recording-upload` provides `SyncWorker`, the `sync` unique work with `KEEP`, the settle and `Retry-After` follow-ups, the network constraint from settings, and a `run` table with a trigger column. The `mediastore-check` device result says whether, and how fast, audio change notifications arrive for Recorder copies. Read it in CLAUDE.md before building: if notifications arrive late or not at all, the periodic interval matters more and may need to shrink.

## Goals / Non-Goals

**Goals:**
- Hands-off upload with no foreground service and no permission beyond what `recording-upload` settled.
- One `SyncScheduler` that owns all trigger wiring, so nothing else enqueues background work by name.

**Non-Goals:**
- Sub-minute latency. Within about a minute of indexing is enough.
- Battery tuning beyond what WorkManager does.

## Decisions

**Content-URI trigger as unique one-time work `sync-on-audio`.** Constraints: `addContentUriTrigger(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true)`, `setTriggerContentUpdateDelay(5 s)`, `setTriggerContentMaxDelay(60 s)`, plus the network constraint. The update delay collapses bursts; the max delay caps latency. A content-trigger job fires once, so the worker re-arms it in a `finally` block on every exit path, with `REPLACE`, before returning its result. It then runs the engine under the same Mutex rather than enqueueing `sync`. That keeps the trigger reason accurate, and the Mutex still stops overlap.

**Transient trouble in a new-audio run retries under `sync-backoff`.** The re-arm replaces `sync-on-audio` by name, so the trigger's own run can't return `Result.retry()`: the replace would cancel the retry. On a stop that would retry (unreachable, server error, full quota, a failure on the phone, or an interrupted run) the worker instead enqueues a one-time `SyncWorker` under `sync-backoff` (`KEEP`, 1-minute initial delay, exponential backoff, network constraint, not tagged as a trigger) and returns success. That run records trigger `BACKOFF`, an automatic retry, which Home shows as "started by an automatic retry", apart from `RETRY`, the user retrying a rejected recording. `BACKOFF` is automatic, so it is held like the triggers, and an `AUTH_FAILED` or `WRONG_URL` stop cancels it with the other follow-ups.

**Periodic unique work `sync-periodic`, 1 hour, 15-minute flex.** Enqueued with `ExistingPeriodicWorkPolicy.UPDATE`, so a changed network constraint applies without resetting the schedule. One hour balances battery against the cost of a missed notification. The device result may argue for less.

**Arming points: `Application.onCreate` and settings save.** `Application.onCreate` calls `SyncScheduler.armAtStart()`, which enqueues `sync-on-audio` with `KEEP`. The start may be WorkManager waking the process to run that very trigger, and `REPLACE` there would cancel it while still `ENQUEUED`, leaving the recording for the hourly run. Settings save calls `armAfterSettingsSaved()`, which re-arms `sync-on-audio` with `REPLACE` so a changed network constraint applies, unless it is `RUNNING`; that run re-arms itself with the new constraint as it ends. Both enqueue `sync-periodic` with `UPDATE`. A reboot is covered by WorkManager's reschedule receiver (`RECEIVE_BOOT_COMPLETED`, merged in by the library and kept in `recording-upload`). The content-trigger job is re-registered by WorkManager on boot, so it needs no boot receiver of its own.

**Readiness check inside the engine, not in the scheduler.** The engine already stops early, recording `NOT_CONFIGURED` or `NO_BACKLOG_CHOICE`, when Speakr is not set up or the backlog choice is not made. For automatic triggers (`NEW_AUDIO`, `PERIODIC`, `SETTLE`, `RATE_LIMIT`, `BACKOFF`) it also holds the run, doing nothing and recording no run, in two cases:

- `READ_MEDIA_AUDIO` is not granted, checked through an `AudioAccess` port so the engine stays free of Android types. Without it MediaStore lists none of Recorder's copies, so a run would record an empty result. Home shows the audio-access screen instead.
- The last finished run stopped on `AUTH_FAILED` or `WRONG_URL`, and `SettingsStore.savedAtMillis()` is null or older than that run. Only `setUrl` and `setToken` write that timestamp, so only saving the server URL or token lifts the hold; Wi-Fi-only, tag and folder changes don't. Not recording held runs keeps the stop on Home and the hold in place.

Runs the user starts (`MANUAL`, `BACKLOG`, `RETRY`) are never held; one that gets past the stop replaces it as the last run, which ends the hold. On an `AUTH_FAILED` or `WRONG_URL` stop the worker also cancels queued follow-ups, though not the triggers. Triggers stay armed while not ready, because disarming and re-arming on every state change is more code and more ways to end up disarmed.

**Trigger enum extended.** `MANUAL`, `BACKLOG`, `RETRY`, `SETTLE` and `RATE_LIMIT` exist from `recording-upload`; add `NEW_AUDIO`, `PERIODIC` and `BACKOFF`, with strings for Home. The spec's "retry" covers both `RETRY` and `BACKOFF`.

## Risks / Trade-offs

- [Content-trigger notifications don't arrive for Recorder copies, or arrive late] → The periodic run still uploads within about an hour. The `mediastore-check` result tells us in advance.
- [OEM or Doze delays both triggers] → Pixel is stock Android; WorkManager's maintenance windows apply. Acceptable for an MVP.
- [A trigger is left disarmed by a crash between run and re-arm] → The re-arm is in `finally`, and `Application.onCreate` arms it at the next start if nothing is armed.

## Migration Plan

None. Existing installs arm triggers on the next app start after updating.
