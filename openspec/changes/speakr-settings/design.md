# Design

## Context

After `mediastore-check` the app has one diagnostic screen and no network code. The version catalogue already pins WorkManager, DataStore, OkHttp and MockWebServer, unused so far. Speakr API details are in CLAUDE.md and upstream `docs/user-guide/api-reference.md`. Relevant points: `GET /api/v1/tokens/current` needs no scope and returns `scopes` (a scopeless token is reported as `["full"]`); `GET /api/v1/tags` returns `{"tags": [...]}`; `GET /api/v1/folders` returns a bare array, empty when folders are turned off.

## Goals / Non-Goals

**Goals:**
- A settings store and Speakr client that `recording-upload` uses as they are.
- A token that can't leak through logs, backups or the UI.

**Non-Goals:**
- Navigation polish. One temporary button on the diagnostic screen opens settings.
- Login flows, SSO token exchange or creating tokens from the app.

## Decisions

**DataStore Preferences for settings, with the token as AES-256-GCM ciphertext.** The key is generated in `AndroidKeyStore` under a fixed alias, with no user-authentication requirement so background work can decrypt it. The ciphertext and IV are stored base64-encoded in DataStore. Jetpack Security's `EncryptedSharedPreferences` is deprecated, so we don't use it. `allowBackup` is already false, and the data extraction rules exclude everything, so ciphertext never leaves the device.

**One `SpeakrClient` on OkHttp, created from the current settings.** It sets the bearer header in an interceptor and exposes `tokenInfo()`, `tags()` and `folders()` as suspend functions returning a sealed result: `Ok`, `Unauthorized`, `Forbidden(missingScopes)`, `Unreachable(reason)`, `HttpError(code, body code)`. `recording-upload` adds `upload()` to the same client. No OkHttp logging interceptor, so there is nothing that could print headers.

**kotlinx-serialization for JSON.** `org.json` is stubbed in JVM unit tests, and Moshi or Gson add reflection or codegen for no gain here. Parse with `ignoreUnknownKeys = true`, since Speakr adds fields freely.

**URL rule: `https` only, trailing slash stripped, path kept.** A Speakr behind a reverse-proxy path prefix still works. Android blocks cleartext by default at this targetSdk, and allowing it would mean a network security config exception for little gain.

**Settings screen state in a ViewModel.** Unlike the diagnostic screen, this one has async loads, a save action and error states that should survive rotation. Add `lifecycle-viewmodel-compose`.

**Tests: JVM only.** MockWebServer covers the client: each result type, the bearer header, the URL joining, the tags and folders shapes. Robolectric covers DataStore round-trips and the URL validator. The Keystore can't run under Robolectric, so the cipher sits behind a small interface with a fake in tests, and the real implementation is checked on the device.

## Risks / Trade-offs

- [Keystore key invalidated, for example by a device restore] → Decryption fails, and the spec treats that as "token not set" rather than a crash.
- [Speakr changes response shapes] → `ignoreUnknownKeys` and a test per endpoint shape; failures surface as `HttpError` in the check, not a crash.
- [A full-access token works, but over-grants] → The app accepts it. The settings screen suggests making a token with only `upload` and `read`.

## Migration Plan

None. A new install has no settings; nothing existing to migrate.
