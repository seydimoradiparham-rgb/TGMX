#!/usr/bin/env python3
"""Static contract guard between the Android messaging gateway and Fastify API.

This is deliberately not an integration test: it checks that every route/method
used by the Kotlin gateway is registered in server.ts and that the JSON fields
consumed by the gateway are present in the corresponding SQL/response code.
"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SERVER = ROOT / "apps/api/src/server.ts"
GATEWAY = ROOT / "apps/telegram-android-adapter/src/main/kotlin/com/zxergram/adapter/messaging/ZxergramMessagingGateway.kt"

def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)

server = SERVER.read_text(encoding="utf-8")
gateway = GATEWAY.read_text(encoding="utf-8")

# Method/path pairs are explicit so accidental client/server drift is caught.
contracts = [
    ("GET", "/v1/users/search"),
    ("POST", "/v1/conversations"),
    ("GET", "/v1/conversations"),
    ("GET", "/v1/conversations/:id/messages"),
    ("POST", "/v1/conversations/:id/messages"),
    ("PATCH", "/v1/conversations/:id/messages/:messageId"),
    ("DELETE", "/v1/conversations/:id/messages/:messageId"),
    ("POST", "/v1/conversations/:id/read"),
    ("GET", "/v1/messages/:messageId/reactions"),
    ("PUT", "/v1/messages/:messageId/reactions"),
    ("DELETE", "/v1/messages/:messageId/reactions"),
]

for method, route in contracts:
    # Fastify route declarations may span multiple lines and include generic types.
    pattern = rf'app\.{method.lower()}(?:<[^;]*?>)?\s*\(\s*["\']{re.escape(route)}["\']'
    if not re.search(pattern, server, re.DOTALL):
        fail(f"API route missing: {method} {route}")
    if method not in gateway:
        fail(f"Gateway does not issue expected HTTP method {method} for {route}")

# Verify the server's actual JSON naming conventions against the Kotlin parser.
required_server_fragments = [
    "'displayName'", "'last_message'", "'senderId'", "'createdAt'",
    "'conversation_id'", "'sender_id'", "'created_at'", "'edited_at'",
    "'reply_to_message_id'", "'forwarded_from_message_id'", "'read_by_count'",
    "'contentType'", "'sizeBytes'", '"markedRead"', '"hasMore"',
    '"reactedByMe"', '"added"', '"removed"',
]
for fragment in required_server_fragments:
    if fragment not in server:
        fail(f"Expected server response/schema field not found: {fragment}")

required_gateway_fragments = [
    '"/v1/users/search?q=', '"/v1/conversations"',
    '"/v1/conversations/$conversationId/messages',
    '"/v1/messages/$messageId/reactions',
    'optString("conversation_id")', 'optString("sender_id")',
    'optString("created_at")', 'nullableString("edited_at")',
    'optString("displayName")', 'optString("senderId")',
    'optBoolean("reactedByMe")',
]
for fragment in required_gateway_fragments:
    if fragment not in gateway:
        fail(f"Expected Android gateway mapping not found: {fragment}")

print(f"PASS: {len(contracts)} Android messaging HTTP contracts and JSON field mappings")
