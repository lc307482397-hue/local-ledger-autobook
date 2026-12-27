#!/system/bin/sh
# Fixed allow-list controller. No chmod of system paths, policy writes, networking, APKs or payment actions.
umask 077
MODDIR=${0%/*}
DATA=/data/adb/localledger
CLASS=org.localledger.module.RootMain
fail() { printf '{"ok":false,"error":"%s"}\n' "$1"; exit 1; }
[ "$(id -u)" = 0 ] || fail ROOT_REQUIRED
case "$MODDIR" in /data/adb/modules/localledger_autobook) ;; *) fail MODULE_PATH_UNSAFE;; esac
[ ! -L "$MODDIR" ] && [ ! -L "$DATA" ] || fail DATA_PATH_UNSAFE
pid_value() {
  PID=
  [ -r "$DATA/pid" ] && IFS= read -r PID < "$DATA/pid"
  case "$PID" in ''|*[!0-9]*) return 1;; esac
  [ "$PID" -gt 1 ] 2>/dev/null
}
running() {
  pid_value || return 1
  [ -r "/proc/$PID/cmdline" ] || return 1
  tr '\000' '\n' < "/proc/$PID/cmdline" | (
    HAVE_CLASS=0; HAVE_COMMAND=0
    while IFS= read -r ARG; do
      [ "$ARG" = "$CLASS" ] && HAVE_CLASS=1
      [ "$ARG" = daemon ] && HAVE_COMMAND=1
    done
    [ "$HAVE_CLASS" = 1 ] && [ "$HAVE_COMMAND" = 1 ]
  )
}
java_command() {
  [ -f "$MODDIR/ledger.jar" ] && [ ! -L "$MODDIR/ledger.jar" ] || fail PAYLOAD_MISSING
  CLASSPATH="$MODDIR/ledger.jar" /system/bin/app_process /system/bin "$CLASS" "$@" 2>/dev/null
}
status_json() {
  read_json_file() {
    REPORT=null
    FILE=$1
    LIMIT=$2
    if [ -f "$FILE" ] && [ ! -L "$FILE" ]; then
      SIZE=$(stat -c %s "$FILE" 2>/dev/null || printf '0')
      case "$SIZE" in ''|*[!0-9]*) SIZE=0;; esac
      if [ "$SIZE" -gt 0 ] && [ "$SIZE" -le "$LIMIT" ]; then
        CANDIDATE=$(cat "$FILE" 2>/dev/null || printf '')
        CLEAN=$(printf '%s' "$CANDIDATE" | tr -d '\r\n')
        case "$CANDIDATE" in
          \{*\}) [ "$CLEAN" = "$CANDIDATE" ] && REPORT=$CANDIDATE;;
        esac
      fi
    fi
  }
  read_json_file "$DATA/status.json" 16384
  STATUS_REPORT=$REPORT
  read_json_file "$DATA/bootstrap.json" 4096
  BOOTSTRAP_REPORT=$REPORT
  read_json_file "$DATA/command.json" 4096
  COMMAND_REPORT=$REPORT
  ENABLED=false
  [ -f "$DATA/enabled" ] && [ ! -L "$DATA/enabled" ] && ENABLED=true
  RUNNING=false
  running && RUNNING=true
  printf '{"ok":true,"state":%s,"bootstrap":%s,"commandDiagnostic":%s,"enabled":%s,"running":%s}\n' "$STATUS_REPORT" "$BOOTSTRAP_REPORT" "$COMMAND_REPORT" "$ENABLED" "$RUNNING"
}
CMD=${1:-status}
case "$CMD" in
  status|diagnostics)
    [ "$#" -le 1 ] || fail INVALID_ARGUMENT
    # Status is intentionally read-only and shell-only; it must work even when Java cannot start.
    if [ -e "$DATA" ]; then
      [ -d "$DATA" ] && [ "$(readlink -f "$DATA")" = "$DATA" ] || fail DATA_PATH_UNSAFE
      [ "$(stat -c %u "$DATA" 2>/dev/null)" = 0 ] || fail DATA_OWNER_UNSAFE
      for FILE in "$DATA"/* "$DATA"/.[!.]*; do
        [ ! -L "$FILE" ] || fail DATA_PATH_UNSAFE
      done
    fi
    status_json
    exit 0
    ;;
esac
mkdir -p "$DATA" || fail DATA_UNAVAILABLE
[ "$(readlink -f "$DATA")" = "$DATA" ] || fail DATA_PATH_UNSAFE
[ "$(stat -c %u "$DATA")" = 0 ] || fail DATA_OWNER_UNSAFE
chmod 0700 "$DATA" || fail DATA_MODE_UNSAFE
# Refuse links even for files that are not currently used (and broken links).
for FILE in "$DATA"/* "$DATA"/.[!.]*; do
  [ ! -L "$FILE" ] || fail DATA_PATH_UNSAFE
done
case "$CMD" in
  bootcheck)
    [ "$#" = 1 ] || fail INVALID_ARGUMENT
    [ -f "$MODDIR/ledger.jar" ] && [ ! -L "$MODDIR/ledger.jar" ] || fail PAYLOAD_MISSING
    # One-shot bootstrap diagnostic; it does not enable or start the collector.
    java_command bootcheck
    ;;
  ledger|export)
    [ "$#" = 1 ] || fail INVALID_ARGUMENT
    java_command "$CMD"
    ;;
  notifytest)
    # One-shot probe: renders the real capsule, then returns the outcome.
    [ "$#" = 1 ] || fail INVALID_ARGUMENT
    [ -f "$MODDIR/ledger.jar" ] && [ ! -L "$MODDIR/ledger.jar" ] || fail PAYLOAD_MISSING
    # rc24: never let this probe block the command channel. It used to run in the foreground
    # while the entry point slept 10s after reporting, so the WebUI waited ~13s and looked
    # frozen. Run it detached, poll for at most 8s, and answer with an honest snapshot if the
    # child wedges (for example a su prompt nobody can answer).
    mkdir -p "$DATA" 2>/dev/null
    PROBE="$DATA/notifytest.$$.out"
    # Open before forking: a late-starting child must not recreate an already-removed path.
    # Per-controller PID also isolates concurrent read-only test commands.
    ( umask 077; set -C; : > "$PROBE" ) || fail PROBE_OUTPUT_UNAVAILABLE
    exec 3> "$PROBE" || fail PROBE_OUTPUT_UNAVAILABLE
    CLASSPATH="$MODDIR/ledger.jar" /system/bin/app_process /system/bin "$CLASS" notifytest </dev/null >&3 2>/dev/null 3>&- &
    PROBE_PID=$!
    exec 3>&-
    PROBE_TICKS=0
    PROBE_LIMIT=40
    while [ "$PROBE_TICKS" -lt "$PROBE_LIMIT" ]; do
      kill -0 "$PROBE_PID" 2>/dev/null || break
      if ! sleep 0.2 2>/dev/null; then
        # A toybox build without fractional sleep would make 40 ticks take 40s; drop to a
        # whole-second budget instead of stalling the page.
        PROBE_LIMIT=8
        sleep 1
      fi
      PROBE_TICKS=$((PROBE_TICKS + 1))
    done
    if kill -0 "$PROBE_PID" 2>/dev/null; then
      kill -9 "$PROBE_PID" 2>/dev/null
      wait "$PROBE_PID" 2>/dev/null
      printf '{"ok":true,"slow":true,"notify":{"state":"CAPSULE_ONLY","live":"TIMEOUT","liveDetail":"自检超时，未确认显示结果","toast":"DISABLED","toastDetail":"","buzz":"UNKNOWN","liveFailures":0,"liveOff":false}}\n'
    elif [ -s "$PROBE" ]; then
      cat "$PROBE"
    else
      printf '{"ok":true,"slow":true,"notify":{"state":"CAPSULE_ONLY","live":"NO_OUTPUT","liveDetail":"测试进程没有返回结果","toast":"DISABLED","toastDetail":"","buzz":"UNKNOWN","liveFailures":0,"liveOff":false}}\n'
    fi
    rm -f "$PROBE"
    ;;
  confirm|delete)
    [ "$#" = 2 ] || fail INVALID_ARGUMENT
    case "$2" in ''|0*|*[!0-9]*) fail INVALID_ID;; esac
    [ "${#2}" -le 15 ] || fail INVALID_ID
    java_command "$CMD" "$2"
    ;;
  start|boot)
    [ "$#" = 1 ] || fail INVALID_ARGUMENT
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || fail MODULE_DISABLED
    [ "$(getprop ro.build.version.sdk)" -ge 34 ] 2>/dev/null || fail ANDROID_14_REQUIRED
    [ "$CMD" != boot ] || [ -f "$DATA/enabled" ] || { printf '{"ok":true,"message":"NOT_ENABLED"}\n'; exit 0; }
    [ ! -L "$DATA/enabled" ] || fail DATA_PATH_UNSAFE
    : > "$DATA/enabled"
    chmod 0600 "$DATA/enabled"
    if running; then
      # An in-place module update leaves the old daemon running old code, and a plain
      # ALREADY_RUNNING answer would keep it that way for the whole uptime. Compare the build
      # recorded in the snapshot with this install and replace only a verified stale process.
      SNAP_VERSION=$(sed -n 's/.*"version":"\([^"]*\)".*/\1/p' "$DATA/status.json" 2>/dev/null | head -n 1)
      MOD_VERSION=$(sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null | head -n 1)
      if [ -n "$SNAP_VERSION" ] && [ -n "$MOD_VERSION" ] && [ "$SNAP_VERSION" != "$MOD_VERSION" ]; then
        pid_value && kill "$PID" 2>/dev/null
        WAIT=0
        while [ "$WAIT" -lt 5 ] && running; do sleep 1; WAIT=$((WAIT + 1)); done
        running && fail STALE_DAEMON_BUSY
      else
        printf '{"ok":true,"message":"ALREADY_RUNNING"}\n'; exit 0
      fi
    fi
    [ -f "$MODDIR/ledger.jar" ] && [ ! -L "$MODDIR/ledger.jar" ] || fail PAYLOAD_MISSING
    # Java session.lock is the authoritative cross-process lock, including concurrent starts.
    CLASSPATH="$MODDIR/ledger.jar" /system/bin/app_process /system/bin "$CLASS" daemon </dev/null >/dev/null 2>&1 &
    printf '{"ok":true,"message":"START_REQUESTED"}\n'
    ;;
  stop)
    [ "$#" = 1 ] || fail INVALID_ARGUMENT
    rm -f "$DATA/enabled" || fail DISABLE_FAILED
    # Daemon exits within its next bounded scan. Never kill an unverified PID.
    printf '{"ok":true,"message":"STOP_REQUESTED"}\n'
    ;;
  *) fail UNKNOWN_COMMAND;;
esac
