#!/bin/sh
set -eu
BASE=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
BUILD=$(mktemp -d /tmp/localledger-tests.XXXXXX)
trap 'rm -rf "$BUILD"' EXIT HUP INT TERM
SRC="$BASE/src/org/localledger/autobook/PaymentParser.java"
MOD="$BASE/src/org/localledger/module"
TEST="$BASE/tests"
javac --release 8 -encoding UTF-8 -Xlint:all -Xlint:-options -Werror -d "$BUILD" \
  "$SRC" "$BASE/src/org/localledger/autobook/ScreenCollector.java" \
  "$BASE/src/org/localledger/autobook/ListRecency.java" \
  "$TEST/PaymentParserTest.java" "$TEST/PaymentParserNewFormatsTest.java" \
  "$TEST/PaymentParserPendingTransferTest.java" "$TEST/PaymentParserPromotionTest.java" "$TEST/SafeCollectorTest.java" \
  "$TEST/ScreenCollectorTest.java" \
  "$MOD/SafeCollector.java" "$MOD/Csv.java" "$MOD/SessionGate.java" "$TEST/CoreTest.java" "$MOD/DiagnosticCodes.java" "$TEST/DiagnosticCodesTest.java" \
  "$MOD/Ledger.java" "$MOD/LedgerInitException.java" "$MOD/FileLedgerStore.java" "$TEST/FileLedgerStoreTest.java" \
  "$TEST/AlipayServiceCardsTest.java" "$TEST/AlipaySuccessPageTest.java" \
  "$BASE/src/org/localledger/autobook/NotifyText.java" "$TEST/NotifyTextTest.java" \
  "$BASE/src/org/localledger/autobook/NotificationReceipt.java" "$TEST/NotificationReceiptTest.java" \
  "$TEST/TransferPagesTest.java"
java -ea -cp "$BUILD" org.localledger.autobook.PaymentParserTest
java -ea -cp "$BUILD" org.localledger.autobook.PaymentParserNewFormatsTest
java -ea -cp "$BUILD" org.localledger.autobook.PaymentParserPendingTransferTest
java -ea -cp "$BUILD" org.localledger.autobook.PaymentParserPromotionTest
java -ea -cp "$BUILD" org.localledger.autobook.ScreenCollectorTest
java -ea -cp "$BUILD" org.localledger.module.SafeCollectorTest
java -ea -cp "$BUILD" org.localledger.module.CoreTest
java -ea -cp "$BUILD" org.localledger.module.DiagnosticCodesTest
java -ea -cp "$BUILD" FileLedgerStoreTest
java -ea -cp "$BUILD" AlipayServiceCardsTest
java -ea -cp "$BUILD" AlipaySuccessPageTest
java -ea -cp "$BUILD" NotifyTextTest
java -ea -cp "$BUILD" NotificationReceiptTest
java -ea -cp "$BUILD" TransferPagesTest
javac --release 8 -encoding UTF-8 -Xlint:all -Xlint:-options -Werror -d "$BUILD" \
  "$MOD/HeadlessFonts.java" "$MOD/CapsuleProtocol.java" "$MOD/CapsuleLayout.java" "$MOD/CapsuleNotice.java" "$TEST/CapsuleRuntimeTest.java"
java -ea -cp "$BUILD" org.localledger.module.CapsuleRuntimeTest
# The fallback selector can only be compiled with android.jar on the classpath; skip when no
# SDK is present so the rest of the suite still runs on a bare JDK.
AJ=${ANDROID_JAR:-}
if [ -z "$AJ" ]; then
  for candidate in "${ANDROID_HOME:-}/platforms/android-"*/android.jar \
                   "${ANDROID_SDK_ROOT:-}/platforms/android-"*/android.jar \
                   /opt/android-sdk/platforms/android-*/android.jar; do
    if [ -f "$candidate" ]; then AJ=$candidate; break; fi
  done
fi
if [ -n "$AJ" ] && [ -f "$AJ" ]; then
  javac --release 8 -encoding UTF-8 -Xlint:-options -cp "$AJ" -d "$BUILD" \
    "$BASE/src/org/localledger/autobook/PaymentParser.java" \
    "$MOD/Ledger.java" "$MOD/LedgerInitException.java" "$MOD/LedgerStore.java" \
    "$MOD/FileLedgerStore.java" "$MOD/Stores.java" "$MOD/SafeFiles.java" \
    "$MOD/DiagnosticCodes.java" "$MOD/SessionGate.java" "$MOD/Csv.java" "$TEST/StoresTest.java"
  java -ea -cp "$BUILD" StoresTest
else
  echo "StoresTest skipped: android.jar not found"
fi
if command -v python3 >/dev/null 2>&1; then
  python3 "$TEST/control_status_test.py"
  python3 "$TEST/service_supervisor_test.py"
  python3 "$TEST/control_notify_test.py"
  python3 "$TEST/capsule_isolation_test.py"
  python3 "$TEST/capsule_compact_test.py"
  python3 "$TEST/capsule_warm_test.py"
  python3 "$TEST/notice_channel_test.py"
fi
# Runs the real app.js validators in a stub DOM; needs node, skipped on a bare JDK host.
if command -v node >/dev/null 2>&1; then
  node "$TEST/webui_contract_test.js"
else
  echo "WebUI contract test skipped: node not found"
fi
