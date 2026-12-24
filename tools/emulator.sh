#!/usr/bin/env bash
# Run the test emulator, and be the only way the bench tools reach adb.
# The owner's phone is on the same adb server: every call here names an emulator serial.
set -euo pipefail

usage() {
  cat >&2 <<'USAGE'
usage: tools/emulator.sh start [extra emulator flags, e.g. -wipe-data]
       tools/emulator.sh wait [seconds] | status | stop
       tools/emulator.sh adb <adb command> [args...]
EMULATOR_SERIAL picks the emulator (default emulator-5554).
USAGE
  exit 2
}

serial=${EMULATOR_SERIAL:-emulator-5554}
[[ $serial =~ ^emulator-[0-9]+$ ]] || { echo "refusing '$serial': only emulator-<port> serials are allowed" >&2; exit 3; }
sdk=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}
adb=$sdk/platform-tools/adb
[ -x "$adb" ] || { echo "no adb in $sdk; set ANDROID_HOME" >&2; exit 1; }

a() { "$adb" -s "$serial" "$@"; }
running() { [ "$(a get-state 2>/dev/null)" = device ]; }
booted() { [ "$(a shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }
wait_boot() {
  local end=$((SECONDS + ${1:-180}))
  until booted; do
    [ $SECONDS -lt $end ] || { echo "$serial did not boot in time; log: $log" >&2; return 1; }
    sleep 2
  done
}

# The lock screen can appear a few seconds after boot_completed, so wait before looking.
locked() {
  sleep 5
  a shell input keyevent KEYCODE_WAKEUP
  a shell wm dismiss-keyguard
  sleep 2
  a shell dumpsys window | grep -q 'isKeyguardShowing=true'
}

log=${TMPDIR:-/tmp}/agentlab-$serial.log
cmd=${1:-}
[ $# -gt 0 ] && shift
case $cmd in
  start)
    if running; then
      echo "$serial is already running; make sure nobody else is using it"
    else
      nohup "$sdk/emulator/emulator" -avd agentlab -port "${serial#emulator-}" \
        -no-window -no-audio -no-boot-anim -no-snapshot "$@" >"$log" 2>&1 &
    fi
    wait_boot
    # A PIN left by an earlier check keeps app storage locked; 1234 is the bench's PIN.
    a shell locksettings clear --old 1234 >/dev/null 2>&1 || true
    # A lock screen raised for that PIN can outlive it, deaf to input; a second boot drops it.
    if locked; then
      a reboot
      sleep 10
      wait_boot
      ! locked || { echo "$serial is locked (unknown PIN?); 'stop', then 'start -wipe-data' erases it" >&2; exit 1; }
    fi
    echo "$serial ready" ;;
  wait) wait_boot "${1:-180}"; echo "$serial ready" ;;
  status) if running; then booted && echo "$serial ready" || echo "$serial booting"; else echo "$serial not running"; fi ;;
  stop)
    running || { echo "$serial not running"; exit 0; }
    a emu kill >/dev/null
    for _ in $(seq 30); do running || break; sleep 1; done
    ! running || { echo "$serial is still running" >&2; exit 1; }
    echo "$serial stopped" ;;
  adb)
    # No global options or server commands: they could redirect the call or drop the phone.
    case ${1:-} in
      ''|-*|connect|disconnect|pair|kill-server|start-server|reconnect|tcpip|usb) usage ;;
    esac
    exec "$adb" -s "$serial" "$@" ;;
  *) usage ;;
esac
