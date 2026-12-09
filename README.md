# Speakeasy

An Android app that uploads new Pixel Recorder recordings to a self-hosted [Speakr](https://github.com/murtaza-nasir/speakr) instance, so they get transcribed and summarised without you touching them.

**Status:** early development. Nothing works yet.

## How it works

Pixel Recorder has no API. Since version 4.2 it has a setting, **Access recordings in other apps**, that copies each recording as an `.m4a` file into shared storage at `Recordings/`. Speakeasy watches for new audio there and uploads each file to Speakr's `/api/v1/recordings/upload` endpoint.

- Uploads run in the background with WorkManager, triggered when new audio appears, with a periodic check as a fallback. No foreground service.
- Each file is identified by its SHA-256 hash and sent with an idempotency key, so a renamed copy or a retried upload never creates a duplicate in Speakr.
- If Speakr is unreachable (for example, you're off your Tailscale network), the upload waits and tries again later.
- It needs two permissions: `READ_MEDIA_AUDIO` and `INTERNET`.

## Requirements

- Android 13 or later.
- Pixel Recorder with **Access recordings in other apps** turned on (Recorder settings).
- A Speakr instance and an API token with the `upload` scope.

## Install

There is no Play Store listing. Download the APK from the latest CI run or release, then sideload it.

## Licence

[GPL-3.0](LICENSE).

Speakeasy is not affiliated with Google or with Speakr. Pixel is a trademark of Google LLC.
