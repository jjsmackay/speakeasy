# Proposal

## Why

After `recording-upload`, recordings only leave the phone when the user presses "Sync now". The point of the app is that a new Recorder recording reaches Speakr without being asked. This change adds the triggers, which completes the MVP.

## What Changes

- A sync runs soon after the media index reports a change to audio, using WorkManager's content-URI trigger, re-armed after every run.
- A periodic sync every hour catches anything the trigger misses: a dropped notification, a recording made while the app was killed, or a retry the backoff gave up on.
- Both triggers are armed on app start, re-armed when settings are saved (so a changed Wi-Fi-only switch takes effect), and survive a reboot through WorkManager's own rescheduling.
- Neither runs until Speakr is set up, the permission is granted and the backlog choice is made.
- The home screen's last-run line names the new triggers.

## Capabilities

### New Capabilities
- `background-sync`: when Speakeasy syncs without being asked, and what stops it.

### Modified Capabilities

None. The `sync-status` last-run requirement already shows what started a run; this change adds trigger values, not a new requirement.

## Impact

- New worker wiring and a small scheduler class; an `Application` subclass to arm triggers at start.
- No new dependencies or permissions.
- Depends on `recording-upload` being merged, and on the `mediastore-check` device result showing that audio change notifications arrive for Recorder copies.
