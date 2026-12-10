# Design

## Context

`mediastore-check` leaves a MediaStore query for `Recordings/` and the observer; `speakr-settings` leaves `SettingsStore`, `TokenCipher` and `SpeakrClient`. The rules being ported are in CLAUDE.md ("Upload rules ported from the Termux prototype"). The device result from `mediastore-check` must be in CLAUDE.md before this is built. If the copies are not indexed, this design does not hold.

## Goals / Non-Goals

**Goals:**
- An engine with no Android types in its logic, so the rules are tested on the JVM with fakes.
- Behaviour identical to the prototype where the prototype had a rule, and an explicit rule where it didn't (rejected files, token errors, quota).

**Non-Goals:**
- Automatic triggers (`background-sync`).
- Resumable uploads. A large file that fails restarts from the beginning.

## Decisions

**Engine split into ports.** `SyncEngine.run(trigger)` depends on three interfaces: `RecordingSource` (lists candidates, opens a stream), `SyncStore` (handled state, hashes, run history) and `Uploader` (the client's `upload()`). Android-backed implementations wrap MediaStore, Room and OkHttp. The engine's rules are then plain-Kotlin unit tests, which is where nearly all the spec scenarios get checked.

**Handled-state key: relative path, display name, size, modified time.** MediaStore gives no full path without legacy storage, and relative path plus display name identifies the file the same way the prototype's path did. `_ID` is not used. It changes if the index is rebuilt, which would re-hash everything (harmless thanks to the dedupe, but slow).

**Room for state.** Table `recording` (key columns, `hash`, `state` enum: UPLOADED, DUPLICATE, SKIPPED, REJECTED; `speakr_id`, `error_code`, `updated_at`) with an index on `hash`. Table `run` (start, finish, trigger, outcome, counts, stop reason). The prototype used flat files; a database gives the status screen its list and survives concurrent reads. Unhandled candidates aren't stored, because "not yet uploaded" is simply anything the source lists that the store doesn't hold. Waiting files are reported from the run.

**Streaming hash and upload from the content URI.** Hash with `MessageDigest` over `ContentResolver.openInputStream`. Upload with an OkHttp `RequestBody` that writes from a fresh stream, so the file is never copied into app storage. Content type is `audio/mp4` and the filename is the display name.

**Error mapping in one place.** The client returns `Accepted(id, replay)` for any 2xx with an ID, `AuthFailed` for 401 and 403, `WrongUrl` for 404 and 405, `RateLimited(retryAfter)` for 429, `Rejected(code)` for any other 4xx (Speakr's `code`, or `http_<status>`), `QuotaFull` for 507, `Transient(reason)` for 5xx, a 2xx without an ID and IO, and `SourceUnreadable` when the recording itself can't be read mid-upload. The engine maps these to per-file states or a run stop reason. The raw body is never shown; only the parsed `code` is.

**WorkManager runs every sync.** `SyncWorker` calls the engine and maps a stop reason to `Result.retry()` (exponential backoff from 1 minute) for transient and quota stops. For a rate limit it returns success and enqueues a follow-up delayed by `Retry-After`; for an auth failure it returns failure. All sync work uses one unique name, `sync`, with `ExistingWorkPolicy.KEEP`, and the engine holds a process-wide `Mutex` as a second guard. "Sync now" enqueues expedited work (falling back to non-expedited when out of quota). Expedited work on API 31+ runs as an expedited job and needs no foreground service. When a run leaves files waiting to settle, the worker enqueues unique work `sync-settle` with a 30-second delay and `REPLACE`. Network constraint: `UNMETERED` if Wi-Fi-only is on, otherwise `CONNECTED`.

**Permissions: what WorkManager merges in.** WorkManager's manifest adds `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK`, `ACCESS_NETWORK_STATE` and `FOREGROUND_SERVICE`, plus `SystemForegroundService`. These are normal install-time permissions the user never sees, and WorkManager needs the first three for constraints and for rescheduling after a reboot. Remove `FOREGROUND_SERVICE` and `SystemForegroundService` with `tools:node="remove"`, which keeps the "no foreground service" rule literally true. Reword the permissions rule in CLAUDE.md and CONTRIBUTING.md to "requests no runtime permission but `READ_MEDIA_AUDIO`; declares no permission of its own but `INTERNET`" and list the merged ones. Jono agreed this on 2026-12-10.

**First-run choice stored in DataStore.** A `backlogChoice` key (unset, UPLOAD, SKIP) sits next to the other settings. Skip enqueues a one-off worker that records each current candidate as SKIPPED with its hash. Clearing Speakr settings does not clear the choice or the history, so re-pointing at a fresh server does not re-upload old recordings. That's a known edge, noted on the settings screen.

**Backlog marked by a cutoff, not per file.** When the user chooses "upload existing", store `backlogCutoff` (the time of the choice, in seconds) in DataStore. A candidate whose `DATE_ADDED` is at or before the cutoff is backlog and is uploaded without `file_last_modified`. On the Pixel, every bulk-copied file carries the copy time as both `DATE_ADDED` and `DATE_MODIFIED` (see CLAUDE.md), so the modified time would date every old recording to the copy day.

**Navigation-compose for Home, Settings and Diagnostics.** The permission gate moves from the diagnostic screen to Home. Home reads Room through Flows in a ViewModel, plus WorkManager's `getWorkInfosForUniqueWorkFlow("sync")` for the running state.

## Risks / Trade-offs

- [WorkManager stops a worker after 10 minutes] → A long recording on a slow link could be cut off and restarted each time. The idempotency key stops duplicates on the server. If it shows up on the device, a follow-up can raise the timeout through `setForeground`, but that needs a foreground service, which the rules forbid, so it would be a rule change.
- [Re-hashing every candidate on each run is slow with a big backlog] → Handled files are skipped before hashing, so only new files get hashed.
- [Rejected files pile up unseen] → They are listed on Home with a retry.
- [Merged permissions read as breaking the rule] → Handled above, and needs Jono's agreement.

## Migration Plan

None. The first run after install asks the backlog question.
