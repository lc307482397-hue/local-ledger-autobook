package org.localledger.autobook;

/**
 * Notification wording. Kept free of Android types so the exact text the user sees can be
 * unit tested; a wrong amount here is as bad as a wrong ledger row.
 */
public final class NotifyText {
    private NotifyText() { }

    public static String title(int autoCount, long autoCents, int pendingCount, long pendingCents) {
        if (autoCount > 0 && pendingCount == 0) {
            return autoCount == 1 ? "已记账 " + money(autoCents)
                    : "已记账 " + autoCount + " 笔 · " + money(autoCents);
        }
        if (autoCount == 0 && pendingCount > 0) {
            return pendingCount == 1 ? "待确认 " + money(pendingCents)
                    : "待确认 " + pendingCount + " 笔 · " + money(pendingCents);
        }
        if (autoCount > 0) return "已记账 " + autoCount + " 笔 · " + money(autoCents);
        return "";
    }

    public static String body(String merchant, int autoCount, int pendingCount) {
        String name = merchant == null || merchant.isEmpty() ? "一笔记录" : merchant;
        if (autoCount == 0) return name + " · 打开模块核对后再确认";
        return autoCount == 1 ? name : name + " 等 " + autoCount + " 笔";
    }

    public static String money(long cents) {
        long safe = Math.max(0L, cents);
        long fen = safe % 100L;
        return "¥" + (safe / 100L) + "." + (fen < 10 ? "0" : "") + fen;
    }

    /**
     * Collapsed capsule text for Android 16 Live Updates (ColorOS 流体云). The system only
     * renders ~7 characters in the status-bar capsule, so this must stay short: the amount
     * alone for a booked payment, a short count for a batch, or a marker for a pending
     * transfer. The full title/body still appear in the expanded card and notification.
     */
    public static String capsule(int autoCount, long autoCents, int pendingCount, long pendingCents) {
        if (autoCount == 1 && pendingCount == 0) return money(autoCents);
        if (autoCount > 1) return autoCount + "笔";
        if (pendingCount > 0) return pendingCount == 1 ? "待确认" : pendingCount + "笔待确认";
        return "";
    }
}
