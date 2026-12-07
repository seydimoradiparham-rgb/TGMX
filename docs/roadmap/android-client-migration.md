# Android client migration roadmap

This roadmap tracks the move from the current API-connected Compose prototype to a TGMX-owned messenger based on the official Telegram Android source as a UI/application starting point.

## Phase 0 — Preserve the foundation

- [x] Keep the existing API and PostgreSQL prototype available.
- [x] Document TGMX as an independent service.
- [x] Record the Android source migration decision and GPL obligations.
- [ ] Tag the current prototype state before major client changes.
- [ ] Add automated API contract and migration tests.

## Phase 1 — Source baseline and app identity

- [ ] Select and pin an upstream Telegram Android commit/tag.
- [ ] Record upstream URL, commit, license, and submodule revisions.
- [ ] Import source with submodules into a dedicated Android application workspace.
- [ ] Create TGMX application ID, package identity, app name, icon, splash, and signing configuration.
- [ ] Remove Telegram release credentials/configuration and use TGMX-owned build secrets.
- [ ] Establish CI build and artifact verification.
- [ ] Preserve upstream license and copyright notices; publish corresponding source as required.

## Phase 2 — Remove Telegram service coupling

- [ ] Inventory all Telegram API, MTProto, account, push, media, bot, payment, and deep-link dependencies.
- [ ] Add a static scan for Telegram production endpoints and identifiers.
- [ ] Define TGMX API schemas and generated/client contract tests.
- [ ] Implement TGMX transport, authentication, session refresh, and secure local storage.
- [ ] Ensure test builds fail if they attempt to reach Telegram services.

## Phase 3 — Core messenger

- [ ] TGMX activation and password setup.
- [ ] Profile and privacy settings.
- [ ] Direct conversations and user discovery.
- [ ] Message history, sending, editing, deletion, and read states.
- [ ] Realtime reconnect, event replay, and offline queue.
- [ ] Groups, roles, membership, and moderation.
- [ ] Search, pinned messages, replies, forwards, reactions, and drafts.

## Phase 4 — Media and platform features

- [ ] Authorized image/video/file upload and download.
- [ ] Voice messages and playback controls.
- [ ] Stickers, emoji, GIF selection, and custom packs.
- [ ] Push notifications and per-device session controls.
- [ ] Contact matching with explicit opt-in and privacy explanation.
- [ ] Share sheet, app links, and notification navigation.
- [ ] Calls only after a separate architecture and security review.

## Phase 5 — TGMX economy

- [ ] TGMX gift catalog and ownership.
- [ ] Gift detail, transparent upgrade preview, and reveal animation.
- [ ] TGMX Premium entitlements.
- [ ] Internal credits with ledger and clear transaction history.
- [ ] Username/vanity inventory and manual order review.
- [ ] Payment integration only after provider, legal, policy, and age-safety review.

## Release gates

A TGMX build is not ready for public release until all of these are true:

- No production dependency on Telegram accounts, APIs, MTProto, servers, or media.
- Authentication/session security and object-level authorization have been reviewed.
- Realtime delivery is durable and tested across reconnects and multiple API instances.
- Media access is private and authorization-tested.
- Backups and restore have been tested.
- Abuse reporting, blocking, moderation, rate limits, and account recovery are implemented.
- Privacy/retention/deletion behavior is documented and tested.
- GPL notices and corresponding source obligations are satisfied.
- CI produces a verified signed artifact from a pinned source revision.
- No real-money purchase or paid chance-based reward is enabled without the required review.
