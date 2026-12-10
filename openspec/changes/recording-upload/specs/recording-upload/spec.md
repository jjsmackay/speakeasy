# Spec Delta

## Purpose

Defines how Speakeasy decides which Pixel Recorder copies to send to Speakr, what each upload carries, and how it reacts to each answer, so every recording arrives once and nothing is lost to a transient failure.

## ADDED Requirements

### Requirement: Candidate recordings
A sync run SHALL consider only audio items in the media index whose relative path starts with `Recordings/`, whose display name ends in `.m4a` (any case), and which are not pending.

#### Scenario: Recorder copy
- **WHEN** `Recordings/Meeting notes.m4a` is indexed and not pending
- **THEN** the run considers it

#### Scenario: Other audio
- **WHEN** `Music/song.m4a` or `Recordings/clip.wav` is indexed
- **THEN** the run ignores it

### Requirement: Handled files are skipped
The app SHALL remember every recording it has handled by relative path, display name, size and modified time, and a run SHALL skip a recording whose four values match a handled one.

#### Scenario: Already uploaded
- **GIVEN** `Recordings/a.m4a` was uploaded with size 1000 and modified time T
- **WHEN** a run finds it unchanged
- **THEN** it is not hashed or uploaded again

#### Scenario: File changed
- **WHEN** a handled file's size or modified time changes
- **THEN** the run treats it as a new candidate

### Requirement: Settle before upload
A run SHALL NOT hash or upload a recording modified less than 20 seconds before the run looks at it, and SHALL arrange another run soon enough to pick it up once it settles.

#### Scenario: Still being written
- **WHEN** a run finds a candidate modified 5 seconds ago
- **THEN** it skips it this run, and another run is scheduled about 30 seconds later

### Requirement: Content dedupe
The app SHALL compute the SHA-256 of each candidate's bytes, and SHALL record the candidate as handled without uploading when that hash matches a recording already uploaded or skipped.

#### Scenario: Same audio, new name
- **GIVEN** a recording with hash H was uploaded
- **WHEN** a run finds a renamed copy whose hash is H
- **THEN** it is recorded as a duplicate and not uploaded

### Requirement: Upload request
The app SHALL upload each new candidate to `POST {url}/api/v1/recordings/upload` as multipart with: `file` (the recording, `audio/mp4`, its display name), `idempotency_key=pixel-recorder-<sha256 hex>`, `file_last_modified` (modified time in ms), `notes="Pixel Recorder: <display name>"`, `tag_ids[0]` and `folder_id` only when set, and no `title` or `meeting_date`.

#### Scenario: Tag set, folder not
- **GIVEN** settings hold tag 7 and no folder
- **WHEN** `Recordings/Standup.m4a` with hash H and modified time 1765400000 s is uploaded
- **THEN** the request carries `tag_ids[0]=7`, `idempotency_key=pixel-recorder-H`, `file_last_modified=1765400000000`, `notes=Pixel Recorder: Standup.m4a`, and no `folder_id`, `title` or `meeting_date`

### Requirement: Backlog date
When uploading recordings that were already present at the first-run choice, the app SHALL omit `file_last_modified`, because Pixel Recorder's bulk copies carry the copy time rather than the recording time; Speakr then dates them from the file itself.

#### Scenario: Backlog upload
- **GIVEN** the user chose to upload existing recordings, and `Recordings/18 Jan at 12_55.m4a` was present at that choice
- **WHEN** it is uploaded
- **THEN** the request carries no `file_last_modified`

#### Scenario: New recording after the choice
- **WHEN** a recording made after the choice is uploaded
- **THEN** the request carries `file_last_modified` as usual

### Requirement: Accepted uploads
The app SHALL treat any 2xx answer that carries a recording ID as success, including 202, 201, and 200 with `idempotent_replay: true`: it records the recording as handled, with its hash and the Speakr recording ID. A 2xx without an ID SHALL be treated as a server error and retried; the idempotency key stops a second copy.

#### Scenario: Replay after a lost answer
- **WHEN** the server answers 200 with `idempotent_replay: true` and ID 123
- **THEN** the recording is recorded as uploaded with ID 123

#### Scenario: Created
- **WHEN** the server answers 201 with ID 127
- **THEN** the recording is recorded as uploaded with ID 127

### Requirement: Rejected files
On 400, 413, or any other 4xx not named under "Run-stopping failures" (such as 409 or 422), the app SHALL mark that recording as rejected with Speakr's error code, or `http_<status>` when the answer has none, SHALL NOT retry it automatically, and SHALL carry on with the other candidates.

#### Scenario: Damaged file
- **WHEN** the server answers 400 with code `audio_decode_failed`
- **THEN** the recording is marked rejected with that code, and the run moves on to the next candidate

#### Scenario: Other client error
- **WHEN** the server answers 422 with no error code
- **THEN** the recording is marked rejected with `http_422`, and the run moves on to the next candidate

### Requirement: Run-stopping failures
On 401, 403, 404, 405, 429, 507, any 5xx, or a network failure, the app SHALL stop the run without marking the current recording as handled, and SHALL retry later: after `Retry-After` for 429, with backoff for 507, 5xx and network failures, and not until settings are saved again for 401, 403, 404 and 405. When it stops for 401, 403, 404 or 405 it SHALL also cancel any sync already queued.

#### Scenario: Server down
- **WHEN** the upload fails to connect
- **THEN** the recording stays unhandled, the run stops, and a retry is scheduled with backoff

#### Scenario: Rate limited
- **WHEN** the server answers 429 with `Retry-After: 120`
- **THEN** the run stops and the next attempt is no sooner than 120 seconds later

#### Scenario: Token revoked
- **WHEN** the server answers 401
- **THEN** the run stops, the status says the token was rejected, queued syncs are cancelled, and no automatic retry happens until settings are saved again

#### Scenario: Wrong server URL
- **WHEN** the server answers 404 or 405 to the upload
- **THEN** the run stops, the status says the server URL is wrong, queued syncs are cancelled, and no automatic retry happens until settings are saved again

#### Scenario: Speakr storage full
- **WHEN** the server answers 507
- **THEN** the run stops, the status says Speakr's storage quota is full, and a retry is scheduled with backoff

### Requirement: Unreadable files
When a recording can't be opened or read while it is hashed or sent, or its length changes during the upload, the app SHALL leave it unhandled, SHALL NOT treat this as a server failure, and SHALL carry on with the next candidate.

#### Scenario: Deleted mid-upload
- **WHEN** `Recordings/a.m4a` is deleted after it was hashed and before its upload finishes
- **THEN** it stays unhandled, the run does not stop as unreachable, and the next candidate is uploaded

### Requirement: Every run is recorded
Every run SHALL be recorded with its finish time, its counts so far and, if it ended early, a stop reason, however it ends. An unexpected failure on the phone SHALL stop the run as failed and be retried with backoff; a run cancelled by the system SHALL be recorded as interrupted.

#### Scenario: Unexpected failure
- **WHEN** something on the phone throws during a run after one recording was uploaded
- **THEN** the run is recorded as finished, failed, with one upload, and a retry is scheduled with backoff

### Requirement: One run at a time
The app SHALL never run two syncs at once; a sync requested while one is running SHALL wait for it or be dropped, never run alongside it. A retry of a rejected recording, or the choice to upload existing recordings, SHALL never be dropped: it gets a run after the current one.

#### Scenario: Double trigger
- **WHEN** "Sync now" is pressed while a sync is running
- **THEN** no second upload of the same recording starts

#### Scenario: Retry during a sync
- **WHEN** the user retries a rejected recording while a sync is queued or running
- **THEN** another run starts after that one finishes

### Requirement: First-run backlog choice
Until the user chooses, the app SHALL NOT upload anything. Once the connection is ready it SHALL offer two choices about the recordings already present: upload them, or skip them, which records each as handled, with its hash, without uploading.

#### Scenario: Skip existing
- **GIVEN** three recordings are under `Recordings/` and no choice has been made
- **WHEN** the user chooses to skip them
- **THEN** all three are recorded as skipped and none is uploaded, and a recording made afterwards is uploaded

#### Scenario: Upload existing
- **WHEN** the user chooses to upload them
- **THEN** a sync runs and uploads all three

### Requirement: Network preference respected
Syncs SHALL run only on an unmetered network when the Wi-Fi-only setting is on, and on any connected network when it is off.

#### Scenario: Wi-Fi only on mobile data
- **GIVEN** Wi-Fi-only is on and the phone is on mobile data
- **WHEN** a sync is requested
- **THEN** it waits until an unmetered network is available

### Requirement: Read-only towards recordings
The app SHALL NOT delete, move, rename or modify any recording.

#### Scenario: After upload
- **WHEN** a recording is uploaded
- **THEN** the file in `Recordings/` is unchanged
