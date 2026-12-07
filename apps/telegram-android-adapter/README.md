# ZXERGRAM adapter for the native Telegram Android UI

This directory is the first isolated service-adapter seam for the Telegram-UI-preserving migration. It is intentionally separate from the Compose prototype and does not patch the upstream Telegram submodule.

## Authentication gateway

`src/main/kotlin/com/zxergram/adapter/auth/ZxergramAuthGateway.kt` implements the ZXERGRAM-owned HTTP calls:

- `POST /v1/auth/verify-code`
- `POST /v1/auth/refresh`
- `POST /v1/auth/logout`

It rejects non-HTTPS base URLs, validates E.164 phone numbers and the eight-digit administrator-issued ZXERGRAM activation code, parses JSON responses, surfaces non-2xx errors, and clears local session material on logout or malformed refresh responses.

The caller supplies `SessionStore`. The production implementation must encrypt access and refresh tokens with Android Keystore-backed encryption. Do not implement this interface with plaintext preferences, files, logs, or analytics.

## API payload contract currently assumed

Request payloads:
- verify code: `{ "phone": "+...", "code": "12345678", "displayName": "Optional display name" }`
- refresh/logout: `{ "refreshToken": "..." }`

Successful verification returns `accessToken`, `refreshToken`, `expiresIn`, and a canonical `user` object (`id`, `phone`, `displayName`, `role`). Refresh returns the rotated tokens; the adapter preserves the verified account identity. The complete session identity and both tokens are encrypted together with Android Keystore AES-GCM. The phone number and code are provisioned by an administrator through `POST /v1/admin/users`; the user enters both in the app. An administrator can rotate the code through `POST /v1/admin/users/:id/activation-code`. No SMS, Telegram OTP, or user-triggered code request is involved.

## What this does not do

- It is not yet wired into Telegram's `LoginActivity`, `UserConfig`, account lifecycle, or UI state.
- It does not create Telegram TL objects, Telegram sessions, or MTProto connections.
- It does not disable Telegram network calls elsewhere in the upstream application.
- It does not implement SMS delivery. ZXERGRAM activation codes are assigned directly by an administrator in the management panel.
- It is not a standalone Android module yet; the repository's build must add and validate the module/dependency before production use.

The native Telegram UI migration remains incomplete until the adapter is wired, backend contract tests pass, all Telegram-bound traffic is replaced, and runtime network-isolation tests pass.

## Android module integration

This directory is now an Android library module and is included by `apps/android-tgmx/settings.gradle.kts`; the Compose prototype depends on it so CI can compile-check the gateway and the Keystore implementation together. This dependency is build integration only: the Compose app still uses its existing `TgmApi` authentication path, and the native Telegram UI has not yet been wired to this module.

`AndroidKeystoreSessionStore` implements `SessionStore` using AES/GCM/NoPadding and a non-exportable Android Keystore AES key. The entire session payload—including tokens, account identity, token lifetime, and issue time—is encrypted before storage in private SharedPreferences; logout/corruption clears encrypted values and deletes the key alias. `ZxergramSessionCoordinator` exposes the verified account, obtains a valid access token, and proactively rotates it shortly before expiry. A production integration must still review backup/restore behavior and verify on supported Android devices.

The Android CI workflow now watches both the prototype and adapter paths and assembles the prototype with this library on the classpath. This is a compile gate, not a native Telegram UI integration or runtime network-isolation test.

The upstream branding overlay also stages this module into the pinned Telegram Android checkout as `ZXERGRAMAdapter`, includes it in upstream `settings.gradle`, and adds it to `TMessagesProj_App` dependencies. The module's minSdk is 23 to match the upstream app. This ensures the upstream compile-only CI task sees and compiles the adapter library. It still does not call the gateway from the Telegram login screen or replace Telegram auth/networking.

## ZXERGRAM messaging gateway

`src/main/kotlin/com/zxergram/adapter/messaging/ZxergramMessagingGateway.kt` is the next service boundary for the native UI. It uses HTTPS + bearer ZXERGRAM sessions and OkHttp to support:

- Conversation inbox and paginated message history.
- Sending, editing, and deleting the signed-in user's messages.
- Read receipts.
- Fetching, adding, and removing the platform's allowed message reactions.

It maps ZXERGRAM JSON into dedicated `ZxergramConversation`, `ZxergramMessage`, and related models. It deliberately does not convert them into Telegram TL objects or write Telegram's local account database. The gateway is compiled as a module, but native Telegram screens/controllers have not yet been switched to consume these models. `ZxergramSessionCoordinator` keeps session refresh independent from Telegram account state.
