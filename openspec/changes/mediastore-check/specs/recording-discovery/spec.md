# Spec Delta

## Purpose

Defines how Speakeasy finds the audio files Pixel Recorder copies to shared storage, so later upload work knows which recordings exist and when new ones arrive.

## ADDED Requirements

### Requirement: Audio permission request
The app SHALL ask for `READ_MEDIA_AUDIO` when it opens without that permission, and SHALL explain on screen that it cannot list recordings until the permission is granted. The app SHALL NOT request any other runtime permission.

#### Scenario: First launch
- **WHEN** the app opens and `READ_MEDIA_AUDIO` has not been granted
- **THEN** the system permission prompt for audio access is shown

#### Scenario: Permission denied
- **WHEN** the user denies the permission
- **THEN** the screen says recordings cannot be listed without it and offers a way to ask again or open the app's system settings

### Requirement: Recordings listing
With the permission granted, the app's diagnostic screen SHALL list every audio item the media index holds whose relative path starts with `Recordings/`, newest first, showing display name, size in bytes, MIME type, date added, date modified, relative path, pending flag and owner package (or "unknown" where the index gives none).

#### Scenario: Recordings present
- **GIVEN** the permission is granted and Pixel Recorder has copied recordings to `Recordings/`
- **WHEN** the diagnostic screen opens
- **THEN** each indexed recording is listed with all the fields above, newest first

#### Scenario: Nothing indexed
- **GIVEN** the permission is granted
- **WHEN** the media index holds no audio under `Recordings/`
- **THEN** the screen says no recordings were found under `Recordings/`, rather than showing a blank list

#### Scenario: Audio outside Recordings
- **WHEN** the media index holds audio in other folders, such as `Music/`
- **THEN** those items are not listed

### Requirement: Live refresh
While the diagnostic screen is visible, the app SHALL watch the audio media index for changes and re-run the listing when one is reported, without the user refreshing by hand.

#### Scenario: New recording while open
- **GIVEN** the diagnostic screen is open with the permission granted
- **WHEN** the media index reports a change to audio
- **THEN** the listing is re-run and a newly indexed recording appears without user action

### Requirement: Change event log
While the diagnostic screen is visible, the app SHALL show a log of media index change notifications, newest first, each with the device time to the second and the content URI reported. The log SHALL hold at least the last 50 events and need not survive the app closing.

#### Scenario: Timing a recording
- **WHEN** the user stops a recording in Pixel Recorder with the screen open in split screen or behind it
- **THEN** each notification the app receives is logged with its time and URI, so the delay can be read against the time the recording stopped
