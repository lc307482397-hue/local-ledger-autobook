#!/system/bin/sh
# KernelSU/SukiSU late_start service. Data and consent survive updates.
MODDIR=${0%/*}
DATA=/data/adb/localledger
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
# late_start runs before sys.boot_completed, and framework services may still be starting.
# Wait in a background subshell so other modules are not delayed.
(
  i=0
  while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 300 ]; do
    [ -f "$DATA/enabled" ] || exit 0
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
    sleep 1
    i=$((i + 1))
  done
  [ "$(getprop sys.boot_completed)" = "1" ] || exit 0
  alive() {
    pid=""
    [ -r "$DATA/pid" ] && IFS= read -r pid < "$DATA/pid"
    case "$pid" in ''|*[!0-9]*) return 1;; esac
    [ "$pid" -gt 1 ] 2>/dev/null || return 1
    [ -r "/proc/$pid/cmdline" ] || return 1
    tr '\000' '\n' < "/proc/$pid/cmdline" | (
      have_class=0
      have_command=0
      while IFS= read -r arg; do
        [ "$arg" = org.localledger.module.RootMain ] && have_class=1
        [ "$arg" = daemon ] && have_command=1
      done
      [ "$have_class" = 1 ] && [ "$have_command" = 1 ]
    )
  }
  delay=2
  while :; do
    [ -f "$DATA/enabled" ] || break
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || break
    started_at=$(date +%s 2>/dev/null || printf '0')
    sh "$MODDIR/control.sh" boot >/dev/null 2>&1
    # app_process startup can be slow; wait for a verified command line before retrying.
    ready=0
    waited=0
    while [ "$waited" -lt 30 ]; do
      if alive; then ready=1; break; fi
      [ -f "$DATA/enabled" ] || break
      [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || break
      sleep 1
      waited=$((waited + 1))
    done
    if [ "$ready" = 1 ]; then
      # Supervise until the user disables the module or the verified daemon exits.
      while alive; do
        [ -f "$DATA/enabled" ] || exit 0
        [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
        sleep 5
      done
      # Reset backoff after a long healthy session; do not permanently give up after
      # transient Android/ROM process kills. Short crash loops remain capped at 30s.
      ended_at=$(date +%s 2>/dev/null || printf '0')
      case "$started_at:$ended_at" in *[!0-9:]*|:*) ;; *)
        uptime=$((ended_at - started_at))
        [ "$uptime" -ge 600 ] && delay=2
        ;;
      esac
    fi
    [ -f "$DATA/enabled" ] || break
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || break
    sleep "$delay"
    delay=$((delay * 2))
    [ "$delay" -le 30 ] || delay=30
  done
) &
