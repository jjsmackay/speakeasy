# Proposal

## Why

With discovery checked on the device and settings in place, the app still uploads nothing. This change ports the Termux prototype's upload rules into the app and gives it a home screen that shows what was sent, what's waiting and what failed. A "Sync now" button runs it on demand. `background-sync` then adds automatic triggers to the same engine.

## What Changes

- A sync engine that finds `.m4a` files under `Recordings/` through MediaStore and applies the prototype's rules. It skips files already handled by path, size and modified time, waits for a file to stop changing, dedupes on SHA-256 and uploads the rest to Speakr. Failures are not marked as handled.
- An upload call on the Speakr client: `idempotency_key=pixel-recorder-<sha256>`, `file_last_modified` in ms, `notes="Pixel Recorder: <filename>"`, no title, and the tag and folder from settings.
- Error handling by response: a rejected file stops being retried automatically; a token problem, a rate limit, full storage or an unreachable server pause the run and retry later.
- A first-run choice once the connection is ready: upload the recordings already on the phone, or skip them and only upload new ones.
- A home screen with connection state, the last run, recent recordings and their state, "Sync now", and a retry for individual failed files. Settings and the diagnostic screen move behind entries on it.
- WorkManager runs the sync, with network constraints from the Wi-Fi-only setting.

Out of scope: automatic triggers (`background-sync`), deleting or changing recordings, notifications.

## Capabilities

### New Capabilities
- `recording-upload`: which recordings get uploaded, when a file counts as handled, what is sent, and how each Speakr response is treated.
- `sync-status`: the home screen's report of sync state, and the user actions it offers.

### Modified Capabilities

None. The `speakr-settings` and `recording-discovery` requirements stay as they are; this change uses them.

## Impact

- New dependencies: WorkManager (already in the catalogue), Room with KSP, navigation-compose, work-testing.
- WorkManager's library manifest merges in normal permissions (`RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`) and a foreground service. See design.md for how that squares with the permissions rule.
- `MainActivity` gains navigation; the diagnostic screen's temporary Settings button goes.
- Depends on `mediastore-check` (the query) and `speakr-settings` (store and client) being merged first.
