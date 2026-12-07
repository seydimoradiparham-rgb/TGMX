#!/usr/bin/env python3
"""Apply ZXERGRAM product identity to the pinned Telegram Android source tree.

This deliberately does not alter authentication, MTProto, or API credentials.
The resulting build is an internal UI/build-validation shell only and MUST NOT
be distributed or used with real accounts until the TGMX transport migration
and runtime network-isolation checks are complete.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
UPSTREAM = ROOT / "vendor" / "telegram-android"
EXPECTED = "7606ec2c479e52973bb7f6bee76ce30dfa925370"


def replace_once(path: Path, pattern: str, replacement: str) -> None:
    original = path.read_text(encoding="utf-8")
    updated, count = re.subn(pattern, replacement, original, count=1)
    if count != 1:
        raise RuntimeError(f"Expected exactly one match in {path}, got {count}")
    path.write_text(updated, encoding="utf-8")


def main() -> int:
    if not (UPSTREAM / ".git").exists():
        print("Telegram Android submodule is not initialized.", file=sys.stderr)
        return 2

    import subprocess
    revision = subprocess.check_output(
        ["git", "-C", str(UPSTREAM), "rev-parse", "HEAD"], text=True
    ).strip()
    if revision != EXPECTED:
        print(f"Unexpected upstream revision: {revision}", file=sys.stderr)
        return 3

    gradle_properties = UPSTREAM / "gradle.properties"
    replace_once(
        gradle_properties,
        r"(?m)^APP_PACKAGE=.*$",
        "APP_PACKAGE=com.zxergram.app",
    )

    resource_files = list((UPSTREAM / "TMessagesProj" / "src" / "main" / "res").glob("values*/strings.xml"))
    if not resource_files:
        raise RuntimeError("No Android string resource files found")
    changed = 0
    for resource in resource_files:
        content = resource.read_text(encoding="utf-8")
        updated, count = re.subn(
            r'(<string\s+name="(AppNameBeta|AppName)">).*?(</string>)',
            lambda match: match.group(1) + ("ZXERGRAM Dev" if match.group(2) == "AppNameBeta" else "ZXERGRAM") + match.group(3),
            content,
        )
        if count:
            resource.write_text(updated, encoding="utf-8")
            changed += count
    if changed == 0:
        raise RuntimeError("Could not find AppName or AppNameBeta resources to brand")

    print(f"Applied ZXERGRAM app ID and display name to upstream revision {revision}.")
    print("NOTICE: Telegram authentication/MTProto remains unchanged; this is not a usable ZXERGRAM client.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
