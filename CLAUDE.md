# Speakeasy

Android app (Kotlin, Jetpack Compose) that uploads new Pixel Recorder recordings to a self-hosted Speakr instance. Package `io.github.jjsmackay.speakeasy`, minSdk 33. Versions live in `gradle/libs.versions.toml`.

## Rules

- Follow `CONTRIBUTING.md`: Conventional Commits, squash-merge, OpenSpec for behaviour changes.
- Permissions: `READ_MEDIA_AUDIO` and `INTERNET` only. No foreground service.
- Never log or display the Speakr token. Keystore-encrypted at rest, `Authorization: Bearer` header only.
- Test data and examples use `speakr.example.com` and made-up names.

## Commands

```sh
./gradlew lint testDebugUnitTest assembleDebug
openspec validate --all
```

Dev box: `JAVA_HOME=~/.local/opt/jdk-21`, SDK at `~/.local/opt/android-sdk` (in the ignored `local.properties`). Install SDK packages with `android --no-metrics sdk install <pkg>`; `sdkmanager` is deprecated.

## Facts the design rests on

- Pixel Recorder 4.2+ (Android 12+) has "Access recordings in other apps", on by default. It copies each recording as `.m4a` to `/storage/emulated/0/Recordings/`. Deleting in Recorder leaves the copy. No transcript or metadata is copied.
- Unverified: that every new recording is copied promptly, and that the copies are indexed in `MediaStore.Audio`. The WorkManager content-URI trigger depends on the second. Check on a device before building on it.

## Speakr upload API

`POST {url}/api/v1/recordings/upload`, multipart, scope `upload`, `Authorization: Bearer <token>`. Fields: `file` (required), `title`, `meeting_date` (ISO), `file_last_modified` (epoch ms), `notes`, `folder_id`, `tag_ids[0..]`, `idempotency_key` (1-100 chars; a repeat within 24 h returns 200 with `idempotent_replay: true`), `language`, `min_speakers`, `max_speakers`, `hotwords`. Errors: 400 `empty_file` / `audio_decode_failed` / `invalid_meeting_date`, 429 rate limit, 507 quota exceeded. Upstream docs: `docs/user-guide/api-reference.md` in murtaza-nasir/speakr.

Upload rules ported from the Termux prototype: skip files already seen by path, size and mtime; wait for a file to stop changing; dedupe on SHA-256; `idempotency_key=pixel-recorder-<sha256>`; `file_last_modified` = mtime in ms; `notes="Pixel Recorder: <filename>"`; no title, so Speakr generates one; on failure don't mark it seen.
