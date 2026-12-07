# ZXERGRAM adapter for the native Telegram Android UI

This directory is the first isolated service-adapter seam for the Telegram-UI-preserving migration. It is intentionally separate from the Compose prototype and does not patch the upstream Telegram submodule.

## Authentication gateway

`src/main/kotlin/com/zxergram/adapter/auth/ZxergramAuthGateway.kt` implements the ZXERGRAM-owned HTTP calls:

- `POST /v1/auth/request-code`
- `POST /v1/auth/verify-code`
- `POST /v1/auth/refresh`
- `POST /v1/auth/logout`

It rejects non-HTTPS base URLs, validates E.164 phone numbers and the eight-digit ZXERGRAM activation code, parses JSON responses, surfaces non-2xx errors, and clears local session material on logout or malformed refresh responses.

The caller supplies `SessionStore`. The production implementation must encrypt access and refresh tokens with Android Keystore-backed encryption. Do not implement this interface with plaintext preferences, files, logs, or analytics.

## API payload contract currently assumed

Request payloads:
- request code: `{ "phone": "+..." }`
- verify code: `{ "phone": "+...", "code": "12345678", "displayName": "Optional display name" }`
- refresh/logout: `{ "refreshToken": "..." }`

Successful verify/refresh responses are expected to contain `accessToken`, `refreshToken`, and optionally `accessTokenExpiresIn` (seconds; defaults to 900). Request-code response may contain `requestId` and `expiresInSeconds`.

**Integration gate:** these response property names must be checked against the live Fastify route schemas/handlers and contract tests before wiring this gateway into upstream login/session controllers. If the backend uses different names, change this adapter to the authoritative API contract; do not silently change the backend or infer compatibility.

## What this does not do

- It is not yet wired into Telegram's `LoginActivity`, `UserConfig`, account lifecycle, or UI state.
- It does not create Telegram TL objects, Telegram sessions, or MTProto connections.
- It does not disable Telegram network calls elsewhere in the upstream application.
- It does not implement SMS delivery. ZXERGRAM activation codes are relayed through the platform's own administrator workflow.
- It is not a standalone Android module yet; the repository's build must add and validate the module/dependency before production use.

The native Telegram UI migration remains incomplete until the adapter is wired, backend contract tests pass, all Telegram-bound traffic is replaced, and runtime network-isolation tests pass.

## Android module integration

This directory is now an Android library module and is included by `apps/android-tgmx/settings.gradle.kts`; the Compose prototype depends on it so CI can compile-check the gateway and the Keystore implementation together. This dependency is build integration only: the Compose app still uses its existing `TgmApi` authentication path, and the native Telegram UI has not yet been wired to this module.

`AndroidKeystoreSessionStore` implements `SessionStore` using AES/GCM/NoPadding and a non-exportable Android Keystore AES key. Ciphertext and IVs are stored in private SharedPreferences; logout/corruption clears encrypted values and deletes the key alias. A production integration must still review backup/restore behavior and verify on supported Android devices.

The Android CI workflow now watches both the prototype and adapter paths and assembles the prototype with this library on the classpath. This is a compile gate, not a native Telegram UI integration or runtime network-isolation test.

The upstream branding overlay also stages this module into the pinned Telegram Android checkout as `ZXERGRAMAdapter`, includes it in upstream `settings.gradle`, and adds it to `TMessagesProj_App` dependencies. The module's minSdk is 23 to match the upstream app. This ensures the upstream compile-only CI task sees and compiles the adapter library. It still does not call the gateway from the Telegram login screen or replace Telegram auth/networking.
