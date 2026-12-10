# Tasks

## 1. Dependencies and permission

- [x] 1.1 Add kotlinx-serialization (plugin and json), lifecycle-viewmodel-compose and Robolectric to `gradle/libs.versions.toml` at current stable versions, and wire DataStore, OkHttp and MockWebServer into `app/build.gradle.kts`; verify `./gradlew assembleDebug` builds
- [x] 1.2 Add `INTERNET` to the manifest, leaving `READ_MEDIA_AUDIO` as the only other permission; verify by reading the merged debug manifest

## 2. Storage

- [x] 2.1 Add a `TokenCipher` interface and an AES-256-GCM implementation backed by `AndroidKeyStore`; verify with a JVM test using a fake cipher that a decryption failure reads as "token not set"
- [x] 2.2 Add a `SettingsStore` on DataStore Preferences holding URL, token ciphertext and IV, tag ID, folder ID and Wi-Fi-only (default off), with a clear-all; verify with Robolectric tests for round-trip, default and clear-all, including that clear-all leaves no ciphertext
- [x] 2.3 Add URL validation (https only, parseable, trailing slash stripped, path kept); verify with JUnit tests covering `https://speakr.example.com/`, a path prefix, `http://` and garbage input
- [x] 2.4 Remove the stored token when a saved URL changes scheme, host or port, unless a new token comes in the same save, and say on screen that it must be entered again; verify with Robolectric tests for a new host, a new port and a new path on the same server

## 3. Speakr client

- [x] 3.1 Add `SpeakrClient` on OkHttp with a bearer-header interceptor and a sealed result type, and `tokenInfo()` against `/api/v1/tokens/current` with scope checking (`upload` and `read`, or `full`); verify with MockWebServer tests for ready, missing scopes, 401, connection failure, and that the token appears only in the `Authorization` header
- [x] 3.2 Add `tags()` and `folders()` parsing `{"tags": [...]}` and a bare folder array, tolerating unknown fields and an empty folder list; verify with MockWebServer tests using the response shapes from the Speakr API reference

## 4. Screen

- [x] 4.1 Add the settings screen and its ViewModel: URL field, masked token field showing only "set" or "not set", connection check with the four outcomes, tag and folder dropdowns with "None" and the missing-ID state, Wi-Fi-only switch, clear settings with confirmation; all strings in `strings.xml`; verify `./gradlew lint testDebugUnitTest assembleDebug` passes
- [x] 4.2 Add a temporary "Settings" button on the diagnostic screen that opens the settings screen; verify by building and checking the button exists in the composable tree
- [x] 4.3 Grep the diff for any `Log.`, `println` or string template that could include the token, and confirm none does; verify by recording the grep command and its empty result in the PR description

## Workflow follow-up

- Jono saves real settings on his Pixel 8 Pro against his Speakr and checks the connection, the tag and folder lists, and that the token survives an app restart.
- Archive the change after the device check.
