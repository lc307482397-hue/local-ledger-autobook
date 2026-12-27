package org.localledger.module;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;

/**
 * rc51: the receipt overlay's whitelisted content. The child process only ever accepts a
 * channel code, an amount, a base64url merchant token (bounded) and a payment/transfer flag;
 * it never sees arbitrary styled text.
 */
final class CapsuleNotice {
    /** Ten digits keeps the argv token numeric and bounded; roughly 99,999,999.99 CNY. */
    static final long MAX_CENTS = 9_999_999_999L;

    private CapsuleNotice() { }

    static String mode(int autoCount, int pendingCount) {
        if (autoCount < 0 || pendingCount < 0) throw new IllegalArgumentException("INVALID_COUNT");
        if (autoCount == 0 && pendingCount == 0) return "NONE";
        return pendingCount > 0 ? (autoCount > 0 ? "MIXED" : "REVIEW") : "BOOKED";
    }

    static boolean valid(String mode) {
        return "BOOKED".equals(mode) || "REVIEW".equals(mode)
                || "MIXED".equals(mode) || "TEST".equals(mode);
    }

    /**
     * A = Alipay, W = WeChat, N = no channel. The Chinese ledger names are accepted here so the
     * caller keeps a single source of truth; the child only ever sees an argv-safe code.
     */
    static String icon(String channel) {
        if (channel == null || channel.isEmpty() || "N".equals(channel)) return "N";
        if ("支付宝".equals(channel) || "A".equals(channel)) return "A";
        if ("微信".equals(channel) || "W".equals(channel)) return "W";
        throw new IllegalArgumentException("INVALID_NOTICE_CHANNEL");
    }

    /** P = payment, T = transfer. */
    static String kindCode(String kind) {
        return "转账".equals(kind) || "T".equals(kind) ? "T" : "P";
    }

    static String typeText(String kindCode) {
        return "T".equals(kindCode) ? "转账 · 自动识别" : "支出 · 自动识别";
    }

    static String noteText(String iconCode, String kindCode) {
        String channel = "A".equals(iconCode) ? "支付宝" : "W".equals(iconCode) ? "微信" : "自动";
        return "备注：" + channel + " · " + ("T".equals(kindCode) ? "转账" : "付款");
    }

    /** Base64url (no padding) so argv stays ASCII-safe for any merchant name. */
    static String encodeMerchant(String merchant) {
        String clean = clean(merchant);
        if (clean.isEmpty()) return "";
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(clean.getBytes(StandardCharsets.UTF_8));
    }

    static String merchant(String token) {
        if (token == null || token.isEmpty()) return "已识别消费";
        try {
            String text = clean(new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8));
            return text.isEmpty() ? "已识别消费" : text;
        } catch (IllegalArgumentException bad) {
            return "已识别消费";
        }
    }

    private static String clean(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length() && out.length() < 18; i++) {
            char ch = text.charAt(i);
            if (ch < 0x20 || ch == 0x7f) continue;
            out.append(ch);
        }
        return out.toString().trim();
    }

    /** "¥40.00" with grouped thousands. */
    static String amount(long cents) {
        if (cents < 0 || cents > MAX_CENTS) throw new IllegalArgumentException("INVALID_NOTICE_AMOUNT");
        return String.format(Locale.US, "¥%,d.%02d", cents / 100L, cents % 100L);
    }

    /** Receipt serial: NO. + four hex digits, stable for the same minute and amount. */
    static String noText(long millis, long cents) {
        long value = (millis / 60000L + cents * 31L) & 0xFFFFL;
        return String.format(Locale.US, "NO.%04X", value);
    }

    static String timeText(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(millis));
    }

    /**
     * rc60: the restored static capsule wording. Alipay reads "已消费" and WeChat reads
     * "微信支付" — the user's own wording from the rc50 capsule.
     */
    static String text(String mode, String channel, long cents) {
        if (!valid(mode)) throw new IllegalArgumentException("INVALID_NOTICE_MODE");
        String icon = icon(channel);
        if (cents < 0 || cents > MAX_CENTS) throw new IllegalArgumentException("INVALID_NOTICE_AMOUNT");
        if (cents == 0) return "已记账";
        String amount = money(cents) + "元";
        if ("W".equals(icon)) return "微信支付" + amount;
        if ("A".equals(icon)) return "已消费" + amount;
        return "已记账" + amount;
    }

    /** Whole yuan keep both decimals: the receipt always reads like a paper bill. */
    static String money(long cents) {
        if (cents < 0 || cents > MAX_CENTS) throw new IllegalArgumentException("INVALID_NOTICE_AMOUNT");
        long yuan = cents / 100L;
        long fen = cents % 100L;
        return fen == 0 ? Long.toString(yuan) : String.format(Locale.US, "%d.%02d", yuan, fen);
    }
}
