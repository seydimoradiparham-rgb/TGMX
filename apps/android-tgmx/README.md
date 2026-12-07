# TGMX Android app (independent client foundation)

This is the first native Android integration slice for TGMX. It is a standalone Android application with its own package identity; it does not authenticate to Telegram or use Telegram's API/MTProto.

## Current slice

- Persian RTL account activation and login using TGMX phone + password endpoints.
- Calls `POST /v1/auth/activate`, `POST /v1/auth/login`, and `GET /v1/me`.
- Encrypted bearer-token storage using an Android Keystore AES key; explicit sign-out clears the local session.
- Inbox list, contact search, direct conversation creation, message history, and text sending.
- Authenticated WebSocket connection to `GET /v1/realtime`; incoming new/edit/delete events refresh the affected conversation and inbox.
- HTTPS-only networking. Cleartext traffic is disabled.
- API base URL is a build-time setting, not a hard-coded production endpoint.

## Configure the API

Set `TGMX_API_BASE_URL` in `app/build.gradle.kts` to the HTTPS origin of your deployed TGMX API, including a trailing slash. The default `https://api.example.invalid/` is intentionally non-functional so a test build cannot silently send credentials to an unknown host.

Build with Android Studio / Gradle and JDK 17. GitHub Actions now runs a debug APK assembly and uploads a short-lived CI artifact when successful. A passing workflow is required before claiming that an APK is available; this is not a signed release build.

## Session limitation

The current API issues 15-minute access tokens and has no refresh-token rotation endpoint yet. The app therefore returns to login when the token expires or the API rejects it. A refresh-token/session-revocation design is a required next backend milestone before production.

## Relationship to the upstream Android source

This app is a safe, isolated integration shell for the TGMX-owned API. It does not modify the Telegram submodule or claim that upstream Telegram UI has already been migrated. The next step is to port/adapt selected upstream UI components while keeping all data and networking on TGMX-owned interfaces. Preserve GPL-2.0 notices for any derivative upstream code.

## Realtime behavior

The app opens an authenticated WebSocket at `/v1/realtime`. The current first slice refreshes inbox/history after `message.new`, `message.updated`, and `message.deleted` events. Reconnection/backoff, delivery/read receipts, offline queueing, and push notifications are not implemented yet.

## Current limitations

Groups/channels, attachments, voice messages, calls, stickers, message pagination, edit/delete controls in the UI, and token refresh are still pending. The app remains an early TGMX-native integration shell, not the migrated Telegram Android UI.
