# Proposal

## Why

Nothing can be uploaded until the app knows where the user's Speakr is, holds a token for it, and knows which tag and folder new recordings belong in. This change gives the app that configuration and checks it against the server, so the upload change can assume a working connection.

## What Changes

- Adds a settings screen: server URL, API token, tag, folder and a Wi-Fi-only switch.
- The token is encrypted with a key held in the Android Keystore, is never shown again after it is saved, and is only ever sent in the `Authorization: Bearer` header.
- A connection check calls `GET /api/v1/tokens/current` and reports whether the server answers, whether the token is valid, and whether it carries the `upload` and `read` scopes (or full access).
- Tag and folder are picked from dropdowns filled from `GET /api/v1/tags` and `GET /api/v1/folders`, each with a "None" option.
- Adds the `INTERNET` permission.
- Adds a Speakr API client and JSON parsing, which the upload change reuses.

Out of scope: uploading, background work, the first-run backlog choice and the home screen. The settings screen is reachable from the current screen through a temporary entry point; `recording-upload` gives it its place on the home screen.

## Capabilities

### New Capabilities
- `speakr-settings`: what the user configures to connect to their Speakr instance, how it is stored, and how it is checked.

### Modified Capabilities

None.

## Impact

- Manifest: adds `INTERNET`.
- New dependencies: kotlinx-serialization-json (with its Gradle plugin) and Robolectric for JVM tests that need Android classes. OkHttp, MockWebServer and DataStore are already in the version catalogue.
- New Kotlin packages for settings storage, token encryption, the Speakr client and the settings screen.
- No Speakr server changes. Needs a token created with `upload` and `read` scopes.
