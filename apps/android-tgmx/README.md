# ZXERGRAM Android app

Native Kotlin + Jetpack Compose Android client for the independent ZXERGRAM service. Application ID: `com.zxergram.app`. It uses ZXERGRAM-owned identity, APIs, PostgreSQL data, and private media storage; it does not sign in to Telegram or use MTProto.

## Implemented client surface

- Persian RTL phone sign-in using an 8-digit, single-use ZXERGRAM activation code relayed by the platform administrator.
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

## Build and validate

- JDK 17
- Gradle 8.11.1
- Android compile SDK 35

Run `gradle --no-daemon :app:assembleDebug` from this directory. GitHub Actions also builds and uploads the debug APK as a temporary artifact. A debug APK is not a signed release build.

## Remaining integration work

- WebRTC audio/video engine, call UI, TURN deployment, and device/network call tests.
- Complete push delivery receipt handling and APNs provider integration.
- Media malware scanning, transcoding, thumbnails, CDN, content moderation, and lifecycle policy.
- Downloadable and animated sticker packs, GIF discovery, full contact synchronization, advanced group/channel moderation, and offline message queue.
- Full migration of selected Telegram-derived UI components. The pinned upstream repository is only source provenance; it is not yet the TGMX app's UI or runtime.
- Production deployment, domain/TLS, PostgreSQL backups, S3 lifecycle, Firebase secrets, monitoring, and release signing.

This is an actively developed native client, not a production-ready public messenger. The independent app must never contact Telegram services.
