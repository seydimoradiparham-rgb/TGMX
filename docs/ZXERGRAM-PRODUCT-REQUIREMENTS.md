# ZXERGRAM — Product requirements and project decisions

This document consolidates the product decisions recovered from the recent ZXERGRAM/TGMX planning conversations. Treat the requirements below as the working source of truth. Do not silently replace a requirement with a smaller prototype or a different architecture.

## 1. Product identity and core rule

- Product name: **ZXERGRAM**.
- ZXERGRAM is an independent messenger, not a Telegram client and not an app that logs into Telegram.
- Preserve the actual Telegram Android user-facing experience from the pinned Android source: screen hierarchy, navigation, chat list, chat view, composer, message cells, menus, gestures, dialogs, interaction patterns, and animations.
- Do not replace the target app with a Jetpack Compose imitation or a redesigned messenger UI.
- The Compose application in this repository is a prototype only. The final client must be based on the real Telegram Android UI source.
- The app must not authenticate with Telegram, create Telegram sessions, use MTProto, call Telegram API/DC hosts, or rely on Telegram accounts, bots, cloud storage, push, payments, or infrastructure.
- Preserve applicable upstream copyright notices and satisfy GPL-2.0-or-later source-distribution obligations before distributing a derivative.

## 2. Independent ZXERGRAM infrastructure

All operational systems belong to ZXERGRAM:
- Accounts, authentication, sessions, roles, and account lifecycle.
- Database and all user/profile/contact data.
- Private conversations, groups, channels, messages, reactions, read state, typing, presence, and synchronization.
- Media, files, voice messages, uploads, downloads, and storage permissions.
- Notifications and push delivery.
- Sticker and emoji packs.
- Gifts, Stars, Premium, XP, levels, badges, events, and all platform economy.
- Hosting, API, realtime services, storage, and administration.

Current technical foundation:
- Android client: Kotlin, using the preserved Telegram Android source as the final UI baseline.
- Backend: Node.js + Fastify + TypeScript.
- Database: PostgreSQL.
- Realtime: WebSocket; current in-process fan-out is a prototype and must be replaced with durable/distributed delivery before production.
- Private media: S3-compatible object storage.
- Redis is a planned scale component, not a substitute for PostgreSQL durability.
- Admin panel: dark, polished, RTL Persian-first management UI. The current static panel is an implementation starting point; a production panel may be componentized without changing the product requirements.

## 3. Account creation and login — critical requirement

**Administrators provision user accounts and credentials from the ZXERGRAM admin panel. Do not add a self-service SMS/Telegram OTP flow.**

Required flow:
1. Administrator signs in to the management panel.
2. Administrator creates a user account by entering the user's phone number and choosing the eight-digit activation/login code.
3. Administrator may set the code expiry, suspend/reactivate accounts, and reset the activation code.
4. Administrator gives the phone number and code to the intended user.
5. User enters the supplied phone number and code in the Android app.
6. ZXERGRAM verifies the pair, consumes the code once, activates the account if needed, and creates a ZXERGRAM session.
7. Admin reset must invalidate outstanding activation codes and revoke existing refresh sessions.

Security requirements:
- Never store raw activation codes in the database; store keyed hashes.
- Rate-limit verification attempts and make codes single-use.
- Store Android session tokens using Android Keystore-backed encryption.
- Do not fabricate Telegram TL user/session objects to force this flow into MTProto.
- Admin authentication is separate from user activation credentials and must remain protected by a strong password/session policy.
- User account controls must include suspend/reactivate and credential reset with audit records.

Current implementation status: API provisioning, code verification, reset endpoint, panel controls, one-time consumption, migration support, and admin-only management-panel password login are implemented on the migration branch. Ordinary admins cannot manage privileged admin/owner accounts; suspending a user revokes refresh sessions. The Android adapter parses canonical ZXERGRAM account identity, encrypts it with the tokens and token timing in Android Keystore, includes a session coordinator with proactive refresh, and includes a ZXERGRAM-native inbox/message/reaction gateway. Neither gateway is yet wired into the preserved upstream LoginActivity/account lifecycle or native screen controllers. Therefore end-to-end login and native chat are not complete.

## 4. Roles and administration

- Roles: user, admin, owner.
- Admin panel should provide user search and account lifecycle controls.
- Owner can appoint/revoke admins and manage privileged platform settings.
- Admin can manage levels, XP, badges, events, and account status.
- Owner-only operations include internal Stars adjustments, official-channel selection, reserved/special username assignment, and role administration.
- Maintain audit records for privileged actions and credential resets.
- Avoid exposing raw session tokens, passwords, or activation codes in logs.

## 5. Profiles, IDs, badges, and progression

- Support profile names, usernames, profile photos, and account settings.
- Support special/reserved short IDs, including four-character IDs where available; allocation must be unique and owner-controlled.
- Support platform-native badges:
  - Verified ✓
  - Major / notable ★
  - Official ◆
  - Creator ✦
- Progression supports levels 1–1000 and XP.
- Support automatic progression, administrator-set/locked levels, XP grants, and progression history.
- Keep ZXERGRAM badges and economy independent from Telegram-issued status.

## 6. Independent economy: Stars, Premium, and Gifts

- ZXERGRAM has its own Stars balance and ledger; it is not Telegram Stars, Fragment, or a Telegram payment integration.
- Premium is a ZXERGRAM entitlement managed by the platform.
- Gifts are platform-owned collectible items with:
  - A defined purchase price.
  - A separate, explicit upgrade cost.
  - Multiple upgrade levels/states and a polished upgrade animation in the app.
  - Visual model/background/symbol variants and ownership/serial identity.
  - Expiry and extension where applicable.
  - Restore/reclaim, transfer, and ownership history.
  - Admin grants and a transaction ledger.
- Buying a gift and upgrading a gift are separate transactions and must be priced separately.
- All balance and ownership changes must be atomic, auditable, and protected against duplicate/replayed requests.
- No paid random-roll mechanic, cash-out, or Telegram Stars/Fragment dependency is part of the current design.

## 7. Messaging and community

- Preserve Telegram-like user-facing interaction patterns while all data comes from ZXERGRAM APIs.
- Direct chats, groups, channels, private messages, replies, forwards, edits, deletes, reactions, read receipts, typing, and presence.
- Media and files must be private and authorization-checked by conversation membership.
- Voice messages are desired; media upload/storage is not complete until playback/recording and real-device tests pass.
- Channels include an official-channel concept controlled by the owner.
- When a user joins the official channel, support an in-app notification/alert according to platform settings.
- Event/reminder publishing should create in-app notifications and, when configured, push notifications.
- Multi-device synchronization, offline cache, pagination, durable reconnect/replay, and ordering are required for production.

## 8. Stickers, emoji packs, and Zesticker

- Include a verified in-app sticker-management bot named **Zesticker ✓**, modeled on the usability of Telegram's sticker-management bot but fully ZXERGRAM-native.
- Sticker workflows:
  - Create a sticker pack.
  - Upload TGS animated stickers.
  - Add/remove stickers.
  - Assign/change emoji associations.
  - Publish/update packs.
  - List/manage the user's packs.
  - Install packs and use them in chats.
  - Cancel an in-progress workflow.
- Expected command family includes /newpack, /addsticker, /delsticker, /editemoji, /publish, /mysets, and /cancel.
- Sticker/emoji management must be backed by ZXERGRAM storage and API. Telegram bot APIs and Telegram sticker servers are not allowed.
- Animated TGS rendering, upload limits, moderation, pack publication, and native UI integration still require implementation and tests.

## 9. Calls, push, and notifications

- Voice/video calls are desired, but signaling endpoints alone do not constitute a working call feature.
- Production calls require Android WebRTC media integration, camera/microphone UI, TURN infrastructure, reconnect/recovery, permissions, and real-device testing.
- Push uses ZXERGRAM device registration and FCM/APNs infrastructure; no Telegram push dependency.
- In-app notifications should remain available even if remote push is not configured.
- Events and reminders should be dispatched by durable workers, not only process-local timers.

## 10. Branding and visual direction

- Brand spelling: ZXERGRAM.
- Logo direction: simple, recognizable black circular mark with a clean white geometric Z; avoid extra decorative white lines.
- Admin panel: polished, dark, premium visual design with clear hierarchy and responsive behavior; Persian RTL should be supported.
- The final messenger UI must preserve the Telegram Android UI baseline rather than redesigning it.

## 11. Build, release, and verification gates

Do not call the project complete or distribute an APK as a working independent messenger until all of these are true:
- The upstream Telegram Android UI is the actual app build target.
- ZXERGRAM admin-provisioned login is wired into the native account lifecycle.
- All Telegram authentication, MTProto, data centers, push, media, payments, bots, and service traffic have been replaced.
- Runtime network tests prove that the app does not contact Telegram services.
- Messages, groups, channels, media, stickers, notifications, and multi-device state work against ZXERGRAM backend.
- CI builds the upstream-derived app and runs backend/database contract tests.
- GPL notices and corresponding source obligations are satisfied.
- A release build is signed using a proper release key and tested on real Android devices.

## 12. Current repository boundary

- Work is being done in the private repository seydimoradiparham-rgb/TGMX.
- The current native UI migration work is on branch feat/zxergram-real-telegram-android-client and Draft PR #7.
- Do not merge to main without explicit user permission.
- The APK analysis report for the user-supplied Kuark APK is a static archive analysis only; it is not a modified or rebuilt ZXERGRAM app.
- Current adapter and admin-auth changes are groundwork. They do not prove that the native Telegram UI has been switched to ZXERGRAM services or that a production APK exists.

- The native host now uses Telegram's upstream `RecyclerListView` for inbox and chat, `EditTextBoldCursor` for the composer, and a ZXERGRAM-owned adapter for message data.
- The host supports cursor pagination with scroll restoration, in-place realtime refresh, reply, reactions, editing, deletion, and private image/video/audio attachment upload/download through short-lived HTTPS object-storage URLs and Android DownloadManager.
- Attachment inline previews/playback, retry/progress, Telegram `ChatMessageCell`-level visual parity, full `ChatActivity` navigation/gestures/animations, and actual Telegram controller replacement remain incomplete.
- Static contract checks are source-level checks only. Android compilation and device/runtime behavior remain unverified while the current GitHub Actions runs terminate without a runner or step logs.


## 13. Owner/admin-only Stars and Premium purchase surface (clarified 2026-12-08)

The Stars and Premium purchase UI must reproduce the familiar Telegram-style store entry points and price presentation, including USD-denominated package labels where configured. This is a presentation/catalog experience only for ordinary members: **ordinary users must never be able to complete a Stars top-up or activate Premium by tapping those purchase controls.** Do not connect this UI to a real payment processor, card checkout, app-store billing, or cash collection.

For accounts whose server-verified role is `owner` or `admin`:
- The same Stars purchase cards/buttons are enabled.
- Selecting a Stars package immediately grants the configured Stars amount to the signed-in privileged account inside the ZXERGRAM ledger; no external payment is initiated.
- Selecting a Premium plan immediately grants/activates that plan for the signed-in privileged account; no external payment is initiated.
- The UI must refresh the balance/entitlement immediately and show a success/failure result.

For accounts whose role is `user`:
- Show the same store-style catalog, package quantities, and configured USD prices, and show the insufficient-Stars purchase entry point where appropriate.
- Purchase actions are disabled or return a clear unavailable-for-members response; no Stars balance change, Premium entitlement, pending payment, or marketplace order may be created by that action.

Security and accounting:
- The API, not the Android UI, is authoritative for role checks. A user-role account must receive 403 from every privileged instant-grant route, including manually constructed requests.
- Only `owner` and `admin` can invoke self-service instant grant routes. Existing owner-only operations that adjust another user's balance or privileged settings remain owner-only.
- Stars grants must use an atomic transaction, immutable ledger entry, audit event, and idempotency key to prevent double grants on retries.
- Premium activation must validate an active configured plan, use a transaction and audit event, and be idempotent; repeated taps must not create duplicate active subscriptions or extend entitlements unintentionally.
- USD values are display labels/catalog metadata only, not payment amounts collected from users. No payment gateway or real purchase is part of this design.
- The owner/admin privilege must come from the authenticated server-side account role, never a client-supplied role flag.

Implementation status: the current wallet gateway is read-only and the existing owner Stars adjustment endpoint is for administrative adjustment, not the requested purchase-button flow. The UI/API instant-grant actions and member-side disabled behavior are still to be implemented and tested; do not mark this requirement complete until both UI and API enforcement exist.


## 14. Privileged Stars/Premium store API implementation

- Added migration 024 for Stars ledger idempotency keys and Premium grant idempotency records. Premium catalog display currency defaults to USD and existing EUR catalog labels are normalized to USD; these values are display-only and do not initiate payment.
- Added authenticated `POST /v1/me/stars/purchase` and `POST /v1/me/premium/purchase` endpoints. Each endpoint locks and reads the current database user role; only `owner` and `admin` may proceed. Client-supplied role values are ignored.
- Stars grants atomically update the internal wallet, append a ledger row with a unique idempotency key, and write an audit event.
- Premium grants validate an active plan, serialize against concurrent account requests, reject an already-active subscription, persist an idempotency record and audit event.
- Added Android wallet gateway methods for these endpoints and server-derived role lookup. The native wallet screen still needs its purchase buttons wired to these methods; do not claim the end-to-end UI is finished until that integration and build/runtime checks pass.
- Ordinary members are rejected with HTTP 403 by both purchase endpoints, even if they construct requests manually.


### User safety and moderation
- The inbox API now returns `is_blocked` for direct conversations; the Android conversation list marks those rows so users can distinguish blocked threads. Group conversations are not marked blocked by this direct-message status.



- Users can block and unblock accounts, report spam/harassment/impersonation/scams, and review their blocked-user list in the Android client.
- Direct-message creation and message, forward and sticker sends are rejected when either participant has blocked the other. Group conversations are not globally affected by a direct-message block. New direct calls are also rejected when either participant has blocked the other.
- Admins can review pending reports and mark them reviewed, actioned or dismissed. Review actions are recorded in the administrative audit log.
- Added migration 026 for user blocks and reports, registered in the database migrator, plus static API contract coverage.
- This is source-level functionality; moderation routes and UI still need CI compilation and live API/database tests. Call signaling and other interaction surfaces have not yet been wired to block state.

### Account security: active sessions

- The API now lists a user's active refresh sessions with device/user-agent, IP address, creation and expiry metadata.
- A user can revoke one session or revoke all refresh sessions; access remains protected by the normal short-lived access-token lifetime.
- The Android profile screen now links to session management, shows the registered devices, and offers a confirmed sign-out-all action.
- This has static contract coverage but has not yet been validated against a running database or Android build.

### Admin catalog controls and audit viewer

- Admins/owners can list every Stars package and Premium plan, edit display title/amount/duration/USD price, and activate or deactivate entries without deleting historical records.
- The admin panel restores the current role from the authenticated API when reopened, instead of relying on a stale client-side role value.
- A protected audit endpoint and panel viewer show the latest administrative actions, including actor, target and structured details.
- These features have static contract checks; they still require successful CI execution and live database tests.

### Stars catalog and privileged store update (December 2026)

- Stars packages are database-managed with server-side amounts and display-only USD prices.
- Admin panel creates packages; Android loads the live catalog.
- Purchase uses package UUID and server-side amount; role checks, ledger/audit and idempotency remain server-enforced.
- Migrations 024 and 025 are registered in the migration runner.
- No payment gateway or external checkout exists. CI and live database tests are still unverified.
