#!/usr/bin/env python3
"""Apply ZXERGRAM product identity to the pinned Telegram Android source tree.

This deliberately does not alter authentication, MTProto, or API credentials.
The resulting build is an internal UI/build-validation shell only and MUST NOT
be distributed or used with real accounts until the TGMX transport migration
and runtime network-isolation checks are complete.
"""
from __future__ import annotations

import re
import shutil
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


    # Stage the ZXERGRAM adapter inside the upstream checkout and make it a
    # real Gradle dependency of the Telegram Android app. This compiles the
    # adapter against the upstream Android build; it does not yet replace
    # LoginActivity, UserConfig, MTProto, or any Telegram network service.
    adapter_source = ROOT / "apps" / "telegram-android-adapter"
    adapter_target = UPSTREAM / "ZXERGRAMAdapter"
    if not (adapter_source / "build.gradle.kts").is_file():
        raise RuntimeError("ZXERGRAM adapter Android module is missing")
    shutil.copytree(adapter_source, adapter_target, dirs_exist_ok=True)

    settings_file = UPSTREAM / "settings.gradle"
    settings = settings_file.read_text(encoding="utf-8")
    if "include ':ZXERGRAMAdapter'" not in settings:
        settings += "\ninclude ':ZXERGRAMAdapter'\n"
        settings += "project(':ZXERGRAMAdapter').projectDir = file('ZXERGRAMAdapter')\n"
        settings_file.write_text(settings, encoding="utf-8")

    app_gradle = UPSTREAM / "TMessagesProj_App" / "build.gradle"
    app_content = app_gradle.read_text(encoding="utf-8")
    dependency = "implementation project(':ZXERGRAMAdapter')"
    if dependency not in app_content:
        updated, count = re.subn(
            r"(?m)^(\s*implementation project\(':TMessagesProj'\)\s*)$",
            lambda match: match.group(1) + "\n    " + dependency,
            app_content,
            count=1,
        )
        if count != 1:
            raise RuntimeError("Could not attach ZXERGRAM adapter to TMessagesProj_App")
        app_gradle.write_text(updated, encoding="utf-8")

    # Route Telegram's enabled launcher alias to the ZXERGRAM-owned host.
    # The adapter Activity is exported for the same-app launcher alias; the
    # login Activity remains private. This prevents the launcher from opening
    # Telegram LoginActivity/LaunchActivity and creating a Telegram session.
    upstream_manifest = UPSTREAM / "TMessagesProj" / "src" / "main" / "AndroidManifest.xml"
    manifest_content = upstream_manifest.read_text(encoding="utf-8")
    launch_target = 'android:targetActivity="org.telegram.ui.LaunchActivity"'
    host_target = 'android:targetActivity="com.zxergram.adapter.host.ZxergramNativeHostActivity"'
    alias_count = manifest_content.count(launch_target)
    if alias_count < 1:
        raise RuntimeError("Could not find Telegram launcher aliases to redirect")
    manifest_content = manifest_content.replace(launch_target, host_target)
    upstream_manifest.write_text(manifest_content, encoding="utf-8")
    print(f"Redirected {alias_count} Telegram icon aliases to the ZXERGRAM native host.")

    print("Integrated ZXERGRAM adapter as a compiled library dependency of TMessagesProj_App.")

    print(f"Applied ZXERGRAM app ID and display name to upstream revision {revision}.")
    print("NOTICE: Telegram authentication/MTProto remains unchanged; this is not a usable ZXERGRAM client.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
