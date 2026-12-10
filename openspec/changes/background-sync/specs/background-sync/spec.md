# Spec Delta

## Purpose

Defines when Speakeasy syncs without the user asking, so a new Pixel Recorder recording reaches Speakr on its own, and the conditions that hold those syncs back.

## ADDED Requirements

### Requirement: Sync on new audio
When the media index reports a change to audio, the app SHALL request a sync within about a minute, under the usual rules and network preference, without the app being open.

#### Scenario: Recording made with the app closed
- **GIVEN** Speakr is set up, the permission is granted and the backlog choice is made
- **WHEN** the user finishes a recording in Pixel Recorder with Speakeasy not running
- **THEN** a sync is requested within about a minute of the copy being indexed, and the recording is uploaded once it has settled

#### Scenario: Burst of changes
- **WHEN** the index reports several changes within a few seconds
- **THEN** they lead to one sync request, not one per change

### Requirement: Trigger stays armed
The change-triggered sync SHALL be armed again after every run, whatever the run's outcome, so the next change is also caught.

#### Scenario: After a failed run
- **WHEN** a change-triggered run stops because the server is unreachable
- **THEN** the trigger is armed again for the next change, independently of the run's retry

### Requirement: Periodic fallback
The app SHALL request a sync roughly every hour under the usual rules and network preference, whether or not any change was reported.

#### Scenario: Missed notification
- **WHEN** a recording's change notification never arrives
- **THEN** the recording is uploaded by a periodic sync within about an hour, given a usable network

### Requirement: Armed at start and after settings change
The app SHALL arm both triggers when it starts, leaving a trigger that is already armed or running as it is. After settings are saved it SHALL re-arm both, replacing any armed trigger that is not running, so the current network preference applies.

#### Scenario: Wi-Fi-only turned on
- **WHEN** the user turns on Wi-Fi-only and saves
- **THEN** both triggers are re-armed and from then on run only on an unmetered network

#### Scenario: Started to run the trigger
- **GIVEN** the new-audio trigger is armed and the app is not running
- **WHEN** a recording is indexed and the system starts the app to run the trigger
- **THEN** the trigger's run goes ahead; starting the app does not cancel or replace it

#### Scenario: After a reboot
- **WHEN** the phone reboots and the app is not opened
- **THEN** both triggers are still armed

### Requirement: Held until ready
Triggered syncs SHALL do nothing and upload nothing while Speakr is not set up, the permission is not granted, the backlog choice is not made, or the last run stopped on a rejected token and settings have not been saved since.

#### Scenario: Not set up
- **WHEN** a trigger fires with no Speakr settings saved
- **THEN** no request is made to any server

#### Scenario: Rejected token
- **GIVEN** the last run stopped on 401
- **WHEN** a trigger fires before settings are saved again
- **THEN** no upload is attempted

### Requirement: Trigger named in status
Each run SHALL record what started it as manual, new audio, periodic, settle follow-up, or retry, and the home screen's last-run line SHALL show it.

#### Scenario: Periodic run
- **WHEN** the last run was started by the periodic fallback
- **THEN** the home screen shows it was a periodic run
