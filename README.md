<div align="center">

# TGMX

### Your space. Your conversations. Your identity.

**An independent, Android-first messaging platform.**

![API](https://img.shields.io/badge/API-Fastify%20%2B%20TypeScript-38BDF8?style=for-the-badge)
![Database](https://img.shields.io/badge/Database-PostgreSQL-8B9CF6?style=for-the-badge)
![Client](https://img.shields.io/badge/Client-Android%20%2F%20Kotlin-34D399?style=for-the-badge)

</div>

---

## ✦ About

TGMX is being built as its own messaging ecosystem: independent accounts, private conversations, groups, premium features, digital gifts, and a carefully managed username marketplace. It does not use Telegram accounts, Telegram APIs, or Telegram infrastructure.

## Product pillars

| Conversations | Identity | Digital goods |
|---|---|---|
| Private and group chats | Admin-provisioned accounts | Premium plans |
| Message history | Unique usernames | Native TGMX gifts |
| Real-time delivery | Privacy controls | Vanity-number inventory |

## Technology

- **Android:** Kotlin + Jetpack Compose (API-connected client prototype)
- **Backend:** Node.js, TypeScript, Fastify
- **Data:** PostgreSQL
- **Realtime:** WebSocket
- **Media:** S3-compatible object storage (planned)

## Repository map

- apps/api — authentication, conversations, messaging, service endpoints
- apps/android — Jetpack Compose Android prototype
- docs — architecture, product direction, visual system
- infra — deployment and operations (planned)

## Current milestone

- [x] API foundation and PostgreSQL model
- [x] Administrator-provisioned activation and password setup
- [x] Authenticated conversation and message endpoints
- [x] Initial WebSocket message notifications
- [x] Username/vanity-number inventory and marketplace ownership ledger
- [x] Android activation/login, live profile, Stars wallet, Premium and gift ownership views
- [x] Server-backed conversations, direct-chat discovery, message history/sending, and WebSocket notifications
- [x] Admin console for account provisioning/status, Stars ledger adjustments, gift catalog, Premium plans, marketplace inventory and order review
- [x] Manual-review marketplace orders and TGMX Premium plan/grant endpoints
- [ ] Payment-provider integration and user-facing gift transfers/purchases
- [ ] Attachments/media delivery, push notifications, refresh-token rotation, durable realtime and production hardening

## Design direction

Midnight surfaces, crisp cyan actions, violet premium accents, refined Persian RTL typography, and a focused chat experience. See [the TGMX visual system](docs/design-system.md).

## Security

TGMX is an early-stage project. Do not deploy it publicly yet. Production readiness requires automated tests, refresh-token rotation, durable realtime fan-out, media authorization, abuse prevention, backups, and a security review.

---

<div align="center">

**Built independently. Designed for conversations.**

</div>
