#!/usr/bin/env python3
"""Static contract checks between the ZXERGRAM Android adapter and Fastify API.

This is deliberately not a replacement for Kotlin compilation or API integration
tests. It catches accidental route/field drift even when hosted CI is unavailable.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
API = ROOT / "apps/api/src/server.ts"
PROFILE_API = ROOT / "apps/api/src/routes/profile.ts"
PLATFORM_API = ROOT / "apps/api/src/routes/platform.ts"
MEDIA_API = ROOT / "apps/api/src/routes/media.ts"
ADAPTER = ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter"
HOST = ADAPTER / "host/ZxergramNativeHostActivity.kt"
AUTH = ADAPTER / "auth/ZxergramAuthGateway.kt"
MESSAGING = ADAPTER / "messaging/ZxergramMessagingGateway.kt"
REALTIME = ADAPTER / "messaging/ZxergramRealtimeGateway.kt"
PROFILE = ADAPTER / "profile/ZxergramProfileGateway.kt"
NOTIFICATIONS = ADAPTER / "notifications/ZxergramNotificationGateway.kt"
EVENTS = ADAPTER / "events/ZxergramEventGateway.kt"
WALLET = ADAPTER / "wallet/ZxergramWalletGateway.kt"
STICKERS = ADAPTER / "messaging/ZxergramStickerGateway.kt"
MEDIA = ADAPTER / "messaging/ZxergramMediaGateway.kt"
MANIFEST = ROOT / "apps/telegram-android-adapter/src/main/AndroidManifest.xml"
MODULE_GRADLE = ROOT / "apps/telegram-android-adapter/build.gradle.kts"
UPSTREAM_RLOTTIE = ROOT / "vendor/telegram-android/TMessagesProj/src/main/java/org/telegram/ui/Components/RLottieDrawable.java"
UPSTREAM_RLOTTIE_VIEW = ROOT / "vendor/telegram-android/TMessagesProj/src/main/java/org/telegram/ui/Components/RLottieImageView.java"
APP_MANIFEST = ROOT / "apps/zxergram-telegram-app/src/main/AndroidManifest.xml"
APP_GRADLE = ROOT / "apps/zxergram-telegram-app/build.gradle"
APP_APPLICATION = ROOT / "apps/zxergram-telegram-app/src/main/java/com/zxergram/app/ZxergramApplication.java"
BUILD_WIRING = ROOT / "scripts/prepare-zxergram-telegram-build.py"


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def main() -> int:
    sources = {
        "Fastify API": API,
        "profile API": PROFILE_API,
        "platform API": PLATFORM_API,
        "private media API": MEDIA_API,
        "native host": HOST,
        "auth gateway": AUTH,
        "messaging gateway": MESSAGING,
        "realtime gateway": REALTIME,
        "profile gateway": PROFILE,
        "notification gateway": NOTIFICATIONS,
        "events gateway": EVENTS,
        "wallet gateway": WALLET,
        "sticker gateway": STICKERS,
        "private media gateway": MEDIA,
        "adapter manifest": MANIFEST,
        "adapter Gradle module": MODULE_GRADLE,
        "pinned Telegram RLottie drawable": UPSTREAM_RLOTTIE,
        "pinned Telegram RLottie image view": UPSTREAM_RLOTTIE_VIEW,
        "ZXERGRAM launcher manifest": APP_MANIFEST,
        "ZXERGRAM app Gradle module": APP_GRADLE,
        "ZXERGRAM application class": APP_APPLICATION,
        "Telegram Gradle wiring script": BUILD_WIRING,
    }
    missing = [f"{name}: {path}" for name, path in sources.items() if not path.is_file()]
    require(not missing, "Missing source files:\n" + "\n".join(missing))

    api = API.read_text(encoding="utf-8")
    profile_api = PROFILE_API.read_text(encoding="utf-8")
    platform_api = PLATFORM_API.read_text(encoding="utf-8")
    media_api = MEDIA_API.read_text(encoding="utf-8")
    host = HOST.read_text(encoding="utf-8")
    auth = AUTH.read_text(encoding="utf-8")
    messaging = MESSAGING.read_text(encoding="utf-8")
    realtime = REALTIME.read_text(encoding="utf-8")
    profile = PROFILE.read_text(encoding="utf-8")
    notifications = NOTIFICATIONS.read_text(encoding="utf-8")
    events = EVENTS.read_text(encoding="utf-8")
    wallet = WALLET.read_text(encoding="utf-8")
    stickers = STICKERS.read_text(encoding="utf-8")
    media = MEDIA.read_text(encoding="utf-8")
    manifest = MANIFEST.read_text(encoding="utf-8")
    module_gradle = MODULE_GRADLE.read_text(encoding="utf-8")
    upstream_rlottie = UPSTREAM_RLOTTIE.read_text(encoding="utf-8")
    upstream_rlottie_view = UPSTREAM_RLOTTIE_VIEW.read_text(encoding="utf-8")
    app_manifest = APP_MANIFEST.read_text(encoding="utf-8")
    app_gradle = APP_GRADLE.read_text(encoding="utf-8")
    app_application = APP_APPLICATION.read_text(encoding="utf-8")
    build_wiring = BUILD_WIRING.read_text(encoding="utf-8")

    auth_routes = [
        "/v1/auth/verify-code",
        "/v1/auth/refresh",
        "/v1/auth/logout",
    ]
    api_routes = [
        "/v1/users/search",
        "/v1/conversations",
        "/v1/conversations/:id/messages",
        "/v1/conversations/:id/messages/:messageId",
        "/v1/conversations/:id/read",
        "/v1/messages/:messageId/reactions",
        "/v1/realtime",
    ]
    for route in auth_routes:
        require(route in api and route in auth, f"Auth route missing or drifted: {route}")

    for route in api_routes:
        require(route in api, f"Fastify API route missing: {route}")

    require("beforeId?: string" in api and "m.created_at, m.id" in api and
            "Boolean(before) !== Boolean(beforeId)" in api,
            "Message history must use a validated composite timestamp/UUID cursor")
    require('append("&beforeId=")' in messaging and
            'var beforeId: String? = null' in host and
            host.count('beforeId = items.firstOrNull()?.id') == 4 and
            'val cursorId = adapter.beforeId ?: return' in host and
            re.search(r'gateway\.messages\([\s\S]{0,500}\bcursorId\b', host) and
            'adapter.items.firstOrNull()?.id' not in host and
            '.distinctBy { it.id }' in host and
            'sortedWith(compareBy<com.zxergram.adapter.messaging.ZxergramMessage>' in host,
            "Android pagination must capture the timestamp/UUID cursor together before background I/O")

    gateway_routes = [
        "/v1/users/search",
        "/v1/conversations",
        "/v1/conversations/$conversationId/messages",
        "/v1/conversations/$conversationId/messages/$messageId",
        "/v1/conversations/$conversationId/read",
        "/v1/messages/$messageId/reactions",
    ]
    for route in gateway_routes:
        require(route in messaging, f"Android messaging gateway route missing: {route}")

    # Check response names that intentionally differ between SQL snake_case
    # rows and the API's JSON objects.
    for field in ("display_name", "conversation_id", "sender_id", "created_at", "edited_at"):
        require(field in api and field in messaging, f"Expected API/Android field mapping missing: {field}")
    require("expiresIn: 900" in api and 'optLong("expiresIn"' in auth,
            "Access-token expiry response field must stay aligned")
    require('optString("error")' in auth, "Auth gateway must parse Fastify's {error: ...} responses")

    for event in ("message.new", "message.updated", "message.deleted", "conversation.read"):
        require(event in api, f"API realtime event missing: {event}")
        require(event in host, f"Native host does not handle realtime event: {event}")
    require("activeMessageAdapter" in host and "activeMessageList" in host and
            "renderMessages(conversationId, adapter, list)" in host,
            "Realtime updates must refresh the existing native chat list without rebuilding the composer")

    require("fun parseRealtimeMessage(payload: JSONObject)" in messaging and
            "adapter.upsertRealtime(parsed)" in host and
            "adapter.removeRealtime(messageId)" in host,
            "Realtime message events must update or remove native rows without reloading the full history")
    require("adapter.upsertRealtime(sentMessage)" in host and
            "adapter.upsertRealtime(updatedMessage)" in host and
            "adapter.removeRealtime(message.id)" in host,
            "Successful send, edit and delete actions must update the visible message adapter directly")

    require("scheduleTyping(conversationId)" in host and
            "stopTyping(conversationId)" in host and
            "sendTypingStart(socket, conversationId)" in host and
            "sendTypingStop(socket, conversationId)" in host,
            "Native composer must send bounded typing start/stop events over the ZXERGRAM realtime socket")
    require('type == "typing.start" || type == "typing.stop"' in host and
            "updateTypingIndicator()" in host and
            "در حال نوشتن" in host and
            '["typing.start", "typing.stop"]' in api,
            "Incoming typing events must display and clear the native typing indicator")

    require(host.count("override fun onDestroy()") == 1 and
            "main.removeCallbacks(typingStopRunnable)" in host,
            "Typing and realtime callbacks must share one correctly merged Activity lifecycle cleanup")

    require("markConversationReadAsync(conversationId)" in host and
            "private fun markConversationReadAsync(" in host and
            "if (type == \"message.new\") markConversationReadAsync(conversationId)" in host,
            "Incoming messages must be marked read when their conversation is already open")

    require("refreshReadReceipts(conversationId, adapter, list)" in host and
            "adapter.updateReadCounts(page.messages)" in host and
            "message.readByCount > 0" in host,
            "Conversation read events must refresh message receipt counts and render outgoing delivery ticks")

    require('"/v1/me/notifications/read-all"' in platform_api and
            '"/v1/me/notifications/read-all"' in notifications and
            "fun markAllRead(" in notifications and
            "notificationGateway.markAllRead(" in host and
            "خوانده‌شدن همه اعلان‌ها" in host,
            "Notification inbox must support account-scoped mark-all-read")

    require('unreadCount = optInt("unread_count")' in messaging and
            "val unreadCount: Int" in messaging and
            "conversation.unreadCount" in host and
            "unread_count = conversation.unreadCount.coerceAtLeast(0)" in host and
            "cell.setDialog(dialog)" in host,
            "Native conversation rows must display per-account unread message counts")

    require('"/v1/me/progression"' in profile and
            "fun progression(accessToken: String)" in profile and
            "data class ZxergramProgression(" in profile and
            "profileGateway.progression(token)" in host and
            "progress.xpRemaining" in host and
            "progress.totalXp" in host,
            "Native account profile must display server-backed XP and next-level progress")

    for route in ("/v1/me/stars", "/v1/me/premium", "/v1/me/gifts", "/v1/premium/plans"):
        require(route in api and route in wallet, f"Wallet API route missing or drifted: {route}")
    require('"/v1/marketplace/assets"' in api and
            '"/v1/marketplace/orders"' in api and
            'get("/v1/marketplace/assets", accessToken)' in wallet and
            '"/v1/marketplace/orders"' in wallet and
            "fun requestMarketplaceOrder(" in wallet and
            "walletGateway.marketplaceAssets(" in host and
            "walletGateway.requestMarketplaceOrder(" in host and
            'menu.addItem(9, "بازارچه")' in host and
            "ثبت درخواست و بررسی توسط مدیر" in host and
            "پرداخت در این مرحله انجام نمی‌شود" in host,
            "Marketplace must browse available assets and submit clearly pending admin-reviewed orders")

    require("class ZxergramWalletGateway" in wallet and
            'get("/v1/me/stars", accessToken)' in wallet and
            'get("/v1/me/premium", accessToken)' in wallet and
            'get("/v1/me/gifts", accessToken)' in wallet and
            'get("/v1/premium/plans", accessToken)' in wallet and
            "walletGateway.snapshot(" in host and
            "private fun showWallet()" in host and
            'menu.addItem(8, "کیف پول و پرمیوم")' in host and
            "wallet.starBalance()" in host and
            "wallet.premiumTitle()" in host and
            "wallet.giftItems()" in host and
            'wallet.plans.optJSONArray("plans")' in host and
            'wallet.starPackages.optJSONArray("packages")' in host and
            "wallet.recentTransactions()" in host and
            "ScrollView(this)" in host,
            "Native wallet must display Stars, Premium, gifts and plans in a scrollable screen")

    require("private fun showNewConversation()" in host and
            "val screenGeneration = ++auxiliaryScreenGeneration" in host and
            "screenGeneration != auxiliaryScreenGeneration" in host and
            "openChat(created.id, selectedName)" in host,
            "New-chat search and create callbacks must be scoped to the current screen generation")

    require("auxiliaryScreenGeneration" in host and
            "screenGeneration != auxiliaryScreenGeneration" in host and
            "auxiliaryScreenGeneration++" in host,
            "Profile, events and notification responses must not overwrite a newer screen")
    require("inboxLoadGeneration" in host and
            "val loadGeneration = ++inboxLoadGeneration" in host and
            "loadGeneration != inboxLoadGeneration" in host and
            "activeConversationId != null || isFinishing || isDestroyed" in host,
            "Stale inbox responses must not overwrite a newer navigation or inbox refresh")

    require(host.count("activeMessageAdapter !== adapter") >= 4 and
            host.count("activeMessageList !== list") >= 4 and
            "Stale chat history responses must not update a screen after navigation" not in host,
            "Chat history responses must be scoped to the currently displayed adapter and list")

    require('"/v1/realtime"' in realtime, "Realtime gateway endpoint is missing")
    require("scheduleRealtimeReconnect()" in host and
            "main.postDelayed(realtimeReconnect, delayMs)" in host and
            "realtimeReconnectAttempt" in host and
            "main.removeCallbacks(realtimeReconnect)" in host,
            "Native realtime session must reconnect with bounded backoff and cancel on logout/destroy")
    require("ZxergramLoginActivity" in manifest and "ZxergramNativeHostActivity" in manifest,
            "Login and native host Activities must be registered")
    require("ApplicationLoader.applicationContext = getApplicationContext();" in app_application and
            "ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());" in app_application and
            "ApplicationLoader.onCreate()" not in app_application and
            "ConnectionsManager" not in app_application and
            "LoginActivity" not in app_manifest and
            "LaunchActivity" not in app_manifest,
            "ZXERGRAM may bootstrap Telegram UI resources but must not start Telegram account/MTProto login services")
    require(re.search(r'android:name="com\.zxergram\.adapter\.host\.ZxergramNativeHostActivity"[\s\S]*?android:exported="false"', manifest) is not None,
            "Native host must remain non-exported; only the app's own launcher alias may expose the entry point")
    require("Redirected {alias_count} Telegram icon aliases" in
            (ROOT / "scripts/apply-zxergram-android-branding.py").read_text(encoding="utf-8"),
            "Build overlay must redirect Telegram launcher aliases to ZXERGRAM host")
    require("initializeGateways(serverBaseUrl)" in host and
            host.count("initializeGateways(serverBaseUrl)") == 1,
            "Native host must initialize its ZXERGRAM session exactly once on startup")
    require("showServerSetup()" in host and "isValidApiBaseUrl(" in host,
            "Native host must provide first-run HTTPS API configuration")
    require("CONFIG_API_URL" in host and "putString(CONFIG_API_URL" in host,
            "Configured ZXERGRAM API base URL must persist across launches")
    require("initializeGateways(candidate)" in host and "EXTRA_API_BASE_URL, serverBaseUrl" in host,
            "Login and messaging gateways must use the configured ZXERGRAM API URL")
    require('"/v1/me/profile"' in profile_api and
            '"/v1/users/:id"' in profile_api and
            'username_already_taken' in profile_api and
            'app.register(profileRoutes, { pool, authenticate });' in api,
            "Profile API must be registered with self-edit and public profile routes")
    require('menu.addItem(6, "اعلان‌ها")' in host and
            "showNotifications()" in host and
            "notificationGateway.list(" in host and
            "notificationGateway.markRead(" in host,
            "Native host must display ZXERGRAM notifications and mark them read")
    require('"/v1/me/notifications?limit=' in notifications and
            '"/v1/me/notifications/$notificationId/read"' in notifications,
            "Notification gateway routes must match the ZXERGRAM notification API")
    require('menu.addItem(7, "رویدادها")' in host and
            "showEvents()" in host and
            "eventGateway.list(" in host and
            "eventGateway.setReminder(" in host and
            "eventGateway.removeReminder(" in host,
            "Native host must display upcoming events and manage per-user reminders")
    require('"/v1/events"' in events and
            '"/v1/events/$eventId/reminder"' in events,
            "Events gateway must call ZXERGRAM event and reminder APIs")
    require("fun pinnedMessage(" in messaging and
            "fun pinMessage(" in messaging and
            "fun unpinMessage(" in messaging and
            '"/v1/conversations/$conversationId/pin"' in messaging and
            '"/v1/conversations/$conversationId/pin/$messageId"' in messaging and
            "gateway.pinnedMessage(" in host and
            "gateway.pinMessage(" in host and
            "gateway.unpinMessage(" in host and
            'menu.menu.add(0, 6, 3, if (activePinnedMessageId == message.id)' in host and
            '"message.pinned", "message.unpinned"' in host,
            "Native chat must load, pin, unpin and live-refresh a conversation's pinned message")
    require("fun forwardMessage(" in messaging and
            '"/v1/conversations/$destinationConversationId/forward"' in messaging and
            'menu.menu.add(0, 5, 2, "فوروارد")' in host and
            "gateway.forwardMessage(" in host,
            "Native chat must forward a visible message into another ZXERGRAM conversation")
    require('menu.addItem(5, "حساب کاربری")' in host and "showProfile()" in host and
            "profileGateway.get(" in host and "profileGateway.update(" in host,
            "Native inbox must expose a working ZXERGRAM account profile screen")
    for fragment in ('"/v1/me/profile"', '"displayName"', '"username"'):
        require(fragment in profile, f"Profile gateway contract missing: {fragment}")
    require("username_already_taken" in profile_api,
            "Profile API must return a conflict for a duplicate username")
    require("implementation project(':zxergram-adapter')" in app_gradle and
            "compileSdk 36" in app_gradle and
            "minSdk 23" in app_gradle,
            "ZXERGRAM launcher app must depend on the adapter and match the pinned Telegram SDK")
    require('android:name="com.zxergram.adapter.host.ZxergramNativeHostActivity"' in app_manifest and
            'android:name=".ZxergramApplication"' in app_manifest and
            '<activity-alias tools:node="removeAll" />' in app_manifest and
            'android:name="android.intent.action.MAIN"' in app_manifest and
            'android:name="android.intent.category.LAUNCHER"' in app_manifest,
            "ZXERGRAM APK must launch its own host and remove Telegram launcher aliases")
    require("extends Application" in app_application and
            "include ':zxergram-adapter'" in build_wiring and
            "include ':zxergram-app'" in build_wiring and
            "project(':zxergram-adapter').projectDir = file('../../apps/telegram-android-adapter')" in build_wiring and
            "project(':zxergram-app').projectDir = file('../../apps/zxergram-telegram-app')" in build_wiring,
            "Pinned upstream Gradle build must include the ZXERGRAM app and adapter modules")
    require("org.telegram.ui.ActionBar.ActionBar" in host and "telegramActionBar(" in host,
            "Native host must reuse Telegram Android ActionBar")
    require('menu.addItem(1, "جست‌وجو")' in host and
            'menu.addItem(2, "جدید")' in host and
            'menu.addItem(3, "استیکر")' in host and
            "applyConversationFilter(" in host and "TextWatcher" in host,
            "Telegram-native inbox toolbar must expose search/new/stickers and filter ZXERGRAM conversations")
    require("setBackButtonImage(R.drawable.ic_ab_back)" in host and
            "telegramActionBar(title) { showInbox() }" in host,
            "Telegram-native chat toolbar must use the upstream back arrow and return to the inbox")
    require("import org.telegram.ui.Cells.DialogCell" in host and
            re.search(r"DialogCell\s*\(\s*null\s*,", host) and "DialogCell.CustomDialog()" in host and
            "cell.setDialog(dialog)" in host and "telegramDialogDate(" in host,
            "ZXERGRAM inbox must render with Telegram DialogCell's native CustomDialog path")
    require("Regex(\"T(" in host and "footer" in host and "message.createdAt" in host,
            "Native message bubbles must show their message timestamp")
    require("org.telegram.ui.Components.RecyclerListView" in host and
            "RecyclerListView.SelectionAdapter" in host,
            "Native inbox/chat must use Telegram's native RecyclerListView infrastructure")
    require("org.telegram.ui.Components.EditTextBoldCursor" in host and
            "EditTextBoldCursor(this)" in host,
            "Native chat must pass the stable cursor to the ZXERGRAM gateway")
    require("private inner class ConversationAdapter" in host and
            "private inner class MessageAdapter" in host,
            "Inbox and message history must bind ZXERGRAM models through native list adapters")
    require("setOnItemLongClickListener" in host and "showMessageActions(" in host,
            "Native message list must route long-press actions to the selected ZXERGRAM message")
    require("loadOlderMessages(" in host and "adapter.prependOlder(page)" in host,
            "Native chat must support cursor-based loading of older messages")
    require("before = items.firstOrNull()?.createdAt" in host and
            "gateway.messages(" in host and "cursor," in host,
            "Message pagination cursor must use the API's created_at timestamp field")
    require("findFirstVisibleItemPosition()" in host and
            "scrollToPositionWithOffset(firstVisible + added, topOffset)" in host,
            "Loading older messages must preserve the reader's scroll position")
    require("DialogCell.CustomDialog" in host and
            "conversation.id.hashCode()" in host and "conversation.unreadCount" in host,
            "Telegram DialogCell must receive ZXERGRAM conversation fields through CustomDialog")
    require('implementation(project(":TMessagesProj"))' in module_gradle,
            "Adapter must compile against the pinned Telegram Android UI module")
    require('androidx.recyclerview:recyclerview:' in module_gradle,
            "Adapter must declare AndroidX RecyclerView types exposed by Telegram RecyclerListView")
    host_code = re.sub(r"/\\*[\\s\\S]*?\\*/|//[^\\n]*", "", host)
    require("TLRPC." not in host_code and "ConnectionsManager" not in host_code,
            "ZXERGRAM host must not create Telegram account or protocol objects")
    require("return@execute" not in host, "Ambiguous nested execute return label in native host")
    require("setOnLongClickListener" in host and "PopupMenu" in host,
            "Native chat messages must expose their long-press action menu")
    for action in ("gateway.addReaction(", "gateway.editMessage(", "gateway.deleteMessage("):
        require(action in host, f"Native message action is not wired: {action}")
    require('menu.menu.add(0, 4, 20, "پاسخ")' in host and
            "val replyToId = activeReplyTarget?.id" in host and
            "replyToId" in host,
            "Native chat must support reply-to-message using the ZXERGRAM API reply target")
    media_routes = [
        "/v1/media/upload-intents",
        "/v1/media/$mediaId/complete",
        "/v1/conversations/$conversationId/messages/$messageId/attachments",
        "/v1/conversations/$conversationId/media/$mediaId/url",
    ]
    api_media_routes = [
        "/v1/media/upload-intents",
        "/v1/media/:id/complete",
        "/v1/conversations/:conversationId/messages/:messageId/attachments",
        "/v1/conversations/:conversationId/media/:mediaId/url",
    ]
    for route in media_routes:
        require(route in media, f"Private media gateway route missing: {route}")
    for route in api_media_routes:
        require(route in media_api, f"Private media API route missing: {route}")
    require("ZxergramMediaGateway" in host and "Intent.ACTION_OPEN_DOCUMENT" in host and
            "uploadSelectedAttachment(" in host,
            "Native chat must expose a document picker for private attachments")
    require("mediaGateway.upload(" in host and "mediaGateway.attachToMessage(" in host and
            "mediaGateway.downloadUrl(" in host,
            "Private attachment upload, attach, and download flows must be wired")
    require("fun uploadFile(" in media and "mimeType.toMediaType()" in media and
            '"audio/mp4"' in media and "mediaGateway.uploadFile(" in host and
            "MediaRecorder.AudioSource.MIC" in host and
            "requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO)" in host and
            "VOICE_PERMISSION_REQUEST" in host and
            "voiceRecordingFile?.delete()" in host and
            "private fun playAudioAttachment(" in host and
            "mediaGateway.downloadUrl(" in host and
            "player.prepareAsync()" in host and
            "audioPlayer?.release()" in host,
            "In-chat voice messages must record, privately upload, play inline from signed HTTPS URLs, and release playback resources")
    require("REACTION_OPTIONS = listOf(" in host and
            "gateway.reactions(" in host and "gateway.addReaction(" in host and
            "gateway.removeReaction(" in host and "updateReactions(" in host and
            "reactionWorker = Executors.newFixedThreadPool(3)" in host and
            "جست‌وجو در گفتگو" in host and "indexOfLast { it.body.contains(query, ignoreCase = true) }" in host,
            "Native chat must load/display/remove message reactions, isolate reaction requests, and search loaded messages")
    require("runCatching { voiceRecorder?.release() }" in host and
            "runCatching { audioPlayer?.release() }" in host and
            "reactionWorker.shutdownNow()" in host,
            "Native host must release recorder, player, and reaction workers on Activity destruction")
    sticker_routes = [
        "/v1/sticker-packs",
        "/v1/me/sticker-packs",
        "/v1/sticker-packs/$packId/upload-intents",
        "/v1/stickers/$stickerId/complete",
        "/v1/sticker-packs/$packId/publish",
        "/v1/sticker-packs/$packId/install",
        "/v1/stickers/$stickerId/url",
    ]
    for route in sticker_routes:
        require(route in stickers, f"Native sticker gateway route missing: {route}")
    require("ZxergramStickerGateway" in host and "showStickerPacks()" in host and
            "promptCreateStickerPack()" in host and "uploadSelectedTgs(" in host,
            "Native host must expose sticker pack creation and TGS upload")
    require("stickerGateway.installedPacks(token) + stickerGateway.myPacks(token)" in host and
            ".distinctBy { it.id }" in host,
            "Sticker picker must include both installed packs and the current user's own packs")
    require("showPublicStickerPacks()" in host and "loadPublicStickerPacks(" in host and
            "stickerGateway.search(token, query)" in host and
            "stickerGateway.install(token, pack.id)" in host and
            "stickerGateway.uninstall(token, pack.id)" in host,
            "Native sticker manager must support public-pack discovery and install/uninstall")
    require("RLottieImageView" in host and "RLottieDrawable(" in host and
            "image.playAnimation()" in host and "GZIPInputStream" in host and
            "MAX_TGS_JSON_BYTES = 2 * 1024 * 1024" in host,
            "Native chat must render bounded TGS animations inline using Telegram RLottie")
    require("val isBlocked: Boolean" in messaging and 'isBlocked = optBoolean("is_blocked")' in messaging and
            "conversation.isBlocked" in host and
            'message = if (conversation.isBlocked) "گفتگوی مستقیم مسدود شده" else preview' in host,
            "Blocked direct conversation state must flow from API DTO to the inbox row")
    require(re.search(r'android:name="com\.zxergram\.adapter\.host\.ZxergramNativeHostActivity"[\s\S]*?android:exported="false"', manifest) is not None,
            "ZXERGRAM host must not be directly exported to other apps")
    require("private fun openSticker(" not in host and "Intent.ACTION_VIEW" not in host,
            "Sticker messages must render inline instead of opening an external TGS viewer")
    require("stickerCacheDirectory(accountId)" in host and
            "stickerCacheDirectory(previousAccountId).deleteRecursively()" in host and
            "MAX_STICKER_CACHE_BYTES = 64L * 1024 * 1024" in host and
            "pruneStickerCache(cacheDir, jsonFile)" in host,
            "TGS cache must be per-account, cleared on logout, and size bounded")
    require("fun downloadTgs(downloadUrl: String): ByteArray" in stickers and
            "response.code" in stickers and "maxStickerBytes" in stickers and
            "body.byteStream().use" in stickers and
            "if (total > maxStickerBytes.toInt())" in stickers,
            "Sticker gateway must stream signed TGS downloads under a strict 5 MB memory cap")
    require("public RLottieDrawable(File file, String json, int w, int h, BitmapsCache.CacheOptions options, boolean limitFps, int[] colorReplacement, int fitzModifier, boolean isSingleChannel)" in upstream_rlottie and
            "public void recycle(boolean uiThread)" in upstream_rlottie,
            "Pinned Telegram RLottieDrawable constructor/lifecycle API has changed")
    require("public void setAutoRepeat(boolean repeat)" in upstream_rlottie_view and
            "public void setAnimation(RLottieDrawable lottieDrawable)" in upstream_rlottie_view and
            "public void playAnimation()" in upstream_rlottie_view,
            "Pinned Telegram RLottieImageView playback API has changed")
    require("application/x-tgsticker" in stickers and
            "stickerGateway.publish(" in host and "stickerGateway.myPacks(" in host,
            "TGS sticker upload, listing and publishing must be wired")
    require("uploadUrl.startsWith(\"https://\"" in stickers and
            "stickerDownloadUrl(" in stickers,
            "Sticker object storage must use signed HTTPS URLs")
    require("DownloadManager.Request" in host and
            "VISIBILITY_VISIBLE_NOTIFY_COMPLETED" in host,
            "Private attachment downloads must use Android's visible download manager")
    require("uploadUrl.startsWith(\"https://\"" in media and
            "url.startsWith(\"https://\"" in media,
            "Signed private media URLs must require HTTPS")
    require("Authorization" in media and "objectClient.newCall(uploadBuilder.build())" in media,
            "Only the ZXERGRAM API receives the bearer token; object storage gets the signed URL")
    imports = re.findall(r"^import ([\w.]+)$", host, flags=re.MULTILINE)
    require(len(imports) == len(set(imports)), "Duplicate import in native host")

    print("PASS: ZXERGRAM Android/API route, JSON-field, auth-error and realtime contract checks")
    print("NOTE: static contract validation is not Kotlin compilation, runtime testing or network-isolation proof")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except RuntimeError as error:
        print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)