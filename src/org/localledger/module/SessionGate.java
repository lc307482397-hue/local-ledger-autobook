package org.localledger.module;

import org.localledger.autobook.PaymentParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/** Screen stability / session deduplication, with no screen text persistence. */
public final class SessionGate {
    private String active = "", key = "", candidate = "";
    private long candidateAt, absentAt = -1;
    private int samples;
    public SessionGate(String activeHash, String activeKey) {
        if (validHash(activeHash) && activeKey != null && activeKey.matches("page:[a-f0-9-]{36}")) {
            active = activeHash; key = activeKey;
        }
    }
    public SessionGate() { this("", ""); }
    public static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : bytes) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException("HASH_UNAVAILABLE"); }
    }
    public static boolean validHash(String s) { return s != null && s.matches("[a-f0-9]{64}"); }
    public static String fingerprint(String pkg, PaymentParser.Result r) {
        return hash(pkg + "|" + r.kind + "|" + r.cents + "|" + r.merchant + "|" + r.orderId
                + "|" + r.review + "|" + r.reason + "|" + r.timeLabel);
    }
    /**
     * Stability hash for the whole visible card set. A list screen holds many transactions, so
     * the session gate must settle on the page as a unit instead of one card at a time.
     */
    public static String fingerprintPage(String pkg, java.util.List<PaymentParser.Result> results) {
        StringBuilder builder = new StringBuilder(pkg);
        for (PaymentParser.Result r : results) {
            builder.append('|').append(r.kind).append(':').append(r.cents)
                    .append(':').append(r.merchant).append(':').append(r.orderId)
                    .append(':').append(r.timeLabel);
        }
        return hash(builder.toString());
    }
    /** Hard floor: two identical reads this far apart cannot be a half-drawn card. */
    private static final long SETTLE_MS = 400L;
    /**
     * A page that is still filling in keeps emitting accessibility content changes. If the
     * stream has been quiet for QUIET_MS, two reads 300ms apart are already conclusive; this
     * shaves the last fixed 100ms off a settled success page without accepting an animating one.
     */
    private static final long QUIET_SETTLE_MS = 300L;
    private static final long QUIET_MS = 120L;

    /** Call only for a successfully read, unlocked, complete and safe surface. */
    public String observe(String hash, long elapsed) { return observe(hash, elapsed, 0L); }

    public String observe(String hash, long elapsed, long quiet) {
        if (!validHash(hash)) throw new IllegalArgumentException("INVALID_FINGERPRINT");
        absentAt = -1;
        if (!hash.equals(candidate)) { candidate = hash; candidateAt = elapsed; samples = 1; return null; }
        samples++;
        long age = elapsed - candidateAt;
        boolean settled = age >= SETTLE_MS || (age >= QUIET_SETTLE_MS && quiet >= QUIET_MS);
        if (samples < 2 || !settled) return null;
        if (!hash.equals(active)) { active = hash; key = "page:" + UUID.randomUUID().toString(); }
        return key;
    }

    /**
     * The 300ms quiet path is only for one complete, non-review result. A list can gain a card
     * while the page is briefly quiet, and a review result may be missing the merchant line
     * that is still being drawn; both keep the 400ms floor.
     */
    public static boolean maySettleEarly(java.util.List<PaymentParser.Result> results) {
        return results != null && results.size() == 1 && !results.get(0).review;
    }

    /** True while a seen page still needs its confirming second sample. */
    public boolean pending() {
        return samples > 0 && !candidate.isEmpty()
                && (samples < 2 || !candidate.equals(active));
    }

    /**
     * Time until the next sample can possibly settle. The caller uses this as its poll delay,
     * so an early event wake cannot push the confirming sample a whole poll interval later.
     */
    public long waitHint(long elapsed) {
        if (!pending()) return 0L;
        long age = elapsed - candidateAt;
        if (age < QUIET_SETTLE_MS) return QUIET_SETTLE_MS - age;
        if (age < SETTLE_MS) return SETTLE_MS - age;
        return 0L;
    }
    /** Definitively different/blocked screen. Never read failed nodes as a transaction. */
    public void absent(long elapsed) {
        candidate = ""; samples = 0;
        if (absentAt < 0) absentAt = elapsed;
        if (elapsed - absentAt >= 3000) { active = ""; key = ""; }
    }
    public String activeHash() { return active; }
    public String activeKey() { return key; }
}
