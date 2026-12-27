package org.localledger.module;

import org.localledger.autobook.PaymentParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dependency-free fallback ledger: an append-only JSONL file replayed into memory.
 *
 * <p>It exists because SQLite inside a root {@code app_process} daemon can fail on platform
 * internals that no app-level code controls. This backend uses nothing beyond {@code java.io},
 * {@code java.nio} and {@code java.security}, so the module can always record and export.
 *
 * <p>Records are immutable per line, status changes are appended as patches, and the file is
 * compacted when it grows. Every mutation takes an exclusive file lock, so the WebUI command
 * process and the daemon can share the file safely.
 */
public final class FileLedgerStore implements Ledger {
    private static final Object JVM_LOCK = new Object();
    private static final int MAX_ENTRIES = 1000;
    private static final int MAX_EXPORT = 10000;
    private static final long DUP_WINDOW_MS = 180000L;
    private static final long COMPACT_BYTES = 512L * 1024L;
    private static final int COMPACT_LINES = 4000;

    private final File dir;
    private final File data;
    private final File lockFile;
    private String note = "";

    public FileLedgerStore(File dir) throws Exception {
        if (dir == null) throw new IllegalArgumentException("DATA_DIRECTORY");
        this.dir = dir;
        this.data = safeChild(dir, "ledger.jsonl");
        this.lockFile = safeChild(dir, "ledger.lock");
    }

    public String backend() { return "file"; }

    /** Free-form finite reason for the fallback, surfaced in status.json as a short token. */
    public void noteFallback(String value) { note = value == null ? "" : value; }

    public String fallbackNote() { return note; }

    public String meta(final String key) throws Exception {
        return locked(new Action<String>() {
            public String run() throws Exception {
                String value = load().meta.get(key);
                return value == null ? "" : value;
            }
        });
    }

    public void clearSession() throws Exception {
        locked(new Action<Void>() {
            public Void run() throws Exception {
                Snapshot s = load();
                if (empty(s.meta.get("active_hash")) && empty(s.meta.get("active_key"))) return null;
                appendAll(metaLine("active_hash", "") + metaLine("active_key", ""));
                return null;
            }
        });
    }

    public int add(final String pkg, final PaymentParser.Result r, final String pageKey,
                   final String fingerprint, final long timestamp) throws Exception {
        if (r == null || r.cents <= 0 || r.cents > 100000000 || r.merchant == null
                || r.merchant.length() > 160 || !SessionGate.validHash(fingerprint)
                || pageKey == null || !pageKey.matches("page:[a-f0-9-]{36}"))
            throw new IllegalArgumentException("INVALID_ENTRY");
        return locked(new Action<Integer>() {
            public Integer run() throws Exception {
                Snapshot s = load();
                String orderHash = r.orderId.isEmpty() ? ""
                        : SessionGate.hash(pkg + "|" + r.kind + "|" + r.orderId);
                // One page can hold several cards, so the page key cannot be the row identity.
                // Content plus the card clock stamp is stable across rescans and unique per card.
                String signature = SessionGate.hash(pkg + "|" + r.kind + "|" + r.cents + "|" + r.merchant
                        + "|" + r.timeLabel);
                // A card stamp means a multi-card list: identity must be the card itself.
                // Without one (chat/success page) the page key stays authoritative as before.
                String sourceKey = orderHash.isEmpty()
                        ? (r.timeLabel.isEmpty() ? pageKey : "card:" + signature)
                        : "order:" + orderHash;
                String session = metaLine("active_hash", fingerprint) + metaLine("active_key", pageKey);
                for (Rec existing : s.recs.values()) {
                    // Tombstones still count: deleting a row must not make the same page re-addable.
                    if (existing.sourceKey.equals(sourceKey)
                            || (!orderHash.isEmpty() && existing.orderHash.equals(orderHash))) {
                        appendAll(session);
                        return 0;
                    }
                }
                // A result page can be rediscovered under another page key (list -> detail ->
                // back), so identity for the short window is the content itself: same channel,
                // same kind/merchant/payee and same amount within three minutes is the same
                // transaction. rc61: a notification-sourced row carries only a channel placeholder
                // as its merchant, so when either side is such a placeholder identity falls back
                // to channel+kind+amount — that keeps a receipt notification and the matching
                // success-page entry (real shop name) from being booked twice.
                for (Rec existing : s.recs.values()) {
                    if (existing.status >= 0 && existing.created >= timestamp - DUP_WINDOW_MS
                            && existing.cents == r.cents
                            && r.channel.equals(existing.channel) && r.kind.equals(existing.kind)
                            && (r.merchant.equals(existing.merchant)
                                || PaymentParser.isNoticeMerchant(r.merchant)
                                || PaymentParser.isNoticeMerchant(existing.merchant))) {
                        appendAll(session);
                        return 0;
                    }
                }
                Rec rec = new Rec();
                rec.id = s.maxId + 1;
                rec.created = timestamp;
                rec.cents = r.cents;
                rec.merchant = r.merchant;
                rec.channel = r.channel;
                rec.kind = r.kind;
                // rc41: all recognised payments/transfers are booked as confirmed. review stays
                // an internal stability signal only and no longer produces a pending candidate.
                rec.status = 1;
                rec.reason = "";
                rec.source = PaymentParser.isNoticeMerchant(r.merchant) ? "通知凭证" : "前台成功页";
                rec.sourceKey = sourceKey;
                rec.orderHash = orderHash;
                rec.signature = signature;
                appendAll(addLine(rec) + session);

                s.recs.put(rec.id, rec);
                s.meta.put("active_hash", fingerprint);
                s.meta.put("active_key", pageKey);
                if (data.length() > COMPACT_BYTES || s.lines > COMPACT_LINES) compact(s);
                return 1;
            }
        });
    }

    public String entries() throws Exception {
        return locked(new Action<String>() {
            public String run() throws Exception {
                List<Rec> live = live(load());
                Collections.sort(live, new Comparator<Rec>() {
                    public int compare(Rec a, Rec b) {
                        if (a.created != b.created) return a.created < b.created ? 1 : -1;
                        return a.id < b.id ? 1 : a.id == b.id ? 0 : -1;
                    }
                });
                boolean truncated = live.size() > MAX_ENTRIES;
                int shown = Math.min(live.size(), MAX_ENTRIES);
                StringBuilder out = new StringBuilder(256 + shown * 180);
                out.append("{\"ok\":true,\"entries\":[");
                for (int i = 0; i < shown; i++) {
                    if (i > 0) out.append(',');
                    entryJson(out, live.get(i));
                }
                out.append("],\"truncated\":").append(truncated).append('}');
                return out.toString();
            }
        });
    }

    public String export() throws Exception {
        return locked(new Action<String>() {
            public String run() throws Exception {
                List<Rec> live = live(load());
                Collections.sort(live, new Comparator<Rec>() {
                    public int compare(Rec a, Rec b) {
                        if (a.created != b.created) return a.created < b.created ? -1 : 1;
                        return a.id < b.id ? -1 : a.id == b.id ? 0 : 1;
                    }
                });
                StringBuilder csv = new StringBuilder(
                        "\uFEFF编号,时间戳毫秒,金额元,商户,渠道,类型,状态,待确认原因,来源\r\n");
                int count = 0;
                for (Rec rec : live) {
                    if (count >= MAX_EXPORT) throw new IllegalStateException("EXPORT_LIMIT_REACHED");
                    count++;
                    csv.append(rec.id).append(',').append(rec.created).append(',')
                            .append(Csv.money(rec.cents)).append(',').append(Csv.cell(rec.merchant)).append(',')
                            .append(Csv.cell(rec.channel)).append(',').append(Csv.cell(rec.kind)).append(',')
                            .append(Csv.cell(rec.status == 1 ? "已确认" : "待确认")).append(',')
                            .append(Csv.cell(rec.reason)).append(',').append(Csv.cell(rec.source)).append("\r\n");
                }
                return "{\"ok\":true,\"csv\":" + quote(csv.toString()) + ",\"count\":" + count + "}";
            }
        });
    }

    public boolean confirm(final long id) throws Exception {
        return patch(id, 1);
    }

    public boolean delete(final long id) throws Exception {
        return patch(id, -1);
    }

    private boolean patch(final long id, final int status) throws Exception {
        return locked(new Action<Boolean>() {
            public Boolean run() throws Exception {
                Rec rec = load().recs.get(id);
                if (rec == null || rec.status < 0) return false;
                if (status == 1 && rec.status != 0) return false;
                StringBuilder line = new StringBuilder();
                line.append("{\"op\":\"set\",\"id\":").append(id)
                        .append(",\"status\":").append(status).append(",\"reason\":\"\"");
                if (status < 0) line.append(",\"merchant\":\"\"");
                line.append("}\n");
                appendAll(line.toString());
                return true;
            }
        });
    }

    public void close() { /* no handles are held between calls */ }

    // ---------------------------------------------------------------- storage

    private interface Action<T> { T run() throws Exception; }

    private <T> T locked(Action<T> action) throws Exception {
        synchronized (JVM_LOCK) {
            ensureFiles();
            try (RandomAccessFile handle = new RandomAccessFile(lockFile, "rw")) {
                FileLock lock = handle.getChannel().lock();
                try {
                    return action.run();
                } finally {
                    try { lock.release(); } catch (Throwable ignored) { }
                }
            }
        }
    }

    private void ensureFiles() throws Exception {
        if (!data.isFile()) {
            new RandomAccessFile(data, "rw").close();
            harden(data);
        }
        if (!lockFile.isFile()) {
            new RandomAccessFile(lockFile, "rw").close();
            harden(lockFile);
        }
    }

    private void appendAll(String block) throws Exception {
        if (block.isEmpty()) return;
        try (FileOutputStream out = new FileOutputStream(data, true)) {
            out.write(block.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        }
    }

    private void compact(Snapshot snapshot) throws Exception {
        StringBuilder out = new StringBuilder();
        for (Rec rec : snapshot.recs.values()) out.append(addLine(rec)).append('\n');
        for (Map.Entry<String, String> item : snapshot.meta.entrySet())
            out.append(metaLine(item.getKey(), item.getValue()));
        File temp = safeChild(dir, "ledger.jsonl.tmp");
        try (FileOutputStream stream = new FileOutputStream(temp, false)) {
            stream.write(out.toString().getBytes(StandardCharsets.UTF_8));
            stream.flush();
            stream.getFD().sync();
        }
        harden(temp);
        if (!temp.renameTo(data)) throw new Exception("RENAME_FAILED");
    }

    private Snapshot load() throws Exception {
        Snapshot snapshot = new Snapshot();
        if (!data.isFile()) return snapshot;
        List<String> lines = Files.readAllLines(data.toPath(), StandardCharsets.UTF_8);
        for (String line : lines) {
            if (line.isEmpty()) continue;
            snapshot.lines++;
            Map<String, String> object;
            try {
                object = parseObject(line);
            } catch (Throwable torn) {
                continue; // A crash mid-append can only leave an unparsable tail; skip it.
            }
            String op = object.get("op");
            if ("add".equals(op)) {
                Long id = number(object.get("id"));
                Long created = number(object.get("created"));
                Long cents = number(object.get("cents"));
                if (id == null || id <= 0 || created == null || cents == null || cents <= 0) continue;
                Rec rec = new Rec();
                rec.id = id;
                rec.created = created;
                rec.cents = cents;
                rec.merchant = text(object.get("merchant"));
                rec.channel = text(object.get("channel"));
                rec.kind = text(object.get("kind"));
                // rc41: retire pending review on read. A stored status 0 (candidate) is now
                // surfaced as confirmed so old held rows count in the ledger too. Tombstones
                // (<0) are untouched. No rewrite of the append-only file is needed.
                rec.status = normalizeStatus((int) numberOr(object.get("status"), 1L));
                rec.reason = rec.status == 1 ? "" : text(object.get("reason"));
                rec.source = text(object.get("source"));
                rec.sourceKey = text(object.get("source_key"));
                rec.orderHash = text(object.get("order_hash"));
                rec.signature = text(object.get("signature"));
                snapshot.recs.put(rec.id, rec);
                if (rec.id > snapshot.maxId) snapshot.maxId = rec.id;
            } else if ("set".equals(op)) {
                Long id = number(object.get("id"));
                Rec rec = id == null ? null : snapshot.recs.get(id);
                if (rec == null) continue;
                Long status = number(object.get("status"));
                if (status != null) rec.status = normalizeStatus(status.intValue());
                if (object.containsKey("merchant")) rec.merchant = text(object.get("merchant"));
                if (object.containsKey("reason")) rec.reason = text(object.get("reason"));
            } else if ("meta".equals(op)) {
                String key = object.get("k");
                if (key != null) snapshot.meta.put(key, text(object.get("v")));
            }
        }
        return snapshot;
    }

    /** rc41: pending (0) is promoted to confirmed (1); tombstones and confirmed pass through. */
    private static int normalizeStatus(int status) { return status == 0 ? 1 : status; }

    private static List<Rec> live(Snapshot snapshot) {
        List<Rec> out = new ArrayList<Rec>(snapshot.recs.size());
        for (Rec rec : snapshot.recs.values()) if (rec.status >= 0) out.add(rec);
        return out;
    }

    private static void entryJson(StringBuilder out, Rec rec) {
        out.append("{\"id\":").append(rec.id)
                .append(",\"created\":").append(rec.created)
                .append(",\"cents\":").append(rec.cents)
                .append(",\"merchant\":").append(quote(rec.merchant))
                .append(",\"channel\":").append(quote(rec.channel))
                .append(",\"kind\":").append(quote(rec.kind))
                .append(",\"status\":").append(quote(rec.status == 1 ? "confirmed" : "pending"))
                .append(",\"reason\":").append(quote(rec.reason))
                .append(",\"source\":").append(quote(rec.source))
                .append('}');
    }

    private static String addLine(Rec rec) {
        StringBuilder out = new StringBuilder(200);
        out.append("{\"op\":\"add\",\"id\":").append(rec.id)
                .append(",\"created\":").append(rec.created)
                .append(",\"cents\":").append(rec.cents)
                .append(",\"merchant\":").append(quote(rec.merchant))
                .append(",\"channel\":").append(quote(rec.channel))
                .append(",\"kind\":").append(quote(rec.kind))
                .append(",\"status\":").append(rec.status)
                .append(",\"reason\":").append(quote(rec.reason))
                .append(",\"source\":").append(quote(rec.source))
                .append(",\"source_key\":").append(quote(rec.sourceKey))
                .append(",\"order_hash\":").append(quote(rec.orderHash))
                .append(",\"signature\":").append(quote(rec.signature))
                .append('}');
        return out.toString();
    }

    private static String metaLine(String key, String value) {
        return "{\"op\":\"meta\",\"k\":" + quote(key) + ",\"v\":" + quote(value) + "}\n";
    }

    private static boolean empty(String value) { return value == null || value.isEmpty(); }

    // ---------------------------------------------------------------- safety

    private static File safeChild(File dir, String name) throws Exception {
        if (!name.matches("[a-zA-Z0-9_.-]+")) throw new Exception("UNSAFE_NAME");
        File file = new File(dir, name);
        if (!file.getCanonicalPath().equals(file.getAbsolutePath())) throw new Exception("UNSAFE_FILE_PATH");
        return file;
    }

    private static void harden(File file) {
        try {
            Class<?> os = Class.forName("android.system.Os");
            os.getMethod("chmod", String.class, int.class).invoke(null, file.getAbsolutePath(), 0600);
        } catch (Throwable ignored) { }
        try {
            file.setReadable(false, false);
            file.setReadable(true, true);
            file.setWritable(false, false);
            file.setWritable(true, true);
            file.setExecutable(false, false);
        } catch (Throwable ignored) { }
    }

    // ---------------------------------------------------------------- json

    private static final class Rec {
        long id, created, cents;
        String merchant = "", channel = "", kind = "", sourceKey = "", orderHash = "",
                signature = "", source = "", reason = "";
        int status = 1;
    }

    private static final class Snapshot {
        final Map<Long, Rec> recs = new LinkedHashMap<Long, Rec>();
        final Map<String, String> meta = new HashMap<String, String>();
        long maxId;
        int lines;
    }

    private static String quote(String value) {
        String text = value == null ? "" : value;
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }

    private static String text(String value) { return value == null ? "" : value; }

    private static Long number(String value) {
        if (value == null || value.isEmpty()) return null;
        try { return Long.valueOf(value); } catch (NumberFormatException invalid) { return null; }
    }

    private static long numberOr(String value, long fallback) {
        Long parsed = number(value);
        return parsed == null ? fallback : parsed;
    }

    /** Minimal single-level JSON object parser; values are numbers, literals or strings. */
    static Map<String, String> parseObject(String line) throws Exception {
        Map<String, String> out = new HashMap<String, String>();
        int[] at = {0};
        skip(line, at);
        expect(line, at, '{');
        skip(line, at);
        if (peek(line, at) == '}') { at[0]++; return out; }
        while (true) {
            skip(line, at);
            String key = readString(line, at);
            skip(line, at);
            expect(line, at, ':');
            skip(line, at);
            String value;
            if (peek(line, at) == '"') value = readString(line, at);
            else value = readLiteral(line, at);
            out.put(key, value);
            skip(line, at);
            char separator = next(line, at);
            if (separator == '}') return out;
            if (separator != ',') throw new Exception("MALFORMED");
        }
    }

    private static void skip(String line, int[] at) {
        while (at[0] < line.length() && Character.isWhitespace(line.charAt(at[0]))) at[0]++;
    }

    private static char peek(String line, int[] at) throws Exception {
        if (at[0] >= line.length()) throw new Exception("TRUNCATED");
        return line.charAt(at[0]);
    }

    private static char next(String line, int[] at) throws Exception {
        char c = peek(line, at);
        at[0]++;
        return c;
    }

    private static void expect(String line, int[] at, char want) throws Exception {
        if (next(line, at) != want) throw new Exception("MALFORMED");
    }

    private static String readLiteral(String line, int[] at) {
        int start = at[0];
        while (at[0] < line.length() && ",}".indexOf(line.charAt(at[0])) < 0) at[0]++;
        return line.substring(start, at[0]).trim();
    }

    private static String readString(String line, int[] at) throws Exception {
        expect(line, at, '"');
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = next(line, at);
            if (c == '"') return out.toString();
            if (c != '\\') { out.append(c); continue; }
            char escape = next(line, at);
            switch (escape) {
                case '"': out.append('"'); break;
                case '\\': out.append('\\'); break;
                case '/': out.append('/'); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u':
                    if (at[0] + 4 > line.length()) throw new Exception("TRUNCATED");
                    out.append((char) Integer.parseInt(line.substring(at[0], at[0] + 4), 16));
                    at[0] += 4;
                    break;
                default: throw new Exception("MALFORMED");
            }
        }
    }
}
