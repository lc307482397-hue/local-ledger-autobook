package org.localledger.autobook;

import java.util.Calendar;

/**
 * Alipay's service-message list is a history, not a receipt. When the collector scans it as a
 * fallback for a payment completed in another app, only cards stamped within a short window may
 * be booked; otherwise opening last month's list would replay every old transaction as today.
 *
 * <p>Alipay prints a bare {@code HH:mm} for today's cards and prefixes older ones with
 * {@code 昨天/前天/MM-dd}, so anything that is not a bare clock stamp is rejected. A card just
 * after midnight is correctly treated as a few minutes old, not as twenty-four hours in the
 * future.
 */
public final class ListRecency {
    /** Long enough to cover a missed completion, short enough not to replay yesterday's list. */
    public static final long WINDOW_MS = 30L * 60L * 1000L;
    private static final long HALF_DAY_MS = 12L * 60L * 60L * 1000L;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    private ListRecency() { }

    public static boolean recent(PaymentParser.Result result, long now, long windowMs) {
        if (result == null || result.timeLabel == null || result.timeLabel.isEmpty()) return true;
        String label = result.timeLabel.trim();
        if (!label.matches("\\d{1,2}:\\d{2}")) return false;
        int colon = label.indexOf(':');
        int hour = Integer.parseInt(label.substring(0, colon));
        int minute = Integer.parseInt(label.substring(colon + 1));
        if (hour > 23 || minute > 59) return false;
        Calendar clock = Calendar.getInstance();
        clock.setTimeInMillis(now);
        clock.set(Calendar.HOUR_OF_DAY, hour);
        clock.set(Calendar.MINUTE, minute);
        clock.set(Calendar.SECOND, 0);
        clock.set(Calendar.MILLISECOND, 0);
        long stamp = clock.getTimeInMillis();
        long age = now - stamp;
        if (age < -HALF_DAY_MS) { stamp -= DAY_MS; age += DAY_MS; }
        if (age < -2L * 60L * 1000L) return false;
        return age <= windowMs;
    }
}
