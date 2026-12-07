# ADR-0001: Independent TGMX Android client

- **Status:** Accepted direction; implementation not yet migrated
- **Date:** 2026-12-07

## Context

TGMX is a standalone messaging service. It must not authenticate against Telegram, use Telegram accounts, send messages through Telegram infrastructure, or depend on Telegram-hosted message/media data.

The official Telegram Android source is a useful starting point for the mature Android application structure, interaction patterns, and messaging UI. It is not a drop-in client for an unrelated backend: its networking, authorization, synchronization, local data models, media handling, and many UI flows are coupled to Telegram's own API and MTProto protocol.

## Decision

Use the official Telegram Android source as the Android codebase baseline, then progressively replace Telegram-specific service and domain dependencies with TGMX-owned modules. Do not treat a changed API host, API identifier, or branding-only fork as an independent messenger.

The target app must have a distinct TGMX application ID and package namespace, plus ZXERGRAM app name and icon. **The in-app user interface must retain Telegram Android's familiar layout, navigation, screens, interaction patterns, and visual behavior; do not redesign the UI or introduce a different navigation model.** Branding changes are limited to product identity elements (app name, launcher icon, and clearly required legal/product attribution), without changing the Telegram-like interface. The app must clearly identify itself as ZXERGRAM and must not imply that it is an official Telegram product.

## Target architecture

```text
TGMX Android application
  ├── Presentation and interaction layer
  ├── TGMX domain models and use cases
  ├── TGMX local persistence and cache
  ├── TGMX API client
  │     ├── HTTPS REST API
  │     └── authenticated realtime channel
  ├── TGMX media client
  └── Android platform integrations
        ├── push notifications
        ├── contacts permission (opt-in)
        └── secure credential storage

TGMX-owned infrastructure
  ├── API and authentication
  ├── PostgreSQL
  ├── realtime gateway and durable event delivery
  ├── private object storage / media processing
  ├── push notification service
  ├── moderation and abuse controls
  └── administration and audit
```

## Replacement boundaries

The following Telegram-bound areas must be identified and replaced or isolated before a TGMX release:

1. Account registration, login, activation, sessions, logout, and account recovery.
2. API/MTProto networking, connection management, request serialization, retries, and update synchronization.
3. User, chat, group, channel, message, reaction, read-state, typing, and presence domain models.
4. Message history pagination, local cache, conflict resolution, offline queue, and multi-device synchronization.
5. File upload/download, thumbnails, streaming, media access control, and expiring URLs.
6. Push notification registration and payload handling.
7. Contacts discovery and privacy permissions.
8. Calls and live communication, if included in a later milestone.
9. Telegram-specific deep links, share targets, bots, payments, gifts, and settings flows.
10. Telemetry, crash reporting, analytics, and any third-party endpoints.

A module is not considered migrated merely because its visible screen has been rebranded. It must use TGMX-owned contracts and services and must not silently fall back to Telegram endpoints.

## API contract direction

The Android app should depend on versioned, documented TGMX contracts rather than backend implementation details. Initial API areas:

- `/v1/auth` — activation, login, refresh, logout, password changes.
- `/v1/me` and `/v1/users` — profile and privacy-safe user discovery.
- `/v1/conversations` — direct/group conversations and membership.
- `/v1/messages` — send, edit, delete, history, read receipts, reactions.
- `/v1/media` — upload intents, completion, authorized downloads.
- `/v1/devices` — push tokens and device/session management.
- `/v1/gifts` and `/v1/ledger` — gift catalog, ownership, upgrades, and transaction history.

Realtime events need stable event IDs, per-conversation ordering semantics, replay/resume cursors, authorization checks, and durable delivery. The current process-local WebSocket fan-out is prototype-only.

## Security and privacy requirements

- Use TLS for all network traffic and secure Android storage for refresh credentials.
- Short-lived access tokens; rotate refresh tokens and detect reuse.
- Rate-limit activation, authentication, user discovery, and sensitive actions.
- Do not expose phone numbers through public search or profile endpoints.
- Enforce membership and object-level authorization for every message and media request.
- Make contact access opt-in and explain what is uploaded before any contact matching.
- Keep an auditable record of administrator actions and financial/credit-like ledger changes.
- Define retention, deletion, backup, incident response, and account recovery policies before production.
- Do not claim end-to-end encryption unless the protocol, key lifecycle, multi-device behavior, and independent review are actually implemented.

## Licensing and attribution

The Telegram Android project is identified by Telegram as GPL-2.0-or-later. Any derivative distribution must comply with the applicable GPL terms, preserve copyright/license notices, and provide corresponding source in the manner required by the license. Keep upstream attribution and document local modifications. Obtain legal review before distribution. Do not copy Telegram trademarks or imply affiliation.

## Migration plan

1. **Inventory:** map Telegram-bound packages, network clients, data models, background jobs, notifications, and third-party endpoints.
2. **Build shell:** use the pinned Telegram Android application as the actual Android build target; establish ZXERGRAM package/application identity and launcher branding while preserving the existing Telegram UI unchanged.
3. **Contracts:** freeze API schemas and error/event semantics for auth, users, conversations, messages, and media.
4. **Transport:** implement TGMX HTTPS/realtime clients, secure session storage, retry/backoff, and observability.
5. **Identity:** replace Telegram login/session state with TGMX admin-provisioned activation and password setup.
6. **Core messaging:** migrate conversations, history, send/edit/delete, read state, typing, and reactions.
7. **Media:** migrate upload/download, thumbnails, caching, and authorization.
8. **Platform services:** migrate push, contacts, share/deep links, and device management.
9. **Feature parity:** add groups, channels/broadcast, search, stickers, voice messages, calls, and other features in tested milestones.
10. **Remove leftovers:** automated endpoint/string scans and runtime network tests must show no Telegram service dependency in the TGMX production build.
11. **Release gate:** security review, privacy review, load tests, backup/restore test, GPL compliance check, and signed build verification.

## Consequences

- The Telegram UI is a product requirement to preserve, not merely a reference. The substantial work is replacing its Telegram-bound data and service layers while keeping screens and interactions intact.
- Some screens and flows may need significant refactoring where UI and Telegram-specific state are tightly coupled.
- The existing Compose prototype remains useful as a reference/prototype and for validating TGMX APIs; it is not the final client foundation.
- The current backend is a foundation, not a production-ready service.
