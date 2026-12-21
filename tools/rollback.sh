#!/usr/bin/env bash
set -euo pipefail

TV_ADDR="${1:-192.168.29.246:5555}"
TARGET="${2:-ltvl}" # "ltvl" or "stock"

adb connect "$TV_ADDR" >/dev/null || true

if [[ "$TARGET" == "stock" ]]; then
  echo "Re-enabling stock Google TV launcher and setupwraith..."
  adb -s "$TV_ADDR" shell pm enable --user 0 com.google.android.tungsten.setupwraith || true
  adb -s "$TV_ADDR" shell pm enable --user 0 com.google.android.apps.tv.launcherx || true
  adb -s "$TV_ADDR" shell cmd package set-home-activity com.google.android.apps.tv.launcherx/.home.HomeActivity || true
  echo "Restored stock launcherx."
else
  echo "Restoring LeanbitLab TV Launcher (com.leanbitlab.ltvL)..."
  adb -s "$TV_ADDR" shell pm enable --user 0 com.leanbitlab.ltvL || true
  adb -s "$TV_ADDR" shell cmd package set-home-activity com.leanbitlab.ltvL/.MainActivity || true
  echo "Restored com.leanbitlab.ltvL."
fi

adb -s "$TV_ADDR" shell cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.HOME --brief
