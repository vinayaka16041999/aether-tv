#!/usr/bin/env bash
set -euo pipefail

TV_ADDR="${1:-192.168.29.246:5555}"
OUT_DIR="${2:-screenshots/latest}"
mkdir -p "$OUT_DIR"

adb connect "$TV_ADDR" >/dev/null || true

capture() {
  local name="$1"
  local remote="/data/local/tmp/${name}.png"
  local local_file="${OUT_DIR}/${name}.png"
  adb -s "$TV_ADDR" shell "screencap -p $remote" || true
  adb -s "$TV_ADDR" pull "$remote" "$local_file" >/dev/null 2>&1 || true
  adb -s "$TV_ADDR" shell "rm -f $remote" || true
  local sz=0
  if [[ -f "$local_file" ]]; then
    sz=$(stat -c%s "$local_file" 2>/dev/null || echo 0)
  fi
  echo "Captured $local_file (${sz} bytes)"
}

case "${3:-all}" in
  capture)
    capture "${4:-screen}"
    ;;
  overlay)
    adb -s "$TV_ADDR" shell am start -a android.intent.action.ALL_APPS -p com.aethertv.launcher
    sleep 1.2
    capture "01_overlay_initial"
    adb -s "$TV_ADDR" shell input keyevent DPAD_DOWN
    sleep 0.5
    capture "02_overlay_dpad_down"
    adb -s "$TV_ADDR" shell input keyevent DPAD_DOWN
    sleep 0.5
    capture "03_overlay_dpad_down2"
    ;;
  home)
    adb -s "$TV_ADDR" shell am start -n com.aethertv.launcher/.ui.home.HomeActivity
    sleep 1.2
    capture "01_home_initial"
    adb -s "$TV_ADDR" shell input keyevent DPAD_DOWN
    sleep 0.5
    capture "02_home_down"
    adb -s "$TV_ADDR" shell input keyevent DPAD_RIGHT
    sleep 0.5
    capture "03_home_right"
    adb -s "$TV_ADDR" shell input keyevent DPAD_DOWN
    sleep 0.5
    capture "04_home_favs"
    ;;
  library)
    adb -s "$TV_ADDR" shell am start -n com.aethertv.launcher/.ui.library.AppLibraryActivity
    sleep 1.2
    capture "01_library_initial"
    adb -s "$TV_ADDR" shell input keyevent DPAD_RIGHT
    sleep 0.4
    capture "02_library_right"
    ;;
  settings)
    adb -s "$TV_ADDR" shell am start -n com.aethertv.launcher/.ui.settings.LauncherSettingsActivity
    sleep 1.2
    capture "01_settings_initial"
    adb -s "$TV_ADDR" shell input keyevent DPAD_RIGHT
    sleep 0.4
    capture "02_settings_detail"
    ;;
esac
