# ZXERGRAM Android client

> **Migration status:** the current `apps/android-tgmx` application is a Jetpack Compose prototype. It is not the final Telegram-UI-preserving client. The official Telegram Android source is pinned separately under `vendor/telegram-android`; it has not yet been integrated as this app's build target.

The final product requirement is to preserve Telegram Android's familiar in-app screens, navigation, menus, gestures, chat layout, and interaction behavior while replacing Telegram-bound identity, transport, storage, media, push, and backend services with ZXERGRAM-owned services. Do not treat this Compose prototype or a branding-only fork as the finished product.

Native Kotlin + Jetpack Compose prototype for the independent ZXERGRAM service. Application ID: `com.zxergram.app`. It uses ZXERGRAM-owned identity, APIs, PostgreSQL data, and private media storage; it does not sign in to Telegram or use MTProto.

## Implemented prototype surface

- Persian RTL sign-in using a phone number and an 8-digit, single-use activation code assigned by an administrator in the management panel. No SMS, Telegram OTP, or user-triggered code request is used.
- Android Keystore AES-GCM encryption for access and refresh tokens; 15-minute access token renewal with rotating 30-day refresh sessions and logout revocation.
- Inbox, contact search, direct conversations, basic group creation, message history, send/edit/delete, replies, reactions, read markers, pins, and text forwarding.
- Channel discovery, create/join flows, official-channel shortcut, profile editing, and ZXERGRAM-native verification/major/official/creator badges.
- Private S3-compatible media uploads/downloads through short-lived URLs; 25 MiB per file, per-account quota enforced by the API.
- Voice-note recording and upload, built-in emoji sticker picker, GIF file attachment, event announcements and local reminders, in-app notifications, gift collection and transfers.
- Account level, Stars/Premium privilege indicators, and activity XP progression display.
- Optional Firebase Cloud Messaging client registration. It is inactive until the Firebase build settings are provided.
- Authenticated WebSocket for message and typing events. The API also supports call-session signaling, but a working WebRTC media/camera/microphone call screen is not yet integrated.

## Configure the API

The sign-in screen lets the user enter and save the HTTPS API base URL. The default `https://api.example.invalid/` is intentionally non-functional until a real ZXERGRAM API is deployed. The app rejects non-HTTPS API URLs.

For a reproducible build, set `ZXERGRAM_API_BASE_URL` in the Gradle environment. The app can also be configured after installation through the sign-in screen.

## Optional Firebase setup

Pass these environment variables to Gradle to enable FCM token registration in the app:

- `FIREBASE_API_KEY`
- `FIREBASE_APP_ID`
- `FIREBASE_PROJECT_ID`
- `FIREBASE_SENDER_ID`

The API delivery worker additionally needs `FCM_SERVICE_ACCOUNT_JSON` in its deployment secret store. Never commit service-account credentials. APNs delivery is not implemented by the current worker.

## Build and validate the prototype

- JDK 17
- Gradle 8.11.1
- Android compile SDK 35

Run `gradle --no-daemon :app:assembleDebug` from this directory. GitHub Actions also builds and uploads the debug APK as a temporary artifact. A debug APK is not a signed release build.

## Remaining integration work

- Integrate the pinned Telegram Android source as the actual application/build target while retaining its UI unchanged.
- Replace Telegram's MTProto, account/session, synchronization, media, push, bot, payments, and other service dependencies with ZXERGRAM contracts; a changed API host is not sufficient.
- WebRTC audio/video engine, call UI, TURN deployment, and device/network call tests.
- Complete push delivery receipt handling and APNs provider integration.
- Media malware scanning, transcoding, thumbnails, CDN, content moderation, and lifecycle policy.
- Downloadable and animated sticker packs, GIF discovery, full contact synchronization, advanced group/channel moderation, and offline message queue.
- Production deployment, domain/TLS, PostgreSQL backups, S3 lifecycle, Firebase secrets, monitoring, and release signing.

This is an actively developed prototype, not a production-ready public messenger. The future ZXERGRAM build must never contact Telegram services. See `docs/architecture/ZXERGRAM-TELEGRAM-ANDROID-MIGRATION.md` for the migration plan and verification gates.
