# ZXERGRAM adapter for the native Telegram Android UI

This module is a service boundary for the Telegram-UI-preserving migration. It is separate from the Compose prototype. It now compiles against the pinned `:TMessagesProj` module so the ZXERGRAM host can reuse genuine Telegram Android UI widgets without creating Telegram account state.

## Native ZXERGRAM login entry

`ZxergramLoginActivity` is now a real Android Activity in this library. It provides the requested phone + administrator-issued eight-digit activation-code flow, validates both fields, performs authentication off the UI thread, stores the session through Android Keystore AES-GCM, and returns the verified account ID, phone, display name, and role as Activity result extras.

Launch it from the eventual ZXERGRAM native host with an HTTPS API base URL:

```kotlin
startActivityForResult(
    Intent(this, ZxergramLoginActivity::class.java)
        .putExtra(ZxergramLoginActivity.EXTRA_API_BASE_URL, "https://api.example.com")
)
```

The host must declare Internet permission. On first launch, the native host asks for the deployed HTTPS API base URL and stores it in private app preferences; no insecure HTTP fallback exists. The URL can be supplied in application metadata or an explicit launch intent to preconfigure managed builds. The activity is non-exported. It does not offer a request-code button, send SMS, or contact Telegram for verification.

**Important integration boundary:** successful login deliberately does not launch Telegram `LoginActivity` or `LaunchActivity`. Those paths create Telegram account state and MTProto connections. The ZXERGRAM native host consumes the stored session and routes to screens backed by `ZxergramMessagingGateway`.

## ZXERGRAM native host milestone

`ZxergramNativeHostActivity` is registered in the adapter manifest and provides an independent native host flow:
- Restores the encrypted ZXERGRAM session and opens the inbox.
- Opens the administrator-issued phone/code login when no session exists.
- Loads the signed-in user's conversations from the ZXERGRAM API.
- Searches users and creates direct conversations.
- Opens message history, sends messages, and marks conversations read.
- Selects private images, videos, and audio files through Android's document picker, uploads them to object storage using short-lived signed URLs, attaches them to a message, and opens authorized short-lived download URLs.
- Records in-chat AAC voice messages after runtime microphone permission, uploads the M4A file through the same short-lived private-media flow, attaches it to a ZXERGRAM message, and removes the temporary recording after upload.
- Plays attached audio messages inline using Android MediaPlayer and the authorized short-lived HTTPS download URL; the active player is released on completion, replacement, and Activity destruction.
- Loads older message pages using the API's timestamp cursor while preserving the visible scroll position.
- Applies incoming realtime message changes to the current list without rebuilding the chat screen or discarding the composer.
- Long-presses messages to add a heart reaction, edit your own message, or confirm deletion of your own message.
- Replies to an existing message from the composer and lets the user clear the selected reply before sending.
- Logs out through the ZXERGRAM auth gateway.

This host deliberately does not launch Telegram's `LoginActivity` or `LaunchActivity`. The CI branding overlay redirects the upstream enabled launcher alias to this ZXERGRAM host rather than opening Telegram's `LaunchActivity`. The host is exported only to support that same-app launcher alias; the login Activity remains non-exported. This launcher routing has not yet been verified in a built APK or on a device. It uses Telegram Android's real `ActionBar` widget for native screen headers. The inbox rows now use a ZXERGRAM-owned row view built with Telegram's `AvatarDrawable` and pressed-state selector, while consuming only ZXERGRAM conversation data. Both the inbox and message history are now backed by Telegram's native `RecyclerListView` and `SelectionAdapter` scrolling/selection infrastructure, with adapters binding ZXERGRAM DTOs directly (not fabricated TL objects). The message composer also uses Telegram's `EditTextBoldCursor` widget. It does not claim to reproduce the full Telegram UI. The preserved Telegram screens still need a proper account/data-source bridge, and the host has not yet been device-tested or build-verified.

## Authentication gateway

`ZxergramAuthGateway.kt` implements ZXERGRAM-owned HTTP calls:
- `POST /v1/auth/verify-code`
- `POST /v1/auth/refresh`
- `POST /v1/auth/logout`

It rejects non-HTTPS base URLs, validates E.164 phone numbers and eight-digit activation codes, parses the canonical server-side account object, surfaces non-2xx errors, and clears local session material on rejected/malformed refresh responses.

The administrator provisions the phone and code in the management panel. The user enters both in the app. No SMS, Telegram OTP, or user-triggered code request is involved.

## Session security

`AndroidKeystoreSessionStore` encrypts the complete session payload—including tokens, account identity, token lifetime, and issue time—with a non-exportable Android Keystore AES-GCM key. The ciphertext and IV are stored in private SharedPreferences. Corrupt or partial state is cleared. Tokens are never logged.

`ZxergramSessionCoordinator` exposes the verified account, obtains a valid access token, and proactively rotates it shortly before expiry. Device-level backup/restore and supported-device testing remain release gates.

## Messaging gateway

`ZxergramMessagingGateway.kt` uses HTTPS + bearer ZXERGRAM sessions for:
- Conversation inbox and paginated message history.
- User search and direct/group conversation creation.
- Sending, editing, and deleting the signed-in user's messages.
- Read receipts.
- Fetching, adding, and removing message reactions through authenticated API routes; the chat now renders reaction counts and lets the signed-in user remove their own reaction from the inline summary.
- Loading installed sticker packs in the native chat picker and sending a sticker message through a server-authorized endpoint; the API verifies that the sticker is ready and the sender owns, installed, or can access its published public pack.

Sticker messages currently render as a tappable placeholder in chat. Tapping requests a short-lived signed sticker URL; native animated TGS playback and inline previews are not implemented yet.

It maps JSON into ZXERGRAM-owned models and never converts them into Telegram TL objects or writes Telegram's local account database. Native Telegram screens/controllers have not yet been switched to consume these models.

`ZxergramNativeMessagingRepository.kt` now provides an asynchronous, token-refreshing facade for native UI controllers. It exposes inbox, message history, send/edit/delete, read markers, reactions, and realtime connection operations using ZXERGRAM-owned models only. The Android host must supply a callback executor bound to its UI thread and close the repository with its lifecycle. Closing the repository rejects new work, shuts down its I/O executor, and closes tracked realtime sockets. This is the intended seam for replacing Telegram data-controller calls screen by screen; it is not yet wired into upstream `DialogsActivity` or `ChatActivity`.

## Sticker packs (native management milestone)

`ZxergramStickerGateway.kt` talks only to ZXERGRAM sticker endpoints. It supports creating packs, listing owned/installed/public packs, inspecting pack metadata, uploading `.tgs` files through short-lived signed HTTPS URLs, server-side completion/validation, deleting stickers, publishing packs, installing/uninstalling packs, and requesting authorized sticker download URLs.

The Persian native sticker manager supports:
- Creating a pack and uploading TGS files.
- Publishing a completed pack.
- Searching public packs and installing or uninstalling them.
- Viewing the user's own packs and installed packs in the chat sticker picker.
- Sending a selected sticker through the ZXERGRAM messaging API.

The API verifies that a sticker is ready and accessible to the sender. When a sticker from a private pack is sent into a conversation, only members of a conversation containing that live sticker message can retrieve its short-lived download URL; the pack itself is not made public.

Sticker messages render inline using Telegram Android's native `RLottieImageView` / `RLottieDrawable` engine. The client obtains a short-lived signed HTTPS URL, downloads the bounded TGS gzip object without redirects, limits decompressed JSON to 2 MiB, checks animation metadata, and caches the JSON in app-private storage. The cache is isolated by account, cleared on logout, and capped at 64 MiB with least-recently-used file pruning. The renderer is wired into the native host's message rows; device playback and performance still require a successful Android build and runtime testing. Emoji-to-sticker assignment and the requested verified `Zesticker` bot interface remain unfinished.

## Realtime gateway

`ZxergramRealtimeGateway.kt` opens the authenticated `wss://…/v1/realtime` socket using the bearer token header (never a query-string token). It forwards JSON events to a listener and supports membership-checked `typing.start` / `typing.stop` events. The caller owns the socket lifecycle and must refresh/reconnect after session expiry. The server currently keeps live sockets and presence in process memory, so events are not durable and multi-instance delivery is not guaranteed.

## What remains incomplete

- The launcher alias and login routing are wired in the integrated app manifest, but still need verification in a built APK and on a physical device.
- The host reuses Telegram's `ActionBar`, `RecyclerListView`, `SelectionAdapter`, `EditTextBoldCursor`, `AvatarDrawable`, `RLottieImageView`, and selector primitives. The bubble rendering, native chat menus, gesture details, and full navigation still need migration; this host is not yet a pixel-faithful replacement for Telegram's `ChatActivity`.
- Telegram-bound traffic elsewhere in upstream must be replaced and runtime network-isolation tested.
- The standalone Compose APK job has passed; the integrated Telegram-root build is being compiled in hosted CI and is not yet verified.
- This module is not a production-ready standalone messenger or release APK.


Message rows now fetch and display per-message reaction summaries on demand, support all eight server-allowed emoji reactions, and allow removing the user's own reaction by tapping the summary. A chat-header search action searches the currently loaded message history and jumps to the last matching result; it does not claim to search unloaded server history. Reaction lookups use a separate bounded worker pool so opening a chat does not serialize those requests ahead of message sends. Audio recording, playback, temporary files, and media players are also released on Activity destruction.\n\nThe native host also opens the authenticated ZXERGRAM WebSocket after login. Incoming message-created, message-edited, message-deleted and read-receipt events refresh the active chat or inbox. The socket is closed on logout and Activity destruction. This uses the current API's process-local realtime fan-out; it is not durable multi-instance delivery.
