#!/system/bin/sh
# Ledger deliberately survives uninstall. Removing consent makes a running daemon exit.
DATA=/data/adb/localledger
if [ -d "$DATA" ] && [ ! -L "$DATA" ] && [ "$(readlink -f "$DATA")" = "$DATA" ]; then
  rm -f "$DATA/enabled"
fi
