# Spec Delta

## Purpose

Defines the home screen's report of what Speakeasy has done and what it is waiting on, and the actions the user can take from it, so the user can tell at a glance whether their recordings reached Speakr.

## ADDED Requirements

### Requirement: Home screen
The app SHALL open to a home screen that shows the permission state, the connection state (not set up, ready, or the problem), and entries to Settings and Diagnostics.

#### Scenario: Not set up
- **WHEN** the app opens with no Speakr settings saved
- **THEN** the home screen says Speakr is not set up and offers to open Settings

#### Scenario: Permission missing
- **WHEN** `READ_MEDIA_AUDIO` is not granted
- **THEN** the home screen asks for it before anything else

### Requirement: Last run
The home screen SHALL show the last sync run's finish time, its outcome (counts uploaded, duplicate, rejected, waiting) or the reason it stopped, and what started it.

#### Scenario: Run stopped by the server
- **WHEN** the last run stopped on 507
- **THEN** the home screen says Speakr's storage quota is full and when the run happened

#### Scenario: Started by hand
- **WHEN** the last run was started with "Sync now"
- **THEN** the home screen shows it was started manually

### Requirement: Recent recordings
The home screen SHALL list the 50 most recently seen recordings with their display name and state: uploaded (with the Speakr recording ID), duplicate, skipped, rejected (with the error code), waiting to settle, or not yet uploaded.

#### Scenario: Mixed states
- **WHEN** one recording was uploaded as ID 123 and one was rejected with `empty_file`
- **THEN** the list shows "Uploaded #123" for the first and "Rejected: empty_file" for the second

### Requirement: Sync now
The home screen SHALL offer "Sync now", which requests a sync under the same rules and network preference as any other run, and SHALL show while a sync is running.

#### Scenario: Manual sync
- **WHEN** the user presses "Sync now" with a ready connection
- **THEN** a sync is requested and the screen shows it running until it finishes

### Requirement: Retry a rejected recording
The home screen SHALL offer a retry on each rejected recording, which clears its rejected state so the next run considers it again.

#### Scenario: Retry
- **WHEN** the user retries a recording rejected with `audio_decode_failed`
- **THEN** its state becomes "not yet uploaded" and a sync is requested

### Requirement: Token never shown
No status text SHALL contain the Speakr token or any part of it, including in error messages built from server responses.

#### Scenario: Error echo
- **WHEN** the server's error body contains the token
- **THEN** the status shows the error code and a plain message, not the raw body
