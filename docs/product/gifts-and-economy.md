# TGMX gifts and digital economy

- **Status:** Product specification; payment implementation disabled
- **Date:** 2026-12-07

## Product goals

TGMX gifts are native digital items that exist only in the TGMX ecosystem. Their catalog, display, ownership, upgrade rules, and transaction history are controlled by TGMX services—not by Telegram.

The experience should feel polished and expressive: rich gift artwork, clear item details, a satisfying upgrade reveal, collectible presentation, and a personal collection view.

## Gift lifecycle

1. **Catalog:** administrators publish a gift type with title, artwork, description, availability, and a clearly stated acquisition price (if paid).
2. **Acquire:** the user receives or obtains a specific gift. The server creates an ownership record and ledger entry.
3. **Inspect:** the gift detail view shows its current appearance, attributes, history, and available upgrade choices.
4. **Preview:** before confirming an upgrade, show the exact resulting appearance/attributes and the complete cost. Do not hide material outcomes behind suspense.
5. **Confirm:** the server validates ownership, eligibility, price, and balance/order status, then records an idempotent transaction.
6. **Reveal:** after the server confirms success, the app plays a polished, skippable reveal animation.
7. **Collect:** the upgraded item appears in the user's collection and, if enabled, on their profile.

## Upgrade rules

- Acquisition and upgrade are separate operations with separate prices.
- Each gift type and upgrade tier has an explicit, administrator-configured price.
- The user sees the total cost, resulting attributes, and any limitations before confirming.
- The default upgrade result is deterministic or explicitly selected by the user.
- Do not implement paid random-reward/loot-box mechanics or sell a chance at a rare result.
- Rarity labels may describe fixed, already-known item attributes; they must not be used to imply a paid probability outcome.
- The animation is presentation only. It must never determine ownership, price, or the result.
- A failed or interrupted animation must not affect the completed server transaction.

## Collectible attributes

An upgraded collectible may have a unique serial number and a defined set of cosmetic attributes such as model, backdrop, symbol, palette, or frame. These values must be assigned transparently and recorded server-side. If a user can choose an attribute, show the choices and any cost differences before confirmation.

## Ledger and integrity

Every acquisition, upgrade, refund, transfer, administrator grant, and reversal must be represented by an immutable ledger entry. Use database transactions and idempotency keys to prevent duplicate charges or duplicate ownership after retries.

Minimum transaction fields:

- transaction ID and idempotency key
- actor and affected account
- operation type and item ID
- before/after ownership state
- amount and currency/credit type
- status and timestamps
- related order/payment reference (if applicable)
- administrator/audit metadata when relevant

Never trust a client-submitted price, balance, rarity, ownership state, or upgrade result. The server calculates and validates all authoritative values.

## Wallet and Stars-like credits

Any internal credits must be clearly described as TGMX-only digital credits, not cash or a bank balance. The product should not offer cash-out or peer-to-peer cash conversion. Show transaction history and balance changes. Add spending confirmation and sensible limits; do not use pressure tactics, countdowns, or manipulative purchase prompts.

## Admin controls

Administrators need role-protected controls for:

- gift catalog and availability
- fixed acquisition and upgrade prices
- collectible attribute definitions
- user ownership lookup and support history
- manual grants and reversals with mandatory reasons
- order review and transaction audit
- inventory limits and campaign scheduling

All privileged actions require server-side authorization and audit logging. Admins must not be able to silently rewrite historical ledger entries.

## Payments and age-appropriate safeguards

Real-money payments remain disabled until a suitable provider, applicable legal requirements, platform policies, refund handling, and age-appropriate safeguards have been reviewed. The initial prototype may support manual order review without accepting or storing payment credentials.

The product must not encourage minors to spend, obscure costs, or use paid chance-based rewards. Provide clear prices, spending confirmation, purchase history, and appropriate parental/guardian controls where required.
