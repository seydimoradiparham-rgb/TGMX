# ZXERGRAM Telegram Android migration — implementation plan

## Non-negotiable product requirement
- Build from the pinned official Telegram Android source at vendor/telegram-android.
- Keep the Telegram Android in-app UI: layouts, navigation, screen hierarchy, gestures, menus, chat composer, message cells, dialogs, and interaction behavior.
- Do not replace it with Jetpack Compose screens and do not redesign it.
- Change only ZXERGRAM product identity where required: application ID/package identity, app display name, launcher icon, and required attribution. Do not copy Telegram trademarks or imply affiliation.
- Accounts, authentication, messages, groups, channels, media, notifications, and all user data must belong to ZXERGRAM infrastructure. The app must not log into Telegram or send user traffic to Telegram services.

## Current repository facts
- The official source is already pinned as a Git submodule at commit 7606ec2c479e52973bb7f6bee76ce30dfa925370.
- The current apps/android-tgmx Compose app is a prototype, not the final client.
- The existing Fastify/PostgreSQL API and admin panel are ZXERGRAM-owned foundations; they are not yet a complete replacement for Telegram's MTProto services.
- The upstream Telegram source is GPL-2.0-or-later. Preserve notices and comply with source-distribution requirements for any distributed derivative.

## Migration workstreams
### 1. Make upstream the build target
- Reproduce and pin the upstream Gradle/JDK/NDK/SDK requirements.
- Add a dedicated ZXERGRAM build flavor/variant without changing UI code.
- Set the ZXERGRAM application ID, app label, launcher assets, and build metadata.
- Keep upstream notices and source attribution intact.

### 2. Inventory and isolate Telegram-bound services
- Identify every MTProto connection, Telegram API request, auth/session path, update-difference flow, push endpoint, file endpoint, bot/payment/gift integration, deep link, analytics and crash-report endpoint.
- Produce an explicit endpoint/service inventory before disabling anything.
- Add a build-time/runtime guard so a ZXERGRAM production build cannot silently connect to Telegram infrastructure.

### 3. Implement ZXERGRAM adapters behind existing UI contracts
- Authentication/session adapter backed by the ZXERGRAM auth API.
- User and profile adapter backed by the ZXERGRAM profile and user APIs.
- Conversation and message adapters backed by the ZXERGRAM conversation and message APIs.
- Realtime adapter with resumable cursors, event IDs, ordering and reconnect.
- Media adapter backed by private ZXERGRAM media upload/download authorization.
- Device/push adapter backed by the ZXERGRAM device API.
- Preserve existing Telegram UI controllers/screens by supplying equivalent domain state through adapters where practical; refactor only where the upstream architecture makes replacement unavoidable.

### 4. Data and protocol parity
- Define explicit mapping between ZXERGRAM API models and the models consumed by existing Telegram UI components.
- Do not fabricate Telegram TL objects or point MTProto at a custom URL as a shortcut.
- Replace account, chat, message, media, push and synchronization layers with documented ZXERGRAM contracts.
- Implement offline cache, retries, pagination, read state, typing, reactions, multi-device synchronization and authorization checks.

### 5. Verification gates
- CI builds the upstream-derived ZXERGRAM variant.
- Automated scans and runtime network tests prove no Telegram API/MTProto endpoints are contacted by the ZXERGRAM build.
- UI regression tests/screenshots verify the Telegram UI has not been redesigned.
- Auth, chat, media, push, account deletion and multi-device tests pass against ZXERGRAM staging.
- GPL notices and corresponding-source distribution obligations are satisfied before release.

## Not yet complete
This plan does not claim the migration is implemented. The current submodule pin proves source provenance only. The existing Compose app is not yet replaced by the upstream app, and the current ZXERGRAM API does not yet provide full Telegram feature parity. A production APK must not be represented as ready until the migration and verification gates pass.