# TGMX

**TGMX** is an independent messaging platform for Android. It is not affiliated with, powered by, or connected to Telegram.

The project is planned as a self-hosted service with its own accounts, conversations, media, administration tools, and virtual-gift economy.

## Product principles

- Android-first client with a Persian (RTL) interface as the initial localization target.
- Independent identity and authentication; phone numbers are identifiers for TGMX accounts, not Telegram accounts.
- Accounts are provisioned by an authorized administrator using one-time activation codes. Users set their own password after activation.
- Private conversations and real-time delivery through the TGMX backend.
- An in-app administration area protected by server-side roles and authorization.
- A virtual-gift catalog and ledger whose prices, availability, expiry, and restoration rules are controlled by TGMX administrators.
- Security, privacy, auditability, and clear separation between client and server responsibilities.

## Planned stack

| Area | Technology |
| --- | --- |
| Android app | Kotlin |
| Backend API | Node.js + TypeScript |
| Database | PostgreSQL |
| Real-time transport | WebSocket |
| Cache / ephemeral state | Redis (when needed) |
| Media | S3-compatible object storage |

## Repository layout

The implementation will be added incrementally:

- `apps/android` — Android application.
- `apps/api` — backend API and WebSocket service.
- `packages/contracts` — shared API contracts and validation schemas.
- `infra` — local development and deployment configuration.
- `docs` — architecture, security, and product decisions.

## Development status

This repository is at the foundation stage. The first milestone is a documented, testable backend foundation and API contract. Android screens and production infrastructure will follow in separate milestones.

## Security notes

- Never commit credentials, private keys, activation codes, access tokens, or production environment files.
- Store password hashes, never plaintext passwords.
- Activation codes must be short-lived, single-use, rate-limited, and stored as hashes.
- Enforce authorization on the server for every administrative operation.
- Keep an audit trail for account provisioning and gift/ledger changes.
- Do not use real user data in local development fixtures.

## License

No license has been selected yet. All rights remain with the repository owner until a license is added.
