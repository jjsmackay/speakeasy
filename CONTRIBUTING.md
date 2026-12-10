# Contributing

Issues and pull requests are welcome. For anything bigger than a fix, open an issue first so we can agree on the shape before you write code.

## Setup

You need JDK 21 and the Android SDK (Android Studio installs both). Then:

```sh
./gradlew assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Install it with `adb install -r` or sideload it.

## Before you open a pull request

```sh
./gradlew lint testDebugUnitTest assembleDebug
openspec validate --all
```

CI runs the Gradle checks, plus gitleaks, and keeps the debug APK as an artifact for 14 days. Both checks must pass before anything merges to `main`.

Dependabot opens one grouped PR per ecosystem a month. Patch and minor updates merge themselves once CI passes; a major update waits for review.

If you changed how Speakeasy finds or uploads recordings, also test it on a real device against a Speakr instance, and say in the PR which device, Android version and Recorder version you used.

## Commits and pull requests

Commit subjects and PR titles follow [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/): `type(scope): summary`, lowercase, imperative, about 72 characters, no full stop. Types: `feat`, `fix`, `docs`, `test`, `refactor`, `perf`, `build`, `ci`, `chore`. Add `!` after the type for a breaking change, such as `feat!: drop Android 13 support`.

Pull requests are squash-merged, and the PR title becomes the commit on `main`. Write the title as that commit. Put the why in the PR body, and keep it short: what changed, what you checked, anything a reviewer must know before merging.

## Planning changes

This repo specifies behaviour with [OpenSpec](https://github.com/Fission-AI/OpenSpec). The current contract is in `openspec/specs/`. Put a change that adds or alters behaviour in `openspec/changes/<name>/`, with a proposal, spec deltas and tasks, and archive it into `openspec/specs/` once it lands. A bug fix that doesn't change the contract doesn't need one.

## Rules

- Permissions: Speakeasy requests no runtime permission but `READ_MEDIA_AUDIO`; declares no permission of its own but `INTERNET`. Libraries merge in only install-time ones the user never sees: WorkManager's `WAKE_LOCK`, `ACCESS_NETWORK_STATE` and `RECEIVE_BOOT_COMPLETED`, and androidx.core's app-private `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. No foreground service: the manifest removes WorkManager's `FOREGROUND_SERVICE` and `SystemForegroundService`. Adding a permission needs a reason in the PR.
- No analytics, crash reporting or other calls to anything except the user's own Speakr.
- Never log, display or export the Speakr token. Store it encrypted with the Android Keystore, and send it only in the `Authorization` header.
- Treat Speakr being unreachable as "try again later", not as an error to show the user every time.
- Never delete or modify a recording. Speakeasy only reads.

## Secrets and private detail

No tokens, private hostnames, IP addresses or real people's names anywhere in the repo, including tests and screenshots. Use `speakr.example.com` and made-up names.
