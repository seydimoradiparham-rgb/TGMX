#!/usr/bin/env bash
set -euo pipefail

source_dir="vendor/telegram-android"
expected="7606ec2c479e52973bb7f6bee76ce30dfa925370"

test -e "$source_dir/.git"
actual="$(git -C "$source_dir" rev-parse HEAD)"
if [[ "$actual" != "$expected" ]]; then
  echo "Unexpected Android upstream revision: $actual (expected $expected)" >&2
  exit 1
fi

test -f "$source_dir/LICENSE"
grep -qi "GNU GENERAL PUBLIC LICENSE" "$source_dir/LICENSE"
test -f "$source_dir/gradlew"
test -f "$source_dir/settings.gradle"
test -f "$source_dir/TMessagesProj/build.gradle"
test -f "$source_dir/TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java"

echo "Pinned Telegram Android source is present at $actual; GPL license and build files verified."
echo "This check validates source provenance only; it does not claim a standalone TGMX APK."
