package org.localledger.autobook;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * rc61: parse a payment-receipt notification such as WeChat's "微信支付 / 已支付¥23.49" or
 * Alipay's "支付宝 / 付款成功¥23.49". This is a strict, closed whitelist over a few bounded
 * notification text lines — no arbitrary chat, marketing or status-bar text can become an entry.
 *
 * <p>Only the two payment apps' own packages are ever handed here, and only a channel name plus
 * a currency-signed positive amount can produce a result. Merchant, order id and card clock stay
 * empty: a notification cannot reveal where or for what the money was spent, so the ledger shows
 * the channel as the merchant ("微信支付"/"支付宝").
 */
public final class NotificationReceipt {
    /** Matches the ledger's own cap: CNY 1,000,000. */
    private static final long MAX_CENTS = 100_000_000L;

    private NotificationReceipt() { }

    /** Currency-signed CNY amount, e.g. "¥23.49", "￥1,234", "¥ 0.98" (cents optional). */
    private static final Pattern SIGNED_MONEY = Pattern.compile(
            "[¥￥]\\s*([0-9]{1,3}(?:,[0-9]{3})*|[0-9]{1,7})(?:\\.([0-9]{1,2}))?(?![0-9.])");

    /** A success verb must share a line with the signed amount (or sit directly beside it). */
    private static final Pattern SUCCESS = Pattern.compile(
            "(?:已支付|已付款|支付成功|付款成功|交易成功|自动扣款成功)");
    /** Concrete payment-proof titles; a chat/group/service-account name never matches. */
    private static final String[] WECHAT_TITLES = {"微信支付", "支付凭证", "微信支付凭证"};
    private static final String[] ALIPAY_TITLES = {"支付宝", "支付凭证", "支付宝支付"};

    /** Incoming money, refunds, marketing and chat chatter must never be booked as expenses. */
    private static final String[] FORBIDDEN = {
            "退款", "退回", "已退", "收款", "收到", "转入", "收入", "到账", "入账", "提现",
            "红包", "领取", "充值", "返现", "返利", "高返", "优惠", "折扣", "积分", "活动",
            "向你转账", "向你付款", "待确认", "预计", "账单提醒", "还款提醒", "信用卡"
    };

    /** The merchant written for a notification-sourced entry, chosen by Chinese channel name. */
    public static String merchantFor(String channel) {
        if ("微信".equals(channel)) return PaymentParser.NOTICE_MERCHANT_WECHAT;
        if ("支付宝".equals(channel)) return PaymentParser.NOTICE_MERCHANT_ALIPAY;
        return "";
    }

    /**
     * Parse one notification's text lines (title first, then body/bigText). Returns null unless
     * the caller passed a whitelisted package, a concrete receipt title and one unambiguous,
     * currency-signed expense amount next to a success verb.
     */
    public static PaymentParser.Result parse(String packageName, List<String> lines) {
        if (lines == null || lines.isEmpty()) return null;
        final String channel;
        final String[] titles;
        if (PaymentParser.WECHAT.equals(packageName)) {
            channel = "微信"; titles = WECHAT_TITLES;
        } else if (PaymentParser.ALIPAY.equals(packageName)) {
            channel = "支付宝"; titles = ALIPAY_TITLES;
        } else {
            return null;
        }
        List<String> clean = new ArrayList<String>();
        for (String raw : lines) {
            if (raw == null) continue;
            String line = raw.replace('\u00a0', ' ').trim();
            if (line.length() > 200) return null; // bounded: never parse a dumped article
            for (int i = 0; i < line.length(); i++) {
                if (Character.isISOControl(line.charAt(i))) return null;
            }
            if (!line.isEmpty()) clean.add(line);
        }
        if (clean.isEmpty() || clean.size() > 8) return null;
        String joined = join(clean);
        for (String word : FORBIDDEN) if (joined.contains(word)) return null;

        boolean titled = false;
        for (String title : titles) {
            if (clean.get(0).equals(title) || clean.get(0).startsWith(title)) { titled = true; break; }
        }
        if (!titled) return null;

        Long cents = null;
        for (int i = 0; i < clean.size(); i++) {
            String line = clean.get(i);
            Matcher money = SIGNED_MONEY.matcher(line);
            if (!money.find()) continue;
            String whole = money.group(1), frac = money.group(2);
            // A single currency-signed amount on the whole notification, with a success verb on
            // the same line or the immediately preceding one; anything else is ambiguous.
            if (money.find()) return null;
            boolean success = SUCCESS.matcher(line).find()
                    || (i > 0 && SUCCESS.matcher(clean.get(i - 1)).find());
            if (!success) continue;
            long value = money(whole, frac);
            if (value <= 0 || value > MAX_CENTS) return null;
            if (cents != null && cents.longValue() != value) return null; // two amounts conflict
            cents = Long.valueOf(value);
        }
        if (cents == null) return null;
        return new PaymentParser.Result(cents.longValue(), merchantFor(channel), "", channel,
                PaymentParser.KIND_PAYMENT, false, "支付凭证通知自动入账");
    }

    private static long money(String whole, String frac) {
        String digits = whole.replace(",", "");
        String text = frac == null ? digits : digits + "." + frac;
        double yuan = Double.parseDouble(text);
        return Math.round(yuan * 100d);
    }

    private static String join(List<String> lines) {
        StringBuilder out = new StringBuilder();
        for (String line : lines) out.append(line).append('\n');
        return out.toString();
    }
}
