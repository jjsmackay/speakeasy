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

**Periodic unique work `sync-periodic`, 1 hour, 15-minute flex.** Enqueued with `ExistingPeriodicWorkPolicy.UPDATE`, so a changed network constraint applies without resetting the schedule. One hour balances battery against the cost of a missed notification. The device result may argue for less.

**Arming points: `Application.onCreate` and settings save.** `Application.onCreate` calls `SyncScheduler.armAtStart()`, which enqueues `sync-on-audio` with `KEEP`. The start may be WorkManager waking the process to run that very trigger, and `REPLACE` there would cancel it while still `ENQUEUED`, leaving the recording for the hourly run. Settings save calls `armAfterSettingsSaved()`, which re-arms `sync-on-audio` with `REPLACE` so a changed network constraint applies, unless it is `RUNNING`; that run re-arms itself with the new constraint as it ends. Both enqueue `sync-periodic` with `UPDATE`. A reboot is covered by WorkManager's reschedule receiver (`RECEIVE_BOOT_COMPLETED`, merged in by the library and kept in `recording-upload`). The content-trigger job is re-registered by WorkManager on boot, so it needs no boot receiver of its own.

**Readiness check inside the engine, not in the scheduler.** The engine already returns early when not ready. Add "last run stopped on auth, and settings saved since" to that check using a `settingsSavedAt` timestamp against the run table. Triggers stay armed while not ready, because disarming and re-arming on every state change is more code and more ways to end up disarmed.

**Trigger enum extended.** `MANUAL` and `SETTLE` (and `RETRY`) exist from `recording-upload`; add `NEW_AUDIO` and `PERIODIC`, with strings for Home.

## Risks / Trade-offs

- [Content-trigger notifications don't arrive for Recorder copies, or arrive late] → The periodic run still uploads within about an hour. The `mediastore-check` result tells us in advance.
- [OEM or Doze delays both triggers] → Pixel is stock Android; WorkManager's maintenance windows apply. Acceptable for an MVP.
- [A trigger is left disarmed by a crash between run and re-arm] → The re-arm is in `finally`, and `Application.onCreate` arms it at the next start if nothing is armed.

## Migration Plan

None. Existing installs arm triggers on the next app start after updating.
