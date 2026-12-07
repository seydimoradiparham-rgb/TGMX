# TGMX Visual System

## Brand direction
A distinct, modern messenger identity: midnight navy foundations, electric cyan primary actions, violet premium accents, and restrained mint success states. TGMX must not use Telegram logos, proprietary illustrations, copied icons, or pixel-identical screens.

## Android experience
- Kotlin and Jetpack Compose with Material 3 foundations and a custom theme.
- Persian-first RTL, with correct mirroring and accessible screen-reader labels.
- Primary destinations: Chats, Contacts, Calls (later), Settings.
- Chat list: avatars, pinned/muted states, unread counters, online/typing indicators, message previews, and fast search.
- Conversation: message grouping, reply/forward context, timestamps, delivery/read state, pinned message, attachment sheet, and composer.
- Profile: avatar, display name, unique handle, phone privacy, gifts, and premium status.
- Premium: feature catalogue and subscription state.
- Gift shop: TGMX-native gifts, ownership, expiry, transfer policy, and purchase history.
- Handle marketplace: four-character-or-longer handles and curated vanity-number patterns such as 888-style sequences.

## In-app admin console
Only accounts with server-verified admin role may access these screens. Every mutation is re-authorized by the API and written to the audit log.
- Overview: user totals, active users, pending activations, messages/day, open reviews, service health.
- Accounts: create account, issue activation code, suspend/reactivate, role management, session revocation.
- Handle & number inventory: add/edit assets, set prices, reserve/release, assign, review purchase requests, view full ownership history.
- Premium & gifts: plans, feature entitlements, gift catalogue, expiry rules, grants and revocations.
- Moderation: user reports, message reports, account actions, reason codes, audit trail.
- Operations: API/database health, audit events, failed login/rate-limit summaries.

## Tokens
- Spacing scale: 4, 8, 12, 16, 24, 32 dp.
- Corner radii: 12 dp controls, 18 dp cards, 24 dp sheets.
- Touch targets: minimum 48 dp.
- Motion: subtle 160–220 ms transitions; respect reduced-motion preferences.
- Typography: legible Persian-capable sans family, strong hierarchy, no tiny metadata.

## Implementation status
This visual contract is now represented by an initial Jetpack Compose prototype in apps/android. The prototype uses sample data only: authentication, API networking, server-authorized admin actions, and live messaging are not connected yet.
