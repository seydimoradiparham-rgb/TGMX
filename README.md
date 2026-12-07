<div align="center">

# ZXERGRAM

### Your space. Your conversations. Your identity.

**An independent messaging platform with its own accounts, backend, and infrastructure.**

![API](https://img.shields.io/badge/API-Fastify%20%2B%20TypeScript-38BDF8?style=for-the-badge)
![Database](https://img.shields.io/badge/Database-PostgreSQL-8B9CF6?style=for-the-badge)
![Android](https://img.shields.io/badge/Android-Telegram--derived%20UI%20foundation-34D399?style=for-the-badge)

</div>

---

## ✦ Product vision

ZXERGRAM is a standalone messenger—not a Telegram client and not an unofficial client connected to Telegram accounts. TGMX owns its identity system, API, database, media storage, realtime delivery, administration, and digital-goods ledger.

The product aims to reproduce the familiar depth and usability of a modern Telegram-like messenger while using TGMX branding, TGMX accounts, and TGMX-operated infrastructure.

**No Telegram account, Telegram API, MTProto session, or Telegram server is part of the target production architecture.**

## Android client foundation

The Android app is being built as a fork of the official [Telegram Android source](https://github.com/TelegramMessenger/Telegram-Android). Its existing Telegram interface, navigation, screens, and interaction behavior are to remain unchanged; only ZXERGRAM product identity elements such as app name and launcher icon are customized. Telegram-specific networking, authentication, synchronization, storage, and service integrations are being replaced with ZXERGRAM-owned infrastructure.

That source is tightly coupled to Telegram's own API, MTProto networking, account/session model, and Telegram-specific data services. TGMX therefore needs a deliberate replacement of those layers with its own client networking, authentication, synchronization, media, push, and domain models. Changing a host URL or API key is not sufficient.

The Android migration plan is documented in [ADR-0001](docs/architecture/ADR-0001-independent-android-client.md). Telegram Android is published under GPL-2.0-or-later; any distributed derivative must preserve required notices and comply with the applicable source-distribution obligations. TGMX must also use its own name, icon, package identity, and visual branding.

## Product pillars

| Conversations | Identity | Digital goods |
|---|---|---|
| Private and group chats | Admin-provisioned accounts | TGMX Premium |
| Message history and search | Unique usernames | TGMX Stars/credits |
| Realtime delivery | Privacy controls | Native TGMX gifts |
| Media and voice features | Account security | Collectible gift upgrades |

## Technology direction

- **Android:** standalone Kotlin/Compose TGMX integration shell now exercises the TGMX API; the Telegram-derived UI migration remains a separate, not-yet-completed track.
- **Backend:** Node.js, TypeScript, Fastify.
- **Data:** PostgreSQL.
- **Realtime:** WebSocket initially; durable, horizontally scalable delivery is required before production.
- **Media:** Private S3-compatible object storage with authorization and expiring access.
- **Operations:** Separate deployment, secrets, backups, monitoring, and admin controls owned by TGMX.

## Repository map

- `apps/api` — authentication, conversations, messaging, service endpoints.
- `apps/admin-panel` — lightweight TGMX administrator panel for account provisioning and one-time code relay.
- `apps/android-tgmx` — earlier standalone Kotlin/Compose prototype retained for API reference; not the final Android application.
- `apps/admin-panel` — TGMX account and activation-code administration UI.
- `vendor/telegram-android` — pinned official Telegram Android source used as the actual Android app codebase for the UI-preserving migration.
- `docs/architecture` — system boundaries and migration decisions.
- `docs/product` — product behavior and economy rules.
- `docs` — design system, roadmap, security notes.
- `infra` — deployment and operations (planned).

## Account model

- A phone number identifies a TGMX account; it is not used to sign into Telegram.
- An authorized TGMX administrator provisions/allowlists an account by phone number.
- The user requests a TGMX one-time code from the app; the code appears once in the administrator's activation queue for manual relay to that phone owner.
- Codes expire after ten minutes, are single-use, HMAC-hashed for verification, temporarily AES-GCM encrypted for one-time admin display, and rate-limited.
- The Android app uses phone + TGMX code sign-in; it does not request Telegram SMS/login codes.
- Phone numbers and private account details must never be exposed in public user search.

## Gifts and digital economy

TGMX gifts are native TGMX digital items. Purchase, upgrade, ownership, and balance operations are separate server-authorized transactions with an auditable ledger. The upgrade product direction is specified in [the gift economy brief](docs/product/gifts-and-economy.md).

Paid random-reward/loot-box mechanics are explicitly out of scope. Users must see the exact result or selectable attributes before confirming an upgrade; rarity must not be used to disguise a paid chance outcome. Real-money payments remain disabled until a suitable provider, legal requirements, and age-appropriate safeguards are reviewed.

## Current implementation status

- [x] API foundation and PostgreSQL model.
- [x] Admin-provisioned phone accounts with TGMX one-time-code sign-in and one-time admin relay.
- [x] Authenticated conversation and message endpoints.
- [x] Initial WebSocket message notifications.
- [x] Username/vanity-number inventory and marketplace ownership ledger foundation.
- [x] Initial Android Compose prototype for activation, conversations, profile, Stars, Premium, and gift ownership.
- [x] Admin endpoints for account provisioning/status, Stars ledger adjustments, gift catalog, Premium plans, marketplace inventory, and order review.
- [x] Pin official Telegram Android source as a Git submodule at a reviewed commit; verify its presence and GPL notice in CI.
- [x] Native TGMX gift catalog, user ownership, admin grants, selectable upgrade options, separate upgrade prices, and transactional Stars ledger deductions.
- [x] Gift acquisition and upgrade idempotency; preview returns exact model/backdrop/symbol before confirmation.
- [x] Message editing and sender-only soft deletion with realtime update events.
- [x] Native channel role-aware posting permissions, channel discovery, and official-channel membership notifications.
- [x] Owner/admin role model, manually assigned account levels, unlimited Stars/Premium privileges, and owner-only Stars ledger issuance.
- [x] Owner controls for appointing admins, reserving/assigning special usernames, and selecting the official channel.
- [x] Admin-managed ZXERGRAM-native verified, major, official, and creator profile badges with audit logging and Android profile display.
- [x] Message read receipts, replies, conversation pinning, text forwarding, online/last-seen privacy endpoint, and verified realtime typing events.
- [x] Opaque 30-day refresh sessions with atomic token rotation, reuse detection, logout revocation, and Android Keystore persistence.
- [x] Authenticated FCM/APNs device-token registration and per-installation removal endpoints.
- [x] Durable notification outbox with FCM worker, bounded retries, and invalid-token cleanup.
- [x] Private media storage quotas (1 GiB/account, 50 upload intents/day), expiring upload intents, and scheduled abandoned-object cleanup.
- [x] API liveness/readiness probes and graceful SIGINT/SIGTERM shutdown.
- [x] Cursor-based message history pagination in API and Android client.
- [x] Activity XP ledger with message cooldown/daily cap, automatic levels, and admin progression controls.
- [x] Durable notification outbox with FCM delivery worker, retries, and invalid-token cleanup (requires deployment Firebase service-account secret).
- [x] Basic voice-note recording/upload, built-in emoji sticker picker, and GIF attachment MIME support in the Android/API prototype.
- [x] In-app event announcements, event reminders, and notification inbox; a scheduled reminder dispatcher is available.
- [x] Gift transfers between users with transactional ownership updates and recipient notifications.
- [x] Android UI for message edit/delete/reactions, events/reminders, notifications, official channel entry, account levels, gift transfers, and private media attachments.
- [x] S3-compatible private media upload intents, object verification, message attachment authorization, and expiring download URLs.
- [x] Authenticated audio/video call sessions, active-call recovery, group participants, and WebRTC offer/answer/ICE signalling relay (signalling only; media engine not integrated).
- [x] Standalone Android app with Persian RTL phone + admin-relayed TGMX one-time-code sign-in and Android Keystore-protected access-token storage.
- [x] Admin panel for provisioning allowed phone numbers and one-time retrieval of requested TGMX login codes.
- [x] Member-scoped conversation inbox endpoint and initial Android direct-chat UI (conversation list, contact search, message history, send).
- [x] Android debug-build workflow added; build result pending CI.
- [ ] Replace Telegram-specific authentication, MTProto/API networking, synchronization, media, and push with TGMX-owned modules.
- [ ] Integrate TGMX gift collection and reveal animation into the migrated Android UI.
- [ ] Media processing pipeline: malware scanning, transcoding, thumbnails, quotas, CDN, and lifecycle cleanup.
- [x] Device-local event reminders via Android AlarmManager and in-app notification inbox.
- [ ] Android Firebase project configuration and token refresh callback wiring; APNs provider delivery; end-to-end push delivery receipts.
- [ ] Rich voice-note playback/waveform UX and a full audio/video calling client with WebRTC media engine, STUN/TURN deployment, and call UI.
- [ ] User-created/downloadable sticker packs, animated stickers, GIF discovery/preview, contact sync, and richer group/channel moderation UI.
- [ ] Premium feature gating, richer owner/admin dashboard workflows, and progression balancing/anti-abuse telemetry.
- [ ] Durable realtime across multiple API instances, Redis-backed presence, offline queueing, rate-limit/abuse controls, monitoring, backups, and production hardening.
- [ ] Full migration of the Telegram-derived Android UI to TGMX-owned auth/networking/domain layers.
- [ ] Payment-provider integration (disabled pending provider, legal, policy, and age-safety review).

The checked items describe implemented code paths that still require deployment configuration and end-to-end testing; they do not imply production readiness. See [platform roles, events, reminders, and gifts](docs/product/platform-roles-events-and-gifts.md) for owner bootstrap, internal Stars limitations, and reminder scheduling details. Do not deploy publicly until the outstanding security, reliability, privacy, and operational work is completed.

## Security

Never commit credentials, private keys, activation codes, access tokens, production environment files, or signing secrets. Enforce authorization on every server operation, store password hashes, use short-lived activation codes, audit sensitive transactions, and avoid real personal data in fixtures.

---

<div align="center">

**Built independently. Designed for conversations.**

</div>
