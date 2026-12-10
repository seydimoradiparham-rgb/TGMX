#!/usr/bin/env python3
"""Static contract guard between the Android messaging gateway and Fastify API.

This is deliberately not an integration test. It checks route declarations and
the database/JSON fields consumed by the Android gateway. SQL identifiers are
not quoted consistently, so field checks accept either quoted JSON keys or
bare PostgreSQL column/alias names.
"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SERVER = ROOT / "apps/api/src/server.ts"
GATEWAY = ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/messaging/ZxergramMessagingGateway.kt"
STICKERS = ROOT / "apps/api/src/routes/stickers.ts"
PROFILE = ROOT / "apps/api/src/routes/profile.ts"
MODERATION = ROOT / "apps/api/src/routes/moderation.ts"
CALLS = ROOT / "apps/api/src/routes/calls.ts"
MODERATION_MIGRATION = ROOT / "apps/api/db/migrations/026_user_safety_moderation.sql"
MODERATION_GATEWAY = ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/moderation/ZxergramModerationGateway.kt"
PLATFORM = ROOT / "apps/api/src/routes/platform.ts"
WALLET = ROOT / "apps/api/src/routes/wallet.ts"
WALLET_MIGRATION = ROOT / "apps/api/db/migrations/025_stars_store_catalog.sql"
SESSION_GATEWAY = ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/auth/ZxergramSessionManagementGateway.kt"
MIGRATOR = ROOT / "apps/api/src/scripts/migrate.ts"
WALLET_GATEWAY = ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/wallet/ZxergramWalletGateway.kt"
NATIVE_HOST = ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/host/ZxergramNativeHostActivity.kt"
ADMIN_PANEL = ROOT / "apps/admin-panel/index.html"


def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


server = SERVER.read_text(encoding="utf-8")
gateway = GATEWAY.read_text(encoding="utf-8")
stickers = STICKERS.read_text(encoding="utf-8")
profile = PROFILE.read_text(encoding="utf-8")
moderation = MODERATION.read_text(encoding="utf-8")
calls = CALLS.read_text(encoding="utf-8")
moderation_migration = MODERATION_MIGRATION.read_text(encoding="utf-8")
moderation_gateway = MODERATION_GATEWAY.read_text(encoding="utf-8")
platform = PLATFORM.read_text(encoding="utf-8")
wallet = WALLET.read_text(encoding="utf-8")
wallet_migration = WALLET_MIGRATION.read_text(encoding="utf-8")
session_gateway = SESSION_GATEWAY.read_text(encoding="utf-8")
migrator = MIGRATOR.read_text(encoding="utf-8")
wallet_gateway = WALLET_GATEWAY.read_text(encoding="utf-8")
native_host = NATIVE_HOST.read_text(encoding="utf-8")
admin_panel = ADMIN_PANEL.read_text(encoding="utf-8")

contracts = [
    ("GET", "/v1/users/search"),
    ("POST", "/v1/conversations"),
    ("GET", "/v1/conversations"),
    ("GET", "/v1/conversations/:id/messages"),
    ("POST", "/v1/conversations/:id/messages"),
    ("POST", "/v1/conversations/:id/stickers"),
    ("POST", "/v1/conversations/:id/forward"),
    ("GET", "/v1/conversations/:id/pin"),
    ("PUT", "/v1/conversations/:id/pin/:messageId"),
    ("DELETE", "/v1/conversations/:id/pin"),
    ("PATCH", "/v1/conversations/:id/messages/:messageId"),
    ("DELETE", "/v1/conversations/:id/messages/:messageId"),
    ("POST", "/v1/conversations/:id/read"),
    ("GET", "/v1/messages/:messageId/reactions"),
    ("PUT", "/v1/messages/:messageId/reactions"),
    ("DELETE", "/v1/messages/:messageId/reactions"),
]

if server.count('"/v1/conversations/:id/forward"') != 1:
    fail("Forward endpoint must be registered exactly once")
forward_route = server[server.find('"/v1/conversations/:id/forward"') - 300:server.find('app.post<{ Params: { id: string }; Body: { stickerId: string } }>', server.find('"/v1/conversations/:id/forward"'))]
for fragment in [
    "sourceConversationId",
    "sourceMessageId",
    "channel_post_permission_required",
    "forwarded_from_message_id",
]:
    if fragment not in forward_route:
        fail(f"Forward authorization/field contract missing: {fragment}")

for method, route in contracts:
    # Fastify route declarations can span lines and contain generic type arguments.
    pattern = rf'app\.{method.lower()}(?:<.*?>)?\s*\(\s*["\']{re.escape(route)}["\']'
    if not re.search(pattern, server, re.DOTALL):
        fail(f"API route missing: {method} {route}")

# These are response keys (camelCase) or PostgreSQL row fields (snake_case).
# Match bare SQL identifiers as well as quoted JSON object keys/aliases.
server_fields = [
    r"displayName",
    r"last_message",
    r"senderId",
    r"createdAt",
    r"conversation_id",
    r"sender_id",
    r"created_at",
    r"edited_at",
    r"reply_to_message_id",
    r"forwarded_from_message_id",
    r"read_by_count",
    r"unread_count",
    r"is_blocked",
    r"contentType",
    r"sizeBytes",
    r"markedRead",
    r"hasMore",
    r"reactedByMe",
    r"added",
    r"removed",
]
for field in server_fields:
    if not re.search(rf"(?<![A-Za-z0-9_]){field}(?![A-Za-z0-9_])", server):
        fail(f"Expected server response/schema field not found: {field}")

gateway_fields = [
    '"/v1/users/search?q=',
    '"/v1/conversations"',
    '"/v1/conversations/$conversationId/messages',
    '"/v1/conversations/$conversationId/stickers',
    '"/v1/conversations/$destinationConversationId/forward',
    '"/v1/conversations/$conversationId/pin',
    '"/v1/conversations/$conversationId/pin/$messageId',
    "fun pinnedMessage(",
    "fun pinMessage(",
    "fun unpinMessage(",
    "fun forwardMessage(",
    '"/v1/messages/$messageId/reactions',
    'optString("conversation_id")',
    'optString("sender_id")',
    'optString("created_at")',
    'nullableString("edited_at")',
    'optString("displayName")',
    'optString("senderId")',
    'optBoolean("reactedByMe")',
    'fun sendSticker(',
]
for fragment in gateway_fields:
    if fragment not in gateway:
        fail(f"Expected Android gateway mapping not found: {fragment}")

# Stable history pagination must pair the timestamp with the UUID of the
# exact oldest item; timestamp-only cursors can skip equal-timestamp rows.
pagination_contract = [
    ("API query type", "beforeId?: string"),
    ("API cursor pairing", "Boolean(before) !== Boolean(beforeId)"),
    ("SQL composite comparison", "(m.created_at, m.id) < ($2::timestamptz, $3::uuid)"),
    ("SQL deterministic ordering", "ORDER BY m.created_at DESC, m.id DESC"),
    ("API chronological page order", "result.rows.reverse()"),
    ("API has-more signal", "hasMore: result.rowCount === limit"),
    ("Android cursor UUID validation", "requireUuid(beforeId)"),
    ("Android beforeId query parameter", 'append("&beforeId=")'),
]
for label, fragment in pagination_contract:
    if fragment not in server and fragment not in gateway:
        fail(f"Stable message pagination missing: {label}")

# Reject malformed history query values at the Fastify boundary instead of
# letting NaN limits or malformed UUIDs reach PostgreSQL.
history_route_start = server.find('"/v1/conversations/:id/messages"')
history_route_end = server.find('app.post<{ Params: { id: string }; Body: { body: string; replyToMessageId?', history_route_start)
history_route = server[history_route_start:history_route_end]
for fragment in [
    'querystring:',
    'before: { type: "string", format: "date-time", maxLength: 40 }',
    'beforeId: { type: "string", format: "uuid" }',
    'limit: { type: "string", pattern: "^[0-9]{1,3}$" }',
]:
    if fragment not in history_route:
        fail(f"Message history query validation missing: {fragment}")

host = (ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/host/ZxergramNativeHostActivity.kt").read_text(encoding="utf-8")
for label, fragment in [
    ("host timestamp cursor", "before = items.firstOrNull()?.createdAt"),
    ("host UUID cursor", "beforeId = items.firstOrNull()?.id"),
    ("host cursor gateway call", "gateway.messages("),
]:
    if fragment not in host:
        fail(f"Native message pagination missing: {label}")

# Sticker messages must be authorized against an installed/public/owned ready pack.
sticker_route = server[server.find('"/v1/conversations/:id/stickers"'):]
sticker_route = sticker_route[:sticker_route.find("app.patch<")] if "app.patch<" in sticker_route else sticker_route
for fragment in ["sticker_pack_installs", "p.is_published = true", "s.status = 'ready'", "ZXERGRAM_STICKER:"]:
    if fragment not in sticker_route:
        fail(f"Sticker send authorization/encoding missing: {fragment}")

# A private-pack sticker shared in a chat is downloadable only by members
# of a conversation containing its live sticker message.
for fragment in [
    "JOIN conversation_members cm",
    "m.deleted_at IS NULL",
    "m.body='[[ZXERGRAM_STICKER:' || s.id::text || ']]'",
]:
    if fragment not in stickers:
        fail(f"Private sticker recipient authorization missing: {fragment}")

# Account provisioning and code reset must remain admin-panel workflows,
# not an SMS or self-service OTP flow.
for fragment in [
    'id="newPhone"',
    'id="newActivationCode"',
    '"/v1/admin/users"',
    '"/v1/admin/users/"+u.id+"/activation-code"',
    "expiresInHours",
]:
    if fragment not in admin_panel:
        fail(f"Admin-managed phone/code flow missing: {fragment}")

for method, route in [
    ("GET", "/v1/me/profile"),
    ("PATCH", "/v1/me/profile"),
    ("GET", "/v1/users/:id"),
]:
    pattern = rf'app\.{method.lower()}(?:<.*?>)?\s*\(\s*["\']{re.escape(route)}["\']'
    if not re.search(pattern, profile, re.DOTALL):
        fail(f"Profile API route missing: {method} {route}")
for fragment in [
    'usernamePattern',
    'username_already_taken',
    'displayName',
    'badge_verified AS verified',
]:
    if fragment not in profile:
        fail(f"Profile API validation/response field missing: {fragment}")
if 'import { profileRoutes } from "./routes/profile.js";' not in server or 'app.register(profileRoutes, { pool, authenticate });' not in server:
    fail("Profile routes are not registered in the Fastify server")

for fragment in [
    '"/v1/me/notifications"',
    '"/v1/me/notifications/:id/read"',
    '"/v1/me/notifications/read-all"',
    '"/v1/events"',
    '"/v1/events/:id/reminder"',
    '"/v1/admin/events"',
]:
    if fragment not in platform:
        fail(f"Notification API route missing: {fragment}")


# Privileged-only Stars/Premium store: server role checks, idempotency and UI wiring.
for method, route in [
    ("GET", "/v1/me/access"),
    ("POST", "/v1/me/stars/purchase"),
    ("POST", "/v1/me/premium/purchase"),
    ("POST", "/v1/admin/premium/plans"),
    ("GET", "/v1/admin/stars/packages"),
    ("PATCH", "/v1/admin/stars/packages/:id"),
    ("GET", "/v1/admin/premium/plans"),
    ("PATCH", "/v1/admin/premium/plans/:id"),
    ("GET", "/v1/admin/audit-events"),
]:
    pattern = rf'app\.{method.lower()}(?:<.*?>)?\s*\(\s*["\']{re.escape(route)}["\']'
    if not re.search(pattern, wallet, re.DOTALL):
        fail(f"Wallet API route missing: {method} {route}")
for fragment in [
    '["owner", "admin"].includes(actor.rows[0]!.role)',
    "purchase_unavailable_for_members",
    "idempotency_key",
    "stars.privileged_purchase_granted",
    "premium.privileged_purchase_granted",
    "/v1/me/stars/packages",
    "/v1/admin/stars/packages",
    "request.body.packageId",
    'required: ["packageId", "idempotencyKey"]',
    "[request.user.sub, amount]",
    "stars_packages",
    "package_id",
    "idempotency_key_reused",
    "FOR UPDATE",
]:
    if fragment not in wallet:
        fail(f"Privileged store authorization/idempotency missing: {fragment}")

# Audit pagination uses a composite timestamp/UUID cursor so equal-time events are not skipped.
for fragment in [
    "beforeId?: string",
    'beforeId: { type: "string", format: "uuid" }',
    "(a.created_at, a.id) < ($1::timestamptz, $2::uuid)",
    "nextBeforeId",
]:
    if fragment not in wallet:
        fail(f"Stable audit-event pagination missing: {fragment}")

for fragment in [
    "stars.package_created",
    "stars.package_updated",
    "premium.plan_created",
    "premium.plan_updated",
    "BEGIN",
    "COMMIT",
]:
    if fragment not in wallet:
        fail(f"Admin catalog audit/transaction contract missing: {fragment}")
for migration_id in ["024_privileged_store_actions", "025_stars_store_catalog", "027_stars_purchase_package_binding"]:
    if migration_id not in migrator:
        fail(f"Database migration is not registered: {migration_id}")
if "package_id UUID REFERENCES stars_packages(id)" not in (ROOT / "apps/api/db/migrations/027_stars_purchase_package_binding.sql").read_text(encoding="utf-8"):
    fail("Stars idempotency package-binding migration is missing")

for fragment in [
    "CREATE TABLE IF NOT EXISTS stars_packages",
    "price_minor BIGINT NOT NULL",
    "currency CHAR(3) NOT NULL DEFAULT 'USD'",
]:
    if fragment not in wallet_migration:
        fail(f"Stars package catalog migration missing: {fragment}")
for fragment in [
    '"/v1/me/access"',
    '"/v1/me/stars/purchase"',
    '"/v1/me/premium/purchase"',
    "fun canPurchase(): Boolean = access.optString(",
    'starPackages = get("/v1/me/stars/packages", accessToken)',
    "val starPackages: JSONObject",
    "fun purchaseStars(accessToken: String, packageId: String, idempotencyKey: String)",
    'put("packageId", packageId)',
]:
    if fragment not in wallet_gateway:
        fail(f"Android wallet gateway contract missing: {fragment}")
for method, route in [
    ("GET", "/v1/me/sessions"),
    ("DELETE", "/v1/me/sessions/:id"),
    ("POST", "/v1/me/sessions/revoke-all"),
]:
    pattern = rf'app\.{method.lower()}(?:<.*?>)?\s*\(\s*["\']{re.escape(route)}["\']'
    if not re.search(pattern, server, re.DOTALL):
        fail(f"Session management API route missing: {method} {route}")
for fragment in [
    '"/v1/me/sessions"',
    '"/v1/me/sessions/$sessionId"',
    '"/v1/me/sessions/revoke-all"',
    "fun revokeAll(",
]:
    if fragment not in session_gateway:
        fail(f"Session management Android gateway missing: {fragment}")

# Access JWTs are bound to a concrete refresh-session row. Revoking a device
# therefore invalidates its access token immediately, not only at next refresh.
for fragment in [
    "type JwtUser = { sub: string; role: Role; sid: string }",
    "sid: session.rows[0]!.id",
    "sid: next.rows[0]!.id",
    "s.id = $2 AND s.revoked_at IS NULL AND s.expires_at > now()",
    '(id = $2::uuid) AS "isCurrent"',
    "const liveSocketsBySession = new Map<string, Set<LiveSocket>>()",
    'socket.close(1008, "session_revoked")',
    'socket.close(1008, "sessions_revoked")',
]:
    if fragment not in server:
        fail(f"Session-bound access-token contract missing: {fragment}")
for fragment in ['isCurrent = row.optBoolean("isCurrent")', "val isCurrent: Boolean"]:
    if fragment not in session_gateway:
        fail(f"Current-device session metadata missing: {fragment}")
if 'if (device.isCurrent) logout() else showSessions()' not in native_host:
    fail("Revoking the current device must complete local logout")
for fragment in [
    "ZxergramSessionManagementGateway",
    'action("مدیریت نشست‌های فعال")',
    'action("خروج از همهٔ دستگاه‌ها")',
    "sessionManagementGateway.revokeAll(",
]:
    if fragment not in native_host:
        fail(f"Session management native UI missing: {fragment}")

for fragment in [
    "wallet.canPurchase()",
    "walletGateway.purchaseStars(",
    "walletGateway.purchasePremium(",
    "USD",
]:
    if fragment not in native_host:
        fail(f"Native privileged store UI wiring missing: {fragment}")

# Admin panel manages the catalog; the member-facing /v1/me/stars/packages route is checked against the API and Android wallet gateway above.
for fragment in [
    'id="starsPackageCode"',
    'id="starsPackageAmount"',
    'id="starsPackagePrice"',
    'id="premiumPlanCode"',
    'id="premiumPlanDays"',
    'id="premiumPlanPrice"',
    '"/v1/admin/stars/packages"',
    '"/v1/admin/premium/plans"',
    '"/v1/admin/stars/packages"',
    '"/v1/admin/premium/plans"',
    '"/v1/admin/stars/packages/"+p.id',
    '"/v1/admin/premium/plans/"+p.id',
    "loadPremiumPlans()",
    '"/v1/admin/audit-events?"',
    'id="auditList"',
    'id="loadAuditBtn"',
    "currentRole=d.access?.role",
    "priceMinor:Number(price.value)",
    '"/v1/admin/audit-events?"',
    'id="auditList"',
    'id="loadAuditBtn"',
]:
    if fragment not in admin_panel:
        fail(f"Admin Stars package management UI missing: {fragment}")


# User safety: blocking and reports must be enforced server-side and surfaced in both clients.
for method, route in [
    ("GET", "/v1/me/blocked-users"),
    ("POST", "/v1/users/:id/block"),
    ("DELETE", "/v1/users/:id/block"),
    ("POST", "/v1/users/:id/report"),
    ("GET", "/v1/admin/user-reports"),
    ("PATCH", "/v1/admin/user-reports/:id"),
]:
    pattern = rf'app\.{method.lower()}(?:<.*?>)?\s*\(\s*["\']{re.escape(route)}["\']'
    if not re.search(pattern, moderation, re.DOTALL):
        fail(f"Moderation route missing: {method} {route}")
for fragment in ["CREATE TABLE IF NOT EXISTS user_blocks", "CREATE TABLE IF NOT EXISTS user_reports", "status TEXT NOT NULL DEFAULT 'pending'"]:
    if fragment not in moderation_migration:
        fail(f"Moderation migration missing: {fragment}")
if 'id: "026_user_safety_moderation"' not in migrator:
    fail("User safety moderation migration is not registered")
if 'app.register(moderationRoutes, { pool, authenticate, requireAdmin });' not in server:
    fail("Moderation routes are not registered")
for fragment in ["direct_messages_unavailable", "user_blocks", "c.kind = 'direct'"]:
    if fragment not in server:
        fail(f"Direct-message block enforcement missing: {fragment}")
if server.count("const blockedDirect = await client.query(") < 5:
    fail("Direct-message block checks must cover send, forward, sticker, edit and reaction paths")
for fragment in [
    '"/v1/me/blocked-users"',
    '"/v1/users/$userId/block"',
    '"/v1/users/$userId/report"',
    "fun unblock(",
]:
    if fragment not in moderation_gateway:
        fail(f"Android moderation gateway missing: {fragment}")
if "direct_calls_unavailable" not in calls or "user_blocks" not in calls:
    fail("Direct-call block enforcement missing")
for fragment in ["item.conversation_id", "call.rows[0]!.blocked", "c.kind = 'direct'"]:
    if fragment not in calls:
        fail(f"Call lifecycle does not re-check direct-message blocks: {fragment}")
for fragment in ["blockedDirect", "event.conversationId, userId", "if (blockedDirect.rowCount) return;"]:
    if fragment not in server:
        fail(f"Realtime typing block enforcement missing: {fragment}")
for fragment in [
    "ZxergramModerationGateway",
    "showBlockedUsers()",
    "کاربران مسدودشده",
    "conversation.isBlocked",
    "گفتگوی مستقیم مسدود شده",
    "مسدودکردن کاربر",
    "گزارش تخلف",
]:
    if fragment not in native_host:
        fail(f"Native user safety UI missing: {fragment}")
for fragment in ['"/v1/admin/user-reports?status=pending&limit=100"', 'id="reportsList"', 'id="loadReportsBtn"']:
    if fragment not in admin_panel:
        fail(f"Admin moderation queue UI missing: {fragment}")

print(f"PASS: {len(contracts)} Android messaging HTTP contracts, profile, notifications, privileged store, admin audit, device sessions and user safety")
