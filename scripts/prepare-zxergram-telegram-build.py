#!/usr/bin/env python3
"""Wire the pinned Telegram Android Gradle build to the ZXERGRAM host modules.

The upstream checkout is a git submodule, so this script changes only its
working-tree settings.gradle during CI/local builds; it does not rewrite the
pinned upstream commit.
"""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
upstream = root / "vendor" / "telegram-android"
settings = upstream / "settings.gradle"
if not settings.is_file():
    raise SystemExit("Pinned Telegram Android submodule is missing; initialize submodules first.")

text = settings.read_text(encoding="utf-8")
marker = "// ZXERGRAM native app integration"
if marker not in text:
    anchor = "include ':TMessagesProj_AppTests'"
    if anchor not in text:
        raise SystemExit("Upstream Gradle settings changed; refusing to patch an unknown layout.")
    insertion = """include ':TMessagesProj_AppTests'

// ZXERGRAM native app integration
include ':zxergram-adapter'
project(':zxergram-adapter').projectDir = file('../../apps/telegram-android-adapter')
include ':zxergram-app'
project(':zxergram-app').projectDir = file('../../apps/zxergram-telegram-app')"""
    text = text.replace(anchor, insertion, 1)
    settings.write_text(text, encoding="utf-8")

for relative in ("apps/telegram-android-adapter/build.gradle.kts",
                 "apps/zxergram-telegram-app/build.gradle",
                 "apps/zxergram-telegram-app/src/main/AndroidManifest.xml"):
    if not (root / relative).is_file():
        raise SystemExit(f"Required ZXERGRAM Android integration file is missing: {relative}")

print("ZXERGRAM adapter and launcher app are included in the pinned Telegram Android Gradle build.")
