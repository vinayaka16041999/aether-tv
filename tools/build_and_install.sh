#!/usr/bin/env bash
set -euo pipefail

TV_ADDR="${1:-192.168.29.246:5555}"
VARIANT="${2:-debug}" # debug or release

cd "$(dirname "$0")/.."

if [[ "$VARIANT" == "release" ]]; then
  ./gradlew assembleRelease --daemon
  APK_PATH="app/build/outputs/apk/release/app-release.apk"
else
  ./gradlew assembleDebug --daemon
  APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
fi

echo "Built $APK_PATH ($(du -h "$APK_PATH" | cut -f1))"
adb connect "$TV_ADDR" >/dev/null || true
adb -s "$TV_ADDR" install -r -d "$APK_PATH"
echo "Installed $APK_PATH to $TV_ADDR"
