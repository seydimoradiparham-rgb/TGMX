# ZXERGRAM Telegram Android migration — implementation plan

## Non-negotiable product requirement
- Build from the pinned official Telegram Android source at vendor/telegram-android.
- Keep the Telegram Android in-app UI: layouts, navigation, screen hierarchy, gestures, menus, chat composer, message cells, dialogs, and interaction behavior.
- Do not replace it with Jetpack Compose screens and do not redesign it.
- Change only ZXERGRAM product identity where required: application ID/package identity, app display name, launcher icon, and required attribution. Do not copy Telegram trademarks or imply affiliation.
- Accounts, authentication, messages, groups, channels, media, notifications, and all user data must belong to ZXERGRAM infrastructure. The app must not log into Telegram or send user traffic to Telegram services.

## Current repository facts
- The official source is already pinned as a Git submodule at commit 7606ec2c479e52973bb7f6bee76ce30dfa925370.
- The current apps/android-tgmx Compose app is a prototype, not the final client.
- The existing Fastify/PostgreSQL API and admin panel are ZXERGRAM-owned foundations; they are not yet a complete replacement for Telegram's MTProto services.
- The upstream Telegram source is GPL-2.0-or-later. Preserve notices and comply with source-distribution requirements for any distributed derivative.

## Migration workstreams
### 1. Make upstream the build target
- Reproduce and pin the upstream Gradle/JDK/NDK/SDK requirements.
- Add a dedicated ZXERGRAM build flavor/variant without changing UI code.
- Set the ZXERGRAM application ID, app label, launcher assets, and build metadata.
- Keep upstream notices and source attribution intact.

### 2. Inventory and isolate Telegram-bound services
- Identify every MTProto connection, Telegram API request, auth/session path, update-difference flow, push endpoint, file endpoint, bot/payment/gift integration, deep link, analytics and crash-report endpoint.
- Produce an explicit endpoint/service inventory before disabling anything.
- Add a build-time/runtime guard so a ZXERGRAM production build cannot silently connect to Telegram infrastructure.

### 3. Implement ZXERGRAM adapters behind existing UI contracts
- Authentication/session adapter backed by the ZXERGRAM auth API.
- User and profile adapter backed by the ZXERGRAM profile and user APIs.
- Conversation and message adapters backed by the ZXERGRAM conversation and message APIs.
- Realtime adapter with resumable cursors, event IDs, ordering and reconnect.
- Media adapter backed by private ZXERGRAM media upload/download authorization.
- Device/push adapter backed by the ZXERGRAM device API.
- Preserve existing Telegram UI controllers/screens by supplying equivalent domain state through adapters where practical; refactor only where the upstream architecture makes replacement unavoidable.

### 4. Data and protocol parity
- Define explicit mapping between ZXERGRAM API models and the models consumed by existing Telegram UI components.
- Do not fabricate Telegram TL objects or point MTProto at a custom URL as a shortcut.
- Replace account, chat, message, media, push and synchronization layers with documented ZXERGRAM contracts.
- Implement offline cache, retries, pagination, read state, typing, reactions, multi-device synchronization and authorization checks.

### 5. Verification gates
- CI builds the upstream-derived ZXERGRAM variant.
- Automated scans and runtime network tests prove no Telegram API/MTProto endpoints are contacted by the ZXERGRAM build.
- UI regression tests/screenshots verify the Telegram UI has not been redesigned.
- Auth, chat, media, push, account deletion and multi-device tests pass against ZXERGRAM staging.
- GPL notices and corresponding-source distribution obligations are satisfied before release.

## Not yet complete
This plan does not claim the migration is implemented. The current submodule pin proves source provenance only. The existing Compose app is not yet replaced by the upstream app, and the current ZXERGRAM API does not yet provide full Telegram feature parity. A production APK must not be represented as ready until the migration and verification gates pass.

## Concrete ZXERGRAM API mapping already present in the backend

The current API README and Android `TgmApi` prototype establish these initial contracts. They are useful as adapter targets; they are not yet wired into Telegram's native UI controllers.

| Existing Telegram UI area | ZXERGRAM contract | Migration notes |
| --- | --- | --- |
| Sign-in / account | Admin: `POST /v1/admin/users` with phone + assigned 8-digit code; user: `POST /v1/auth/verify-code`; session: `/v1/auth/refresh`, `/v1/auth/logout` | The administrator creates the account and chooses the code in the management panel. The user enters the phone and code received from the administrator. No user-triggered OTP request, SMS, or Telegram verification. Admin code reset: `POST /v1/admin/users/:id/activation-code`. |
| Profile / contacts | `GET /v1/me`, `GET /v1/users/search`, `/v1/me/profile` | Preserve Telegram profile screens; replace their data source and privacy rules. |
| Chat list | `GET /v1/conversations` | Map ZXERGRAM conversation summaries into UI-facing chat state. |
| Chat history / composer | `GET/POST /v1/conversations/:id/messages` | Preserve message cells and composer; implement pagination and durable offline queue. |
| Edit / delete / read / reactions | `PATCH/DELETE /v1/conversations/:id/messages/:messageId`, `POST /v1/conversations/:id/read`, `/v1/messages/:messageId/reactions` | Ensure server-side sender/member authorization for every operation. |
| Attachments / voice notes | `/v1/media/upload-intents`, `/v1/media/:id/complete`, conversation attachment and download URL routes | Private object storage; signed URLs must be short-lived and membership-checked. |
| Stickers / emoji packs | `/v1/sticker-packs`, `/v1/stickers`, `/v1/emoji-packs` | Existing API supports platform pack management; animated TGS rendering and Telegram UI integration remain open. |
| Stars / gifts / Premium | `/v1/gifts`, `/v1/ledger`, platform routes | Internal ZXERGRAM entitlements/credits only; not Telegram Stars, Fragment, or cash-out. |
| Push / devices | `/v1/devices` and FCM outbox | Push provider integration and runtime registration need validation on real devices. |
| Realtime / typing | `GET /v1/realtime` | Current process-local fan-out is prototype-only; production requires durable replay cursors and distributed delivery. |

## Build baseline added on the migration branch

- `scripts/apply-zxergram-android-branding.py` applies `com.zxergram.app` and the ZXERGRAM / ZXERGRAM Dev app labels to the pinned source checkout.
- `.github/workflows/zxergram-upstream-audit.yml` initializes the submodule, verifies its exact commit and GPL notice, inventories Telegram coupling, applies the branding overlay in the CI workspace, and attempts a compile-only upstream Android build.
- The CI workflow intentionally does not publish an APK. The source still contains Telegram authentication and MTProto; a branded build would otherwise be misleading and could send users to Telegram infrastructure.
- The audit is a static inventory, not proof of network isolation. Runtime traffic capture and endpoint replacement remain mandatory.

## Current implementation boundary

The migration branch now contains reproducible groundwork and an explicit ZXERGRAM endpoint map. It still does **not** make the official Telegram app use the ZXERGRAM API. The Compose client already calls several of these ZXERGRAM endpoints, but its screens are not the requested preserved Telegram UI. The next engineering task is the service/domain adapter layer inside the upstream application, starting with authentication and account/session state, then conversations/messages, then media and realtime. Each adapter must be tested against the existing API before the corresponding Telegram-bound path is removed.


## First adapter implementation added

The migration branch now includes `apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/auth/ZxergramAuthGateway.kt`. It implements ZXERGRAM phone + administrator-issued code verification, refresh, and logout; enforces HTTPS and input validation; and delegates encrypted token persistence to a `SessionStore` abstraction. The gateway matches the Fastify response field `expiresIn`.

This is a service-layer implementation only. It is not yet a Gradle-integrated module, is not wired to upstream `LoginActivity` or `UserConfig`, and does not establish that Telegram networking has been removed. The Android Keystore-backed `SessionStore` is now present. The next required step is to integrate the gateway into the upstream account/session lifecycle without changing the existing UI, then add end-to-end auth contract tests.


## Adapter staged into the actual upstream build

The branding overlay now copies `apps/telegram-android-adapter` into the pinned Telegram Android checkout as `ZXERGRAMAdapter`, includes it in upstream `settings.gradle`, and adds it as a dependency of `TMessagesProj_App`. The adapter library uses minSdk 23 to remain compatible with the upstream app's current minimum API level. This means the upstream compile-only CI target now attempts to compile the adapter in the same Gradle build as the preserved Telegram Android app, rather than only compiling it as a separate prototype dependency.

This is still **build integration, not runtime integration**: upstream `LoginActivity` and `UserConfig` are unchanged, the login UI still uses Telegram's own auth/network path, and the adapter is not yet invoked by the upstream application. The workflow must pass before this integration is considered build-verified.

## Administrator-provisioned account credentials

The login model is intentionally not an SMS or Telegram-style user-requested OTP flow:

1. An administrator signs in to the ZXERGRAM management panel.
2. The administrator enters a user's E.164 phone number, chooses an eight-digit activation code, and sets its validity (1–168 hours; 24 hours by default).
3. The API creates a pending_activation account and stores only a keyed hash of the code. The raw code remains in the admin's form/result so it can be delivered directly to the intended user.
4. The user enters the supplied phone number and code in the Android app. POST /v1/auth/verify-code consumes the code once and activates the account.
5. Administrators can reset a user's code from the panel. Resetting consumes older outstanding codes and revokes existing refresh sessions.

The legacy self-service /v1/auth/request-code route and admin OTP queue have been removed from this branch. Migration 023_user_scoped_activation_codes.sql removes the old global code-hash uniqueness constraint because verification is scoped to the user's account. The migration runner explicitly includes migration 023.


## ZXERGRAM-native adapter expansion

The Android adapter now carries a canonical `ZxergramAccount` in the verified session response. The Android Keystore store encrypts the complete session payload—access token, refresh token, expiry, and account identity—as one AES-GCM ciphertext. Refresh-token rotation preserves the verified account identity because the refresh endpoint intentionally returns tokens only.

The adapter also includes `ZxergramMessagingGateway`, using OkHttp and the ZXERGRAM bearer token for:
- Conversation inbox and paginated message history.
- Text send/edit/delete and read receipts.
- Message reaction retrieval/add/remove.

The gateway maps API JSON into ZXERGRAM-owned Kotlin data models. It deliberately does not convert them into Telegram TL objects or write Telegram's local account database. This is a service boundary only; the upstream Telegram controllers are not yet wired to these models.

## Login lifecycle integration finding

At the pinned upstream revision, `LoginActivity.onAuthSuccess` is not a generic app-login callback. It:
- Assigns the identity to `ConnectionsManager`.
- Clears and writes `UserConfig` and `MessagesStorage`.
- Calls Telegram controller/config loaders, including DC settings and app/browser configuration.
- Finishes into a UI whose dialogs, chats, profiles, and other data sources still assume MTProto.

Therefore the ZXERGRAM gateway must not call `onAuthSuccess` with a fabricated `TLRPC.User` or `TL_auth_authorization`. That would create a false Telegram session and trigger Telegram network traffic. The correct next architecture step is a separate ZXERGRAM account/session host and native screen-controller/data-source seam, then progressively bind the preserved UI screens to the ZXERGRAM messaging models. The existing Compose prototype is not a substitute for this native UI work.

## Authentication hardening

- Management-panel password login is restricted to `admin` and `owner` roles; ordinary users use only administrator-issued phone/code credentials.
- The API centralizes E.164 and eight-digit activation-code validation, HMAC hashing, and constant-time digest comparison.
- Activation-code unit tests cover phone/code validation, HMAC behavior, fixed-length comparisons, and privileged-role boundaries.
- An ordinary admin can manage regular user accounts; only the owner can suspend, reactivate, or rotate credentials for admin/owner accounts.
- Suspending an account revokes its refresh sessions in the same database transaction.
- Code verification returns the canonical server-side display name, not a caller-supplied value for an already active account.

CI workflows have been queued, but the latest GitHub Actions job records show `runner_id = 0`, no steps, and completion within seconds. That indicates the jobs did not acquire a hosted runner; it is not evidence that the source build or tests passed or failed. Re-run/runner availability is still required for real build verification.


The authentication seam now also includes `ZxergramSessionCoordinator`: it exposes the verified ZXERGRAM account, proactively refreshes the access token shortly before expiry, and delegates logout to the ZXERGRAM refresh-session revocation endpoint. Token lifetime and issue time are encrypted with the rest of the session payload. This coordinator is intentionally independent of Telegram account state.

## Native screen integration findings (pinned upstream revision)

A source inspection of the pinned Telegram Android revision confirms that preserving the existing screens is not a one-line controller swap:

- `DialogsActivity.onFragmentCreate()` triggers Telegram dialog loading, stories, pinned dialogs, and account-scoped controller state. Its adapters read `TLRPC.Dialog` and `MessagesController` collections directly.
- `ChatActivity.onFragmentCreate()` resolves users/chats through `MessagesController`, then loads history with Telegram message identifiers and `MessageObject` instances. Sending, typing, read state, edits, deletes, media, and many secondary actions call Telegram controllers/helpers directly.
- Therefore, injecting ZXERGRAM JSON into Telegram `UserConfig`, `MessagesStorage`, `TLRPC`, or MTProto is not a safe bridge. It would create a false Telegram account and allow accidental Telegram network traffic.
- The new `ZxergramNativeMessagingRepository` is the first isolated async seam for the preserved UI. It exposes ZXERGRAM-native models and callbacks, handles token refresh, and owns realtime socket cleanup. It is not yet consumed by either upstream screen.

### Required migration sequence

1. Introduce a ZXERGRAM account/session host and make it the app entry route after login, without initializing Telegram account networking.
2. Extract inbox row presentation from Telegram's `DialogsActivity` into a data-source-neutral adapter while retaining its view/layout/theme components; supply ZXERGRAM conversation rows from the repository.
3. Extract chat timeline presentation from `ChatActivity` from Telegram `MessageObject`/controller dependencies; bind it to ZXERGRAM message pages and repository actions.
4. Replace remaining Telegram-specific menus, search, contacts, media, notifications, calls, stickers, and premium/economy entry points in staged slices.
5. Add runtime network-isolation tests that fail if the ZXERGRAM build contacts Telegram API/DC endpoints.

The repository bridge and upstream source analysis are groundwork, not a claim that steps 1–3 are complete. Until the screen data-source extraction is implemented and tested, the Telegram UI cannot safely be presented as a ZXERGRAM client.


## Independent native host implementation

A ZXERGRAM-owned `ZxergramNativeHostActivity` now exists in the adapter module and is registered as a non-exported Activity. It restores the encrypted session, routes unauthenticated users to the administrator-issued phone/code login, loads the inbox, searches users, creates direct conversations, opens message history, sends text messages, and marks conversations read. It uses only ZXERGRAM auth/messaging gateways and does not initialize Telegram account state.

This host is deliberately a separate integration harness, not a claim that the preserved Telegram UI has been migrated. The CI branding overlay now redirects the enabled Telegram launcher alias to this host, but that routing has not yet been verified in a successfully built APK or on a device. Its simple native views do not satisfy the final Telegram-UI-preservation requirement. The next step is to extract the upstream inbox/chat presentation from Telegram-specific data types and bind those same screens to the ZXERGRAM repository, after a reliable Android build is available.


## Native host: group creation

The standalone host now supports selecting multiple search results and creating a group conversation with an optional title, as well as creating a direct conversation when exactly one person is selected. This exercises the existing authenticated `POST /v1/conversations` API contract. It remains a temporary native integration harness and does not change the Telegram UI migration boundary described above.


## Native host realtime wiring

The independent host now authenticates a WSS connection to `GET /v1/realtime` after a ZXERGRAM session is available. Message-created, edited, deleted and conversation-read events refresh the active conversation or inbox. The host closes the socket on logout and Activity destruction and retries connection when the Activity resumes after a dropped socket. This currently relies on the API's in-process socket fan-out and is not durable or horizontally distributed.


## First genuine Telegram UI component reused by the ZXERGRAM host

The adapter Gradle module now depends on the pinned upstream `:TMessagesProj` project, and `ZxergramNativeHostActivity` uses Telegram's own `org.telegram.ui.ActionBar.ActionBar` for the inbox, chat, new-conversation and configuration/error headers. This is a real upstream UI widget, not a Compose imitation. The screen data, authentication and navigation remain ZXERGRAM-owned; the host does not create `TLRPC` users or initialize `ConnectionsManager`.

The host now uses upstream Telegram `RecyclerListView`/`SelectionAdapter` for inbox and chat history and `EditTextBoldCursor` for the composer. ZXERGRAM DTOs remain separate from Telegram protocol state. The message bubble rendering and complete contextual menus, gestures, and navigation are still not pixel-identical to Telegram's original `ChatActivity`. The upstream `DialogCell` itself accepts `TLRPC.Dialog` / `MessageObject`, so it cannot safely be fed fabricated Telegram models; a ZXERGRAM-native row adapter using the same upstream theme, avatar and layout primitives is required.


## ZXERGRAM-native inbox row using upstream Telegram UI primitives

The native host now renders conversation entries with `ZxergramDialogRow`. This row is owned by ZXERGRAM and consumes only the ZXERGRAM conversation title, preview and stable identifier. Its avatar is rendered by the pinned upstream `AvatarDrawable`, and its pressed state uses Telegram's `Theme.createSelectorDrawable`. The row does not construct or depend on `TLRPC`, `MessageObject`, or Telegram's `DialogCell`.

This preserves the visual language and actual upstream avatar/selection primitives without inventing Telegram account models. It is an incremental adapter, not yet a pixel-identical replacement for `DialogCell`: unread counters, message status, timestamps, swipe actions, context menus and the complete native dialog-list behavior still need to be migrated to ZXERGRAM-owned state.


## Telegram-native list, composer, and private attachments

The ZXERGRAM host now uses the pinned upstream `RecyclerListView` and `SelectionAdapter` for both inbox and chat history, while binding only ZXERGRAM DTOs. Chat pagination requests older pages with the backend's `created_at` cursor and restores the first visible item offset after prepending. Incoming realtime message events update the current adapter in place, preserving the composer and screen state. The composer uses Telegram's `EditTextBoldCursor` widget; it does not instantiate `ChatActivityEnterView`, which is tightly coupled to a real Telegram `ChatActivity` fragment and account lifecycle.

Private attachment support is now wired end-to-end at the API boundary:
- Android's document picker accepts the backend's supported image, video and audio types up to 25 MB.
- The API issues a short-lived signed object-storage upload URL. The bearer token is sent only to the ZXERGRAM API, never to object storage.
- The app uploads the bytes with the required content type, completes the media intent, sends a message and attaches the uploaded media ID.
- Attachment taps request a fresh short-lived, authenticated download URL and enqueue the file in Android DownloadManager with a completion notification.
- Both upload and download URLs are required to use HTTPS.

The host and static contract verifier now cover these routes and UI entry points. This is not yet a full Telegram media experience: inline thumbnail rendering, playback, download manager integration, retries, upload progress, and media lifecycle cleanup remain. The full Telegram `ChatActivity` bubble rendering, native contextual menu/gesture parity, navigation and animations are also not migrated. A Telegram `ChatMessageCell` requires `MessageObject` and Telegram account/controller state, so it must not be instantiated with fabricated protocol objects before a presentation-only boundary is designed and verified.


## Telegram-native inbox and chat chrome refinement

The independent ZXERGRAM host now uses the pinned Telegram ActionBar with native action-menu items for conversation search, new chat, sticker management and logout. Search filters the already-loaded ZXERGRAM conversation DTOs without querying or initializing Telegram controllers. The chat header now uses Telegram's own back-arrow resource and ActionBar navigation rather than a separate imitation back button.

Inbox rows show the last-message time, and text message bubbles now use a compact two-line Telegram-style layout with a timestamp footer. Attachment names render on a real new line. The contract checker now guards these UI behaviors.

This is still not the full original DialogsActivity / ChatActivity: Telegram's upstream cells and controllers consume TLRPC.Dialog, MessageObject, and Telegram account state. The ZXERGRAM screens continue to use separate API models to avoid creating a fake Telegram session. A pixel-faithful migration still requires extracting/refactoring those upstream screen data sources and then validating the resulting build on a device.


## Account profile, notifications and message forwarding

The ZXERGRAM native host now exposes an account screen backed by dedicated profile routes:
- `GET /v1/me/profile` returns the signed-in user's public profile fields and ZXERGRAM badges.
- `PATCH /v1/me/profile` allows the account owner to update their display name and unique username. Username collisions return HTTP 409; phone number, role and badges are not user-editable.
- `GET /v1/users/:id` returns a limited public profile without exposing the phone number.

The inbox menu also opens a notification center backed by the existing per-user `app_notifications` records. It shows read/unread state and marks a notification read through the authenticated owner-scoped endpoint.

Message context actions now include forwarding to another conversation. The API verifies that the sender can view the source message, belongs to the destination conversation, and has permission to post in a destination channel before inserting a new message with `forwarded_from_message_id`. The current first pass forwards text content; media/sticker forwarding and original-sender attribution in the UI remain future work.

These additions have source-level contract checks. They have not yet passed a complete Android Gradle build or device test, and the repository's latest GitHub Actions attempts returned failure without retrievable job logs. They must not be described as a verified release.


## Native event center and personal reminders

The native host now includes an events screen backed by the existing ZXERGRAM platform event API. Signed-in users can review upcoming events and set or remove a personal reminder for an event. Reminder changes are scoped to the authenticated account and use the server's event start time by default. This is wired to the existing event/reminder endpoints; delivery still depends on the reminder-dispatch worker being deployed and scheduled in the production environment.


## Pinned messages and navigation race protection

The native conversation screen now loads the conversation's pinned message, displays a compact pinned-message banner, and offers pin/unpin actions from a message's long-press menu. Pin and unpin realtime events refresh the banner for open conversations.

A follow-up contract review also found and removed a duplicate Fastify registration for the message-forward endpoint. The remaining endpoint is the destination-scoped implementation: the caller must be a member of both the source and destination conversations, and destination channel posting permission is checked before insertion. The Android gateway now matches that exact request shape. A static contract guard requires the forward endpoint to be registered exactly once.

Profile, event and notification screens now carry a navigation generation token. An API response that returns after the user has navigated elsewhere is ignored instead of replacing the newer screen.


## Live read receipts and native chat pinning

When a new message arrives over the ZXERGRAM realtime socket while its conversation is already open, the Android host now submits a read receipt immediately. This complements the existing initial-history read marking and read-count refresh, so messages received during an active chat are not left unread merely because the user did not reopen the screen.


## Unread inbox, notification bulk actions and progression

The conversation-list API now returns a per-account unread message count derived from read receipts. The native Telegram-style conversation rows render that count (capped visually at 99+), while opening a conversation continues to submit read receipts.

The notification inbox now supports marking all of the signed-in user's unread notifications as read in one authenticated request. The Android screen only offers this action when unread notifications exist and refreshes the list after success.

The account screen also fetches the platform progression endpoint and displays the account's total XP, whether the level is manually locked, and XP remaining to the next level. These values come from the server rather than local client calculations.


## Native wallet and privileged store

The Telegram-style inbox menu opens a scrollable wallet and store backed by ZXERGRAM's authenticated API. It displays Stars balance and ledger entries, active Premium status, gifts, and the server-configured Stars/Premium catalogs. USD prices are display metadata only.

Ordinary members can inspect the catalogs but cannot purchase. The Android controls are disabled for members, and the API independently checks the current database role and returns 403 for member purchase requests. Only owner/admin accounts can activate the privileged actions: selecting a Stars package grants its configured internal Stars amount immediately; selecting a Premium plan activates that entitlement immediately. No payment gateway, card checkout, app-store billing, or external payment is involved.

Stars grants and Premium activation use idempotency keys and database transactions. Admin catalog creation/edits and privileged grants write audit events in the same transaction as the underlying mutation. These source-level contracts still require live database and runtime validation.


## Native marketplace and manual-review requests

The inbox menu also exposes a ZXERGRAM marketplace screen for available usernames, vanity-number assets and gifts. The Android gateway loads only assets marked available by the server. A user can submit a reservation/order request; the server atomically reserves the asset and returns a pending-review order ID. The UI explicitly states that no payment or asset transfer occurs at this stage and that an administrator must review the request.

The wallet and marketplace are read/request surfaces only. No live payment gateway, user-to-user Stars transfer, or automatic asset delivery is claimed by this implementation.


## Launcher routing and exported-component hardening

- The CI branding overlay redirects the upstream launcher aliases from Telegram's `LaunchActivity` to `ZxergramNativeHostActivity`, so the installed app's launcher entry opens the independent ZXERGRAM login/session flow rather than Telegram sign-in.
- The ZXERGRAM host Activity itself is now non-exported. It is reachable through the app's own launcher alias, reducing exposure to arbitrary external Activity launches.
- This is a startup integration into the Telegram-derived app shell, not yet a replacement of Telegram's original `DialogsActivity` and `ChatActivity` with ZXERGRAM-backed data. The current native host remains a separate UI surface using Telegram UI primitives.
- The overlay still must be exercised by the upstream submodule build before this routing is considered validated. No successful Android build or APK is claimed.



## Device-session revocation hardening

- Access JWTs now carry the database refresh-session ID (sid). Every authenticated HTTP request verifies that the referenced session still exists, belongs to the account, is unrevoked, and has not expired.
- Refresh-token rotation creates the replacement session first and issues the new access token against that new session ID; the previous access token becomes invalid after rotation.
- The active-session list identifies the current device. Revoking the current device exits the local app; revoking another device invalidates its access token as well as its refresh token.
- Realtime sockets are tracked by session ID and closed when that session is revoked, including revoke-all. This prevents a revoked device from continuing to use an already-open WebSocket.
- The Android session screen shows the current device and handles its revocation explicitly.
- The Stars gateway/API contract was aligned to select a catalog packageId; its snapshot now carries the Stars package catalog model. This also fixes the malformed source separator and string newline in the Kotlin gateway.
- Static API contract checks now assert session-bound JWTs, current-device metadata, realtime socket closure and atomic catalog audit events.

These are committed source changes. The latest GitHub Actions runner issue still prevents compile/runtime verification; no passing build or release APK is claimed.


## Direct-chat block enforcement hardening (2026-12-08)

- Blocking a user now applies consistently to direct-message edits and new reactions as well as message sends, forwards, sticker sends, and typing events.
- Direct-call block state is rechecked when accepting a call and before relaying every WebRTC signaling message, so a call cannot continue negotiating after either participant blocks the other.
- Call accept/close/signaling routes now validate call IDs as UUIDs instead of allowing malformed IDs to reach SQL casts.
- The API contract verifier asserts the additional message/reaction and call-lifecycle guards.
- This remains signaling-level call protection; actual audio/video media transport still requires a deployed STUN/TURN/WebRTC client and was not validated by these changes.
