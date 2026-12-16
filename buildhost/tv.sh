#!/bin/bash
# Drive SolidState on a TV from the build host, through a container that already holds an
# authorised ADB key (never pair a new key casually: the TV shows a prompt over whatever is on).
# Run on the build host; settings come from the environment (see local.env.example):
#   TV=<ip:port> ADB_IMAGE=<image with adb> ADB_KEYS=<folder holding the authorised .android keys>
#   bash tv.sh install     install out/solidstate.apk (-r, keeps data); does not start it
#   bash tv.sh playing     show the focused app and any PLAYING media session
#   bash tv.sh launch      start the app (interrupts the TV: check `playing` first)
#   bash tv.sh home        press Home: back to the TV's own home screen
#   bash tv.sh shot <png>  screenshot into out/
#   bash tv.sh log         the app's recent log lines
#   bash tv.sh key <KEYCODE...>  press remote keys in order (DPAD_DOWN, DPAD_CENTER, BACK, ...)
set -euo pipefail
: "${TV:?TV=ip:port}" "${ADB_IMAGE:?ADB_IMAGE}" "${ADB_KEYS:?ADB_KEYS}"
B=${SOLIDSTATE_BUILD:-/mnt/cache/appdata/solidstate/build}
PKG=io.github.schaff150.solidstate
a() { docker run --rm --network host -v "$ADB_KEYS:/root/.android:rw" -v "$B/out:/out" --entrypoint /bin/sh "$ADB_IMAGE" \
        -c 'adb connect "$0" >/dev/null; adb -s "$0" "$@"' "$TV" "$@"; }
case "${1:-}" in
  install) a install -r /out/solidstate.apk; a shell dumpsys package $PKG | grep -m2 -E 'versionName|versionCode' ;;
  playing) a shell 'dumpsys window | grep -m1 mCurrentFocus; dumpsys media_session | grep -B1 "state=PLAYING" | grep package' || true ;;
  launch) a shell am start -n $PKG/.MainActivity ;;
  home) a shell input keyevent KEYCODE_HOME ;;
  shot) a shell screencap -p /sdcard/ss.png; a pull /sdcard/ss.png "/out/$(basename "${2:-tv.png}")" >/dev/null; a shell rm /sdcard/ss.png; echo "$B/out/$(basename "${2:-tv.png}")" ;;
  log) a logcat -d -t 400 | grep -E 'SolidState|chromium|AndroidRuntime' | tail -60 || true ;;
  key) shift; a shell input keyevent "${@/#/KEYCODE_}" ;;
  *) sed -n '2,13p' "$0"; exit 1 ;;
esac
