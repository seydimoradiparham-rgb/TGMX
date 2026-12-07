# TGMX security model (initial)

## Identity and activation

- TGMX accounts are created by an authorized TGMX administrator.
- Activation codes are generated randomly, shown to the administrator once, stored only as a cryptographic hash, expire quickly, and can be consumed once.
- Activation endpoints must be rate-limited by account and source.
- On successful activation, the user sets a password; the server stores only a modern password hash (Argon2id recommended).
- Never reuse Telegram login codes or imply that TGMX accounts are Telegram accounts.

## Authorization

- Roles are enforced by the API, not by hiding buttons in the Android app.
- Every admin endpoint must check the authenticated user's role and record sensitive changes in `audit_events`.
- Conversation access must be checked for every history read and message send.

## Sessions and secrets

- Use short-lived access tokens and rotating/revocable refresh sessions when implemented.
- Keep secrets in environment/secret management, never in source control or Android resources.
- Redact authorization headers, cookies, passwords, activation codes, and tokens from logs.

## Gifts and balances

- Treat gift ownership and any future balance as ledger-backed state, not a client-editable number.
- Price, expiry, restoration, and transfer operations must be validated server-side and audited.
- Use database transactions and idempotency keys for financial-like operations.
- Clearly define whether expired gifts are restored, renewed, or permanently expired before implementing the feature.

## Privacy and operations

- Collect only data needed to operate the service.
- Use TLS in production, secure backups, least-privilege database credentials, and documented retention rules.
- Do not use real phone numbers or personal messages in fixtures or tests.
- Complete a threat model and security review before a public launch.
