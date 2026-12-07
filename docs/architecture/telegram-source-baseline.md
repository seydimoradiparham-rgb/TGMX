# Android source baseline and branding migration

## Source baseline

- Upstream: https://github.com/TelegramMessenger/Telegram-Android
- Pinned revision: `7606ec2c479e52973bb7f6bee76ce30dfa925370`
- Upstream commit message: `update to 13.4.4 (7407)`
- Source is tracked as a Git submodule at `vendor/telegram-android`.
- Do not silently advance the pin. Update it only with a reviewed upstream commit and a recorded migration note.

The Kuark APK reports VCS revision `6568b005ed9640c97fcdc196e406ffac69746120`; that SHA was not found in the checked official upstream repository. Therefore this baseline is the current upstream source reference, not a claim that Kuark was built from this exact commit.

## Product boundary

ZXERGRAM is the branded Android client project. The existing TGMX API/database remain the separate service backend. The Telegram Android source is the application/UI foundation; it must not be treated as already integrated with the TGMX API.

Before a release, Telegram-bound authentication, MTProto transport, data models, synchronization, media, push, bots, payments, and deep links must either be deliberately retained as Telegram-client functionality or replaced by tested TGMX-owned contracts. A branding-only change does not complete this migration.

## Branding changes applied in this branch

- Android launcher label: `ZXERGRAM`.
- Android application ID: `com.zxergram.app`.
- Existing Kotlin namespace remains `com.tgmx.app` for the current prototype source package; this is intentional until package migration is performed together with the source import.
- Gradle root project name and CI artifact label are changed to ZXERGRAM.

## Kuark packaging reference

The inspected Kuark 12.11.4 Beta APK is 78.28 MB decimal (74.63 MiB), with four ABIs, five DEX files, and about 35.78 MiB of compressed native libraries. See [the full archive report](../analysis/kuark-12.11.4-beta.md).

For ZXERGRAM, first produce a reproducible baseline build, then compare universal APK and ABI-specific/AAB outputs. Do not promise a 70–80 MB final size until the real release build has been measured.

## Required next implementation milestones

1. Build the pinned upstream project with its recursive submodules and documented Android SDK/NDK (CI attempts `:TMessagesProj_App:assembleAfatDebug`; the first attempt exposed an obsolete SDK tools package and the workflow now installs platform-tools only).
2. Create the ZXERGRAM application module and package identity in the upstream project without deleting upstream license notices.
3. Add repository Actions secrets `ZXERGRAM_API_ID` and `ZXERGRAM_API_HASH` from a developer-owned Telegram application at my.telegram.org. CI uses safe compile-only placeholders when they are absent; that build can open but cannot authenticate. Never commit API credentials, Firebase configuration, or signing secrets.
4. Implement a TGMX API adapter and secure session storage, with contract tests against the existing API. The Compose prototype already calls the independent TGMX API for auth, chats, messages, groups, Stars, Premium, and admin tools; it is not yet the Telegram-source-derived production client.
5. Migrate one vertical slice at a time: activation/login, profile, conversations, message history/send/edit/delete, reactions, read cursors, realtime reconnect, then media and push.
6. Keep the existing Compose prototype available until the upstream-based client passes functional tests.
7. Add ABI split/AAB release packaging and measure actual APK/AAB download sizes.
8. Complete GPL compliance, source publication, security, privacy, and release checks.

## Build status

The submodule pin and ZXERGRAM package/launcher branding are established in this branch. The current `apps/android` Compose prototype remains a separate working prototype and now includes group creation plus message edit/delete/reaction/read-cursor UI backed by the TGMX API. API TypeScript/build checks have passed on the feature branch. The Telegram-source job is still a separate baseline-build attempt; it has not yet been wired to the TGMX API, and no final independent Telegram-derived APK is claimed. Docker Compose staging files are provided under `infra/`, but they have not been deployed or security-reviewed.
