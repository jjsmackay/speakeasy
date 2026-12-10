# Spec Delta

## Purpose

Defines the connection settings Speakeasy needs to upload to the user's own Speakr instance: server, token, tag, folder and network preference, and how the app stores and checks them.

## ADDED Requirements

### Requirement: Server URL
The app SHALL accept a Speakr base URL using `https`, store it without a trailing slash, and refuse to save a URL that is not `https` or cannot be parsed.

#### Scenario: Valid URL
- **WHEN** the user enters `https://speakr.example.com/` and saves
- **THEN** the URL is stored as `https://speakr.example.com`

#### Scenario: Plain HTTP refused
- **WHEN** the user enters `http://speakr.example.com`
- **THEN** the app refuses to save it and says the URL must start with `https://`

### Requirement: Token storage
The app SHALL store the API token only in encrypted form, with the key held in the Android Keystore, and SHALL NOT write the plaintext token to logs, preferences, backups or any screen.

#### Scenario: Token saved
- **WHEN** the user enters a token and saves
- **THEN** only ciphertext is written to app storage, and the field afterwards shows that a token is set without showing any of its characters

#### Scenario: Replacing the token
- **GIVEN** a token is already saved
- **WHEN** the user enters a new token and saves
- **THEN** the new token replaces the old one

#### Scenario: Key lost
- **WHEN** the stored ciphertext cannot be decrypted, for example after the Keystore key is removed
- **THEN** the app treats the token as not set and asks the user to enter it again

### Requirement: Token use
The app SHALL send the token only in an `Authorization: Bearer` header, and only to the configured server URL. When the user saves a URL whose scheme, host or port differs from the stored one, the app SHALL remove the stored token unless a new token is entered in the same save.

#### Scenario: Request to Speakr
- **WHEN** the app makes any request to Speakr
- **THEN** the token is in the `Authorization` header and nowhere in the URL or body

#### Scenario: Host changed
- **GIVEN** a token is saved for `https://speakr.example.com`
- **WHEN** the user saves `https://other.example.com` without entering a new token
- **THEN** the stored token is removed, no request carries it to the new server, and the screen says the token must be entered again

#### Scenario: Host changed with a new token
- **GIVEN** a token is saved for `https://speakr.example.com`
- **WHEN** the user saves `https://other.example.com` and enters a new token in the same save
- **THEN** the new token is stored and the connection check uses it

#### Scenario: Path changed on the same server
- **GIVEN** a token is saved for `https://speakr.example.com`
- **WHEN** the user saves `https://speakr.example.com/speakr`
- **THEN** the stored token is kept

### Requirement: Connection check
The app SHALL check the saved URL and token with `GET /api/v1/tokens/current` when the user asks and after saving, and SHALL report one of: connected with the needed scopes, missing scopes (naming them), token rejected, or server unreachable.

#### Scenario: Token with upload and read
- **WHEN** the server answers 200 with scopes including `upload` and `read`, or `full`
- **THEN** the app reports the connection as ready

#### Scenario: Missing scope
- **WHEN** the server answers 200 and the scopes lack `upload` or `read`
- **THEN** the app names the missing scopes and does not report the connection as ready

#### Scenario: Token rejected
- **WHEN** the server answers 401
- **THEN** the app says the token was rejected

#### Scenario: Server unreachable
- **WHEN** the request fails to connect, times out or gets a TLS error
- **THEN** the app says the server could not be reached, with the reason in plain words

### Requirement: Tag selection
Once the connection is ready, the app SHALL offer a dropdown of the tags from `GET /api/v1/tags`, by name, plus "None", and SHALL store the chosen tag's ID.

#### Scenario: Pick a tag
- **WHEN** the user picks the tag "Voice notes"
- **THEN** its ID is stored and shown as "Voice notes" next time the screen opens

#### Scenario: Saved tag no longer exists
- **WHEN** the stored tag ID is not in the list the server returns
- **THEN** the app shows the tag as missing and asks the user to pick again, without clearing it until they do

### Requirement: Folder selection
Once the connection is ready, the app SHALL offer a dropdown of the folders from `GET /api/v1/folders`, by name, plus "None", and SHALL store the chosen folder's ID.

#### Scenario: Folders turned off on the server
- **WHEN** the server returns an empty folder list
- **THEN** the dropdown offers only "None" and says no folders are available on this server

#### Scenario: Pick a folder
- **WHEN** the user picks the folder "Client calls"
- **THEN** its ID is stored and shown as "Client calls" next time the screen opens

### Requirement: Network preference
The app SHALL store a Wi-Fi-only switch, off by default, that later work reads to decide which networks uploads may use.

#### Scenario: Default
- **WHEN** settings are first saved
- **THEN** the Wi-Fi-only switch is off

#### Scenario: Turned on
- **WHEN** the user turns the switch on
- **THEN** the setting is stored and kept across app restarts

### Requirement: Settings reset
The app SHALL let the user clear all Speakr settings, which removes the stored URL, token ciphertext, tag, folder and switch.

#### Scenario: Clear settings
- **WHEN** the user clears settings and confirms
- **THEN** the screen returns to its unconfigured state and no token ciphertext remains in app storage
