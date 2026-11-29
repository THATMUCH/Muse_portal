# Instructions for coding agents

This file is for coding agents and for people changing the code.
Human contribution rules are in [CONTRIBUTING.md](CONTRIBUTING.md).
Security reports go to [SECURITY.md](SECURITY.md).

Write issues, pull requests, commit messages and new comments in English.
User-facing strings in the app stay bilingual, as `tr("English", "French")`
(see CONTRIBUTING.md).

## Setup

From the README, a build needs:

- JDK 17 or later. On macOS the README uses Android Studio's JDK:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

- Android SDK 35.
- NDK 28.2.13676358 (`ndkVersion` in `app/build.gradle.kts`).
- CMake 3.22.1 (`externalNativeBuild.cmake.version` in `app/build.gradle.kts`).

Download and verify the wake word dependencies once:

```bash
./tools/prepare-wakeword.sh
```

`core/` is JDK 17 (`core/build.gradle.kts`). Continuous integration uses Temurin 17.

## Build and test

`core/` runs on the JVM without a device. CONTRIBUTING.md:

```bash
./gradlew :core:test
```

Check the Android app before opening a pull request. CONTRIBUTING.md:

```bash
./gradlew :app:assembleDebug :app:lintDebug
```

The README builds the release APK, signed with the local Android debug key and not
debuggable:

```bash
./gradlew :core:test :app:assembleRelease
```

## Repository layout

From the README:

- `core/` — pure Kotlin, tested on the JVM: BLE framing, pairing v5, Noise XX, the
  Muse session, chat, voice calls, video calls (SRTP, RTP, STUN, H.264) and device
  commands.
- `app/` — Android: kiosk activity, screens, microphone, camera, Bluetooth and
  services. `app/src/main/cpp` holds the SDK's "Hey Muse" detector.
- `tools/` — dependency download and token entry (`prepare-wakeword.sh`,
  `prepare-wake-phrase.sh`, `enter-token.sh`, `release.sh`).

`settings.gradle.kts` includes only `:core` and `:app`.

## Continuous integration

`.github/workflows/tests.yml` (workflow name `tests`) runs on a push to `main` and on
every pull request. The job `core` uses `ubuntu-latest`, Temurin 17 and Gradle, with
`contents: read`, and runs:

```bash
./gradlew --console=plain :core:test
```

That workflow does not assemble or lint the Android app. Those two commands stay the
local checks in CONTRIBUTING.md. A pull request needs the CI check green.

## Ground rules

Repeated from CONTRIBUTING.md. A change that breaks one of them will not be merged.

- **No secrets** in code, tests, fixtures or logs. No tokens, keys or passwords.
- **Only the hosts the Muse app sends** are used to reach Muse. Nothing configurable
  in production.
- **No shell or file access** for the Muse. Anything that sends a picture or controls
  a device needs an explicit choice on the screen, and is off by default.
- **Logs carry no content**: no message text, transcript, caption or address of a
  person.
- **Leave the Portal alone**: no system app removed or disabled, no bootloader unlock.
- New behaviour in `core/` comes with tests. Protocol code is checked against the
  SDK's vectors.

The README states the same device limit: the app never unlocks the bootloader and
never removes or disables a system app.

## Licences

The project is [Apache License 2.0](LICENSE). CONTRIBUTING.md says contributions are
released under that licence.

The limits below are a new project rule. They are written in CONTRIBUTING.md and were
not in the repository before that. They apply to code and dependencies added from now
on. They do not rewrite the notices for components already recorded.

- Do not add AGPL code.
- A new dependency must be MIT, Apache or BSD, and needs an entry in [NOTICE](NOTICE).
- A dual-licensed library is allowed when this project uses the MIT, Apache or BSD
  option.

JNA, already a dependency, is Apache 2.0 or LGPL 2.1 and is used here under Apache 2.0
([THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)). Components already listed in
[NOTICE](NOTICE) and THIRD_PARTY_NOTICES.md stay as recorded.

## Workflow

One issue, one branch, one pull request.

In the pull request body, put the closing keyword alone on its own line:

```
Closes #N
```

Replace `N` with the issue number. That line has no other text.

Keep the pull request to one topic. CONTRIBUTING.md asks for an issue first when the
change is large. Say what you tried on a real device, and what you could not try.
The pull request template asks for `:core:test`, `:app:assembleDebug :app:lintDebug`,
and that device note.

## Never

- Do not commit secrets or keystores. `.gitignore` ignores `*.keystore`, `*.jks`,
  `.env` and `*.token`. The signing key is `~/.android/debug.keystore`. The README
  says to back it up and never publish it.
- Do not change signing unless an issue explicitly asks for it
  ([#8](https://github.com/THATMUCH/Muse_portal/issues/8)). Today `app/build.gradle.kts`
  signs the release build with the debug signing config, so an update keeps pairing
  and settings. #8 plans a dedicated release key kept outside the repository.
- Do not disable or remove a system app, and do not unlock the bootloader.
