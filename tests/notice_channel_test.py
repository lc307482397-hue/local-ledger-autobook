#!/usr/bin/env python3
"""rc61: source-contract checks for the payment-receipt notification channel; no device claim."""
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
root = (ROOT / 'src/org/localledger/module/RootMain.java').read_text()
receipt = (ROOT / 'src/org/localledger/autobook/NotificationReceipt.java').read_text()
sqlite = (ROOT / 'src/org/localledger/module/LedgerStore.java').read_text()
file = (ROOT / 'src/org/localledger/module/FileLedgerStore.java').read_text()
build = (ROOT / 'build.py').read_text()
checks = 0

def check(value, label):
    global checks
    checks += 1
    assert value, label

# ---- event subscription is restricted to the two payment apps ----
check('AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED' in root,
      'notification events are subscribed')
check('info.packageNames = new String[]{PaymentParser.WECHAT, PaymentParser.ALIPAY}' in root,
      'event delivery stays restricted to WeChat and Alipay')
check('readNotice(pkg, event)' in root and 'NotificationReceipt.parse(pkg, lines)' in root,
      'notification text goes only through the strict whitelist parser')
check('lines.clear(); // Raw notification text never leaves transient memory' in root,
      'raw notification text is cleared in a finally block')
check('"android.title"' in root and '"android.text"' in root and '"android.bigText"' in root,
      'bounded extras are read with event text as fallback')
check('noticeQueue.size() < 16' in root and 'eventPending = true' in root,
      'parsed results queue up without blocking the event callback')
check('drainNotices(store)' in root and 'if (!allowedScreen())' in root,
      'queue is drained on the main loop only while screen is allowed')
check('Notifier.booked(added, result.cents, 0, 0L,' in root,
      'a booked notification still shows the capsule feedback')
check('noticesSeen, noticesBooked' in root and '"noticesSeen"' in root,
      'diagnostics report notification capture')

# ---- parser is a closed whitelist, never free text ----
check('SIGNED_MONEY' in receipt and '[¥￥]' in receipt and 'SUCCESS' in receipt,
      'requires a currency-signed amount and a success verb')
check('FORBIDDEN' in receipt and '退款' in receipt and '收款' in receipt and '红包' in receipt,
      'incoming/refund/marketing words are rejected')
check('WECHAT_TITLES' in receipt and 'ALIPAY_TITLES' in receipt,
      'requires a concrete payment-receipt title')
check('line.length() > 200' in receipt and 'clean.size() > 8' in receipt,
      'input is bounded')
check('PaymentParser.KIND_PAYMENT, false,' in receipt,
      'notification result is auto-booked, never a review candidate')

# ---- both backends dedupe notification placeholder against a real shop ----
check('PaymentParser.isNoticeMerchant(r.merchant)' in file
      and 'PaymentParser.isNoticeMerchant(existing.merchant)' in file
      and '"通知凭证"' in file, 'file backend cross-source dedupe and source label')
check('PaymentParser.isNoticeMerchant(r.merchant)' in sqlite
      and 'PaymentParser.NOTICE_MERCHANT_WECHAT' in sqlite
      and '"通知凭证"' in sqlite, 'sqlite backend cross-source dedupe and source label')

check("'src/org/localledger/autobook/NotificationReceipt.java'" in build,
      'notification parser is packaged')
print('Notice channel checks:', checks, 'passed (source contract; no device claim)')
