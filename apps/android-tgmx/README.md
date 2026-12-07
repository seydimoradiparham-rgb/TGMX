# TGMX Android app (independent client foundation)

This is the first native Android integration slice for TGMX. It is a standalone Android application with its own package identity; it does not authenticate to Telegram or use Telegram's API/MTProto.

## Current slice

- Persian RTL login screen using the TGMX phone + password endpoint.
- Calls `POST /v1/auth/login`, stores the short-lived bearer token encrypted with an Android Keystore AES key, then loads `GET /v1/me`.
- Explicit sign-out clears the local encrypted session.
- HTTPS-only networking. Cleartext traffic is disabled.
- API base URL is a build-time setting, not a hard-coded production endpoint.

## Configure the API

Set `TGMX_API_BASE_URL` in `app/build.gradle.kts` to the HTTPS origin of your deployed TGMX API, including a trailing slash. The default `https://api.example.invalid/` is intentionally non-functional so a test build cannot silently send credentials to an unknown host.

Build with Android Studio / Gradle and JDK 17. This project has not yet been built in CI; do not treat it as a release APK.

## Session limitation

The current API issues 15-minute access tokens and has no refresh-token rotation endpoint yet. The app therefore returns to login when the token expires or the API rejects it. A refresh-token/session-revocation design is a required next backend milestone before production.

## Relationship to the upstream Android source

This app is a safe, isolated integration shell for the TGMX-owned API. It does not modify the Telegram submodule or claim that upstream Telegram UI has already been migrated. The next step is to port/adapt selected upstream UI components while keeping all data and networking on TGMX-owned interfaces. Preserve GPL-2.0 notices for any derivative upstream code.
