# TGMX architecture (initial)

## System boundary

TGMX is its own service. It does not use Telegram accounts, Telegram APIs, or Telegram infrastructure. A phone number is only an identifier in the TGMX identity system.

## Components

- **Android client:** Kotlin app; Persian RTL is the first localization target.
- **API:** TypeScript + Fastify. Owns authentication, authorization, account lifecycle, gifts, and message persistence.
- **PostgreSQL:** source of truth for users, conversations, messages, gifts, ownership, and audit events.
- **WebSocket:** planned for authenticated real-time message delivery. It is not enabled in this foundation commit.
- **Object storage:** planned for media uploads; clients should receive short-lived upload/download URLs from the API.
- **Redis:** optional later addition for rate limits, presence, and ephemeral coordination. PostgreSQL remains authoritative.

## Initial repository structure

- `apps/android`: Android client (next milestone).
- `apps/api`: backend service.
- `apps/api/db/migrations`: SQL schema migrations.
- `packages/contracts`: shared request/response contracts (next milestone).
- `infra`: local and deployment infrastructure (next milestone).
- `docs`: product and engineering decisions.

## Initial API endpoints

- `GET /health`: process health; does not require the database.
- `GET /ready`: readiness check; verifies database connectivity.

## Planned milestones

1. Foundation: repository conventions, API process, initial schema, security decisions.
2. Identity: administrator-provisioned accounts, one-time activation, password setup, sessions, recovery.
3. Messaging: direct conversations, membership checks, message history, WebSocket delivery.
4. Gifts: catalog, ownership ledger, expiry, transfers/restoration policy, admin audit.
5. Android: onboarding, chat list, conversation screen, profile, gift wallet, protected admin area.
6. Operations: deployment, backups, observability, rate limits, security review.

Each milestone should include tests and documented migration/rollback considerations.


## Messaging API milestone

Authenticated endpoints now cover direct/group conversation creation, the current user's conversation list, member-only message history, and message sending. A WebSocket connection emits new-message notifications to online recipients. The current fan-out map is process-local and suitable only for a single API instance; multi-instance production requires a shared broker. The service currently supports text messages only.
