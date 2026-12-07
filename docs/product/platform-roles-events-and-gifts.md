# Platform roles, events, reminders, and gifts

## Roles and privileged accounts

- `user`: normal TGMX account.
- `admin`: appointed by the owner. Admin accounts receive unlimited TGMX Stars and Premium entitlements in the platform model, plus administrative moderation and event tools.
- `owner`: a separately bootstrapped root account. Only the owner can appoint/demote admins, reserve and assign special usernames, select the official channel, change per-account unlimited flags, and issue manual Stars balance adjustments.

Run `npm run db:migrate` first. Create the initial active admin with `npm run admin:create` using a unique password, then set `OWNER_PHONE_E164` to that same E.164 phone number before starting/restarting the API. The server promotes only that matching active account to owner and enables its unlimited Stars/Premium flags. Keep this value private and do not point it at a shared/test account in production.

The owner bootstrap is deliberately environment-controlled; a normal admin cannot promote themselves or another account to owner. The owner role cannot be changed through the owner-management endpoint.

The Stars grant endpoint is an internal TGMX ledger operation. It is not a connection to Fragment, Telegram Stars, a payment processor, or a real-money payout service. It must not be described as a completed Fragment integration. Real-money payment, external Stars issuance, and cash-out remain disabled.

## Levels and special usernames

Admins can set an account's level from 1 to 1000. Levels are currently manually assigned and displayed in the Android profile header; automatic XP/level progression is not implemented yet.

The owner can reserve and assign 4–32 character usernames. Reserved names cannot be claimed or edited by ordinary accounts. The current schema supports four-character names, but it does not yet include a separate vanity-number marketplace workflow.

## Official channel

The owner can mark one channel as the official channel. The Android home screen has a shortcut to open/join it. A first-time join creates an in-app notification for the joining user and notifies the channel's owner/moderators. The admin panel accepts the channel conversation UUID for this operation.

## Events and reminders

Admins can create platform events with a start and optional end time. New events create in-app notifications. Users can request a reminder for an event; the reminder is delivered to their in-app notification inbox by the dispatcher.

Run the dispatcher periodically (for example, once per minute) from a trusted scheduler in the API environment:

```sh
cd apps/api
npm run events:dispatch
```

The dispatcher uses PostgreSQL row locks and marks each reminder as delivered, so concurrent scheduler runs do not intentionally deliver the same reminder twice. The Android app also schedules a device-local inexact alarm with AlarmManager when a user enables a reminder; Android 13+ notification permission is requested at that point. The in-app inbox remains the server-side fallback. Remote push notifications (FCM/APNs) still require provider credentials and device-token registration.

## Gift transfers

A user can transfer an active gift they own to another active TGMX account. Transfers are atomic, recorded in `gift_transfers`, audited, and create an in-app notification for the recipient. The current Android inventory dialog supports searching for a recipient and sending a gift.

## API surface

- `GET /v1/me/access` — role, level, and unlimited flags.
- `GET /v1/me/notifications` / `PATCH /v1/me/notifications/:id/read` — in-app inbox.
- `GET /v1/events`, `POST /v1/events/:id/reminder`, `DELETE /v1/events/:id/reminder` — event list and reminders.
- `POST /v1/admin/events` — create event.
- `PATCH /v1/admin/users/:id/level` — set level.
- `PATCH /v1/owner/users/:id/role` — appoint/demote admins.
- `PATCH /v1/owner/users/:id/privileges` — set unlimited flags.
- `POST /v1/admin/users/:id/stars` — owner-only Stars ledger adjustment.
- `POST /v1/owner/usernames/assign` — reserve and assign a username.
- `POST /v1/owner/channels/:id/official` / `GET /v1/channels/official` — official channel.
- `POST /v1/gifts/:giftId/transfer` — transfer a gift to another user.

All money-like balances in this prototype are internal, non-cash TGMX credits. Do not enable external payments or claim financial value without a separate reviewed implementation.

## Private media

Media bytes are stored in a private S3-compatible bucket; PostgreSQL stores metadata only. Configure `S3_BUCKET`, `S3_REGION`, `S3_ENDPOINT` (when using a compatible provider), credentials, and path-style behavior in deployment secrets. The API issues short-lived presigned PUT/GET URLs, checks conversation membership, verifies uploaded object size and MIME metadata, and only returns download URLs to conversation members for attached media. Uploads are capped at 25 MiB and restricted to a media MIME allowlist. The Android app can select and send supported attachments and open short-lived download URLs.

This is a storage/API foundation, not a complete media-processing pipeline: malware scanning, image/video transcoding, thumbnail generation, content moderation, quotas, CDN delivery, and object lifecycle cleanup remain production tasks.

## Calls

The API now has authenticated call sessions and a WebRTC signalling relay for offer/answer/ICE messages. It enforces conversation membership, excludes channels, limits active sessions per conversation, and sends incoming/accepted/rejected/ended events over the authenticated realtime socket.

This is **not yet a complete working audio/video calling feature**. The app still needs an integrated WebRTC media engine, microphone/camera permission UX, STUN/TURN infrastructure, call UI, reconnect logic, and device/network testing. Do not present signalling as a completed voice/video call.

## Profile verification badges

Administrators can independently grant or revoke four ZXERGRAM-native profile badges:
- Verified identity — confirms the account passed the platform's own review.
- Major — identifies a notable public figure or widely recognized creator.
- Official — marks an account as an official organization, brand, or service account.
- Creator — identifies an account that publishes original content.

Use `PATCH /v1/admin/users/:id/badges` with any subset of boolean fields: `verified`, `major`, `official`, and `creator`. Every change is recorded in the audit log. Badges are internal ZXERGRAM labels and are not issued, reviewed, or guaranteed by Telegram.

## Messaging quality: read receipts, pins, forwarding and presence

Migration `015_messaging_presence_receipts` adds per-user message read receipts, one pinned message per conversation, forward lineage, and online/last-seen state. Authenticated endpoints:
- `POST /v1/conversations/:id/read` marks incoming messages as read and emits `conversation.read` to senders.
- `PUT /v1/conversations/:id/pin/:messageId`, `GET /v1/conversations/:id/pin`, and `DELETE /v1/conversations/:id/pin` manage the current pinned message.
- `POST /v1/conversations/:id/forward` forwards message text to another conversation only when the caller belongs to both conversations.
- `GET /v1/users/:userId/presence` exposes online/last-seen only to users sharing a conversation.
- WebSocket clients may send `typing.start` and `typing.stop` with a conversation ID; the server verifies membership before relaying.

Presence is process/socket based and currently lacks a distributed presence store/Redis adapter and background expiry worker. Read receipts currently count readers rather than exposing a detailed per-member list. Forwarding copies text only; attachment forwarding is not yet implemented.

## Session security and remote-push registration

Migration `016_refresh_token_rotation` adds 30-day opaque refresh sessions. Authentication returns a 15-minute JWT access token plus a random refresh token whose SHA-256 hash is stored server-side. `POST /v1/auth/refresh` rotates the refresh token atomically; reuse of a revoked token revokes all refresh sessions for that account. `POST /v1/auth/logout` revokes the submitted refresh token. The Android shell stores the refresh token alongside the access token using its Android Keystore AES-GCM encrypted preference and attempts rotation when the access token is no longer accepted.

Migration `017_push_devices` and `PUT /v1/me/push-devices` / `DELETE /v1/me/push-devices/:installationId` add per-installation FCM/APNs token registration. This is a device registry only: FCM/APNs credentials, provider delivery workers, Android Firebase configuration, token refresh callbacks, and delivery receipts still need environment-specific setup.


## Remote push delivery worker

Migration `018_push_outbox` creates a durable PostgreSQL outbox and enqueues every newly-created in-app notification. The `npm run push:dispatch` worker claims jobs with `FOR UPDATE SKIP LOCKED`, sends FCM messages to registered FCM devices in batches, removes invalid FCM registration tokens, and retries transient failures with bounded exponential backoff. Run it from a trusted scheduler (for example, once per minute). Configure `FCM_SERVICE_ACCOUNT_JSON` as a secret containing a Firebase service-account JSON object. Never commit this credential. This worker currently delivers FCM tokens; APNs token delivery requires a separate provider integration and is not claimed as implemented.


## Activity XP and automatic levels

Migration `019_xp_progression` adds an XP ledger and totals. A non-empty message can award one XP, subject to a per-account 30-second cooldown and a 20-message-XP daily cap. XP events are unique per message and serialized with a transaction-scoped advisory lock. The automatic level formula is `floor(sqrt(total_xp / 100)) + 1`, capped at level 1000. Administrators may lock a manual level with `PATCH /v1/admin/users/:id/level`, grant XP with `POST /v1/admin/users/:id/xp`, and enable or disable automatic progression with `PATCH /v1/admin/users/:id/progression`. The user can read their totals and next-level progress from `GET /v1/me/progression`.
