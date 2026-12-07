#!/usr/bin/env python3
"""Inventory Telegram-specific coupling in the pinned Android source.

This is an audit aid, not proof that all Telegram dependencies have been removed.
It emits a stable JSON report for review before replacing network/domain layers.
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "vendor" / "telegram-android"
OUTPUT = ROOT / "build" / "telegram-coupling-audit.json"
EXTENSIONS = {
    ".java", ".kt", ".xml", ".gradle", ".kts", ".properties", ".json",
    ".txt", ".pro", ".cpp", ".c", ".h", ".hpp", ".mm", ".m", ".sh",
}
SKIP_PARTS = {".git", "build", ".gradle", ".idea", "node_modules"}
PATTERNS = [
    ("telegram-host-or-url", re.compile(
        r"(?i)(?:https?://)?(?:[a-z0-9-]+\.)*(?:telegram\.org|t\.me|telegram\.me|telegra\.ph|telegram\.dog)"
    )),
    ("telegram-mtproto-or-dc", re.compile(
        r"(?i)\b(?:MTProto|ConnectionsManager|Datacenter|dc_options|api_id|api_hash)\b"
    )),
    ("telegram-brand-or-package", re.compile(
        r"(?i)(?:org\.telegram|TelegramMessenger|Telegram Android|Telegram for Android)"
    )),
    ("telegram-payment-or-store", re.compile(
        r"(?i)(?:org\.telegram\.messenger|telegram\.premium|telegram\.stars|TON_CONNECT)"
    )),
]
SENSITIVE_VALUE = re.compile(
    r'(?i)(APP_HASH|API_HASH|API_KEY|SAFETYNET_KEY)\s*=\s*"[^"]*"'
)


def main() -> int:
    if not SOURCE.is_dir():
        print(f"ERROR: upstream submodule is not initialized: {SOURCE}", file=sys.stderr)
        return 2

    findings: list[dict[str, object]] = []
    scanned = 0
    for path in SOURCE.rglob("*"):
        if not path.is_file() or path.suffix.lower() not in EXTENSIONS:
            continue
        if any(part in SKIP_PARTS for part in path.parts):
            continue
        try:
            lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        except OSError:
            continue
        scanned += 1
        for line_no, line in enumerate(lines, start=1):
            matched = [name for name, pattern in PATTERNS if pattern.search(line)]
            if not matched:
                continue
            safe_line = SENSITIVE_VALUE.sub(
                lambda match: f'{match.group(1)} = "[REDACTED]"', line.strip()
            )
            findings.append({
                "path": path.relative_to(ROOT).as_posix(),
                "line": line_no,
                "categories": matched,
                "excerpt": safe_line[:240],
            })

    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    report = {
        "scope": "vendored Telegram Android source only",
        "scanned_files": scanned,
        "finding_count": len(findings),
        "findings": findings,
        "limitations": [
            "Static text matching cannot discover dynamically assembled endpoints.",
            "A clean report does not prove runtime network isolation.",
            "Review native code, generated code, dependencies, and runtime traffic separately.",
        ],
    }
    OUTPUT.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Scanned {scanned} text files; found {len(findings)} Telegram-coupling references.")
    print(f"Report: {OUTPUT.relative_to(ROOT)}")
    print("Review findings before disabling or replacing any Telegram-specific component.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
