# Speakeasy

Android app (Kotlin, Jetpack Compose) that uploads new Pixel Recorder recordings to a self-hosted Speakr instance. Package `io.github.jjsmackay.speakeasy`, minSdk 33. Versions live in `gradle/libs.versions.toml`.

## Rules

- Follow `CONTRIBUTING.md`: Conventional Commits, squash-merge, OpenSpec for behaviour changes.
- Permissions: Speakeasy requests no runtime permission but `READ_MEDIA_AUDIO`; declares no permission of its own but `INTERNET`. Libraries merge in only install-time ones the user never sees: WorkManager's `WAKE_LOCK`, `ACCESS_NETWORK_STATE` and `RECEIVE_BOOT_COMPLETED`, and androidx.core's app-private `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. No foreground service: the manifest removes WorkManager's `FOREGROUND_SERVICE` and `SystemForegroundService`.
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
- Checked on a Pixel 8 Pro on 2026-12-10 (`mediastore-check` build): a new Recorder copy is indexed in `MediaStore.Audio` (`content://media/external/audio/media/<id>`, `Recordings/`, `audio/mp4`, not pending) within seconds of stopping. The audio collection observer gets one insert, then two updates in the same second. `OWNER_PACKAGE_NAME` reads as null for Recorder's rows. Copies of older recordings all carry the date they were bulk-copied as `DATE_ADDED`, so don't use it as the recording date. One recording seen, so "every recording, promptly" is likely but not proven; the periodic fallback covers misses.

## Speakr upload API

`POST {url}/api/v1/recordings/upload`, multipart, scope `upload`, `Authorization: Bearer <token>`. Fields: `file` (required), `title`, `meeting_date` (ISO), `file_last_modified` (epoch ms), `notes`, `folder_id`, `tag_ids[0..]`, `idempotency_key` (1-100 chars; a repeat within 24 h returns 200 with `idempotent_replay: true`), `language`, `min_speakers`, `max_speakers`, `hotwords`. Errors: 400 `empty_file` / `audio_decode_failed` / `invalid_meeting_date`, 429 rate limit, 507 quota exceeded. Upstream docs: `docs/user-guide/api-reference.md` in murtaza-nasir/speakr.

Upload rules ported from the Termux prototype: skip files already seen by path, size and mtime; wait for a file to stop changing; dedupe on SHA-256; `idempotency_key=pixel-recorder-<sha256>`; `file_last_modified` = mtime in ms; `notes="Pixel Recorder: <filename>"`; no title, so Speakr generates one; on failure don't mark it seen.
