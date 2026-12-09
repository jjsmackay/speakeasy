# Design

## Context

The app is a blank Compose scaffold: one `MainActivity`, Material 3 with dynamic colour, no ViewModel or DI. Dependencies on hand are core-ktx, activity-compose, lifecycle-runtime-compose and the Compose BOM. See proposal.md for why this check comes first.

## Goals / Non-Goals

**Goals:**
- Answer, on a Pixel 8 Pro, whether Recorder's copies show up in `MediaStore.Audio`, how fast, and what the change notifications look like.
- Leave a query and observer that the WorkManager change can lift rather than rewrite.

**Non-Goals:**
- Polish. This screen is a diagnostic and will be replaced.
- Reading file contents, hashing or anything to do with upload.
- Instrumented tests. The real answer comes from the device.

## Decisions

**Query by `RELATIVE_PATH LIKE 'Recordings/%'` on `MediaStore.Audio.Media.getContentUri(VOLUME_EXTERNAL)`.** This matches the folder the CLAUDE.md fact names and covers every external volume. Sort by `DATE_ADDED DESC`. Alternative: filter by `OWNER_PACKAGE_NAME` for Recorder. Rejected because the owner is exactly what we don't know yet; we display it instead.

**Pass `QUERY_ARG_MATCH_PENDING = MATCH_INCLUDE` through a query `Bundle`.** Pending rows are hidden by default. If Recorder writes through a pending row, we want to see it appear, flip and finish. Android may still hide other apps' pending rows; if so, the log shows the gap between insert and visibility, which is still the answer we need.

**Observe `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` with descendants, using the `onChange(selfChange, uris, flags)` overload.** It is API 30+, so always present at minSdk 33. It gives the row URIs and the insert, update or delete flags, which tell us whether a new recording arrives as one insert or an insert followed by updates. The WorkManager content-URI trigger uses the same notification path, so what this screen sees is what the trigger would see. Log flags alongside the URI.

**Re-query on every notification, debounced by 500 ms.** A recording finishing can fire a burst of updates. The listing only needs the settled state; the log keeps every event.

**Plain state holder, no ViewModel.** A `RecordingsMonitor` class owns the query, the observer and the capped event list, exposing `StateFlow`s. The screen starts it in a `LifecycleStartEffect` and stops it on stop, so the observer only runs while visible. Adding `lifecycle-viewmodel-compose` for a throwaway screen isn't worth the dependency. The query and observer code in the monitor is what the WorkManager change reuses.

**Permission via `rememberLauncherForActivityResult(RequestPermission())`, re-checked on resume.** The user may grant it from system settings, so a resume re-reads `checkSelfPermission`. After a permanent denial the prompt no longer appears, so the denied state offers a button to the app's settings page.

**Show dates as local time to the second, from the seconds-since-epoch `DATE_ADDED` and `DATE_MODIFIED` columns.** Sizes stay in bytes; the exact number is what matters when comparing to the file later.

**Unit-test the pure parts only.** Row-to-display mapping (null owner gives "unknown", seconds to local time) and the 50-event cap are plain Kotlin and get JUnit tests. The cursor query and observer need a device.

## Risks / Trade-offs

- [Recorder copies the file but MediaStore never indexes it, or indexes it late] → That is a result, not a failure. The screen shows an empty list or a late insert, and the plan for the trigger changes before any code is built on it.
- [Pending rows from other apps stay hidden] → Logged as a timing gap. Not fixable without broader permissions, which the project rules out.
- [Notifications arrive only while the screen is visible] → Fine for this check. Background delivery is the WorkManager change's problem.
- [The screen replaces the placeholder home screen on main] → Acceptable: the app does nothing else yet, and the next change replaces it.

## Migration Plan

None. Ships as the next CI debug APK; nothing to roll back beyond reverting the commit.
