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
The Android client is an API-connected prototype using Kotlin and Jetpack Compose. It supports account activation/login, server-configured HTTPS, live conversation lists, direct-chat discovery, text history/sending, WebSocket message notifications, Stars balance, Premium and owned-gift views, and a server-authorized admin console for accounts, Stars, gifts, Premium plans, marketplace inventory, and manual order review.

The backend enforces account status and admin roles on protected requests. The current Android access token is memory-only and expires; secure refresh-token rotation and persistent encrypted sessions are still pending. WebSocket delivery currently works only with a single API instance. Attachments, push notifications, privacy controls, moderation workflows, and production operations still need implementation and testing. Payments are intentionally not enabled.
