package org.localledger.module;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;
import org.localledger.autobook.PaymentParser;
import java.io.File;

/** Independent schema: never opens or imports another app's private database. */
public final class LedgerStore implements Ledger {
    /** Same merchant/payee + same amount inside this window is one transaction. */
    private static final long DUP_WINDOW_MS = 180000L;
    private final SQLiteDatabase db;
    public LedgerStore(File dir) throws Exception {
        final File file;
        try {
            file = SafeFiles.child(dir, "ledger.db");
            SafeFiles.child(dir, "ledger.db-journal");
            SafeFiles.child(dir, "ledger.db-wal"); SafeFiles.child(dir, "ledger.db-shm");
        } catch (Throwable failure) {
            throw new LedgerInitException("FILE", failure);
        }
        SQLiteDatabase opened;
        try {
            opened = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                    SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    corrupt -> { throw new IllegalStateException("DATABASE_CORRUPT_NO_AUTO_DELETE"); });
        } catch (Throwable failure) {
            // The step label turns a generic NULL_POINTER into INIT_SQLITE_OPEN in diagnostics.
            throw new LedgerInitException("SQLITE_OPEN", failure);
        }
        db = opened;
        try {
            android.system.Os.chmod(file.getAbsolutePath(), 0600);
            pragma("PRAGMA busy_timeout=5000"); pragma("PRAGMA journal_mode=DELETE");
            db.execSQL("PRAGMA synchronous=FULL");
            int version = db.getVersion();
            if (version != 0 && version != 1) throw new IllegalStateException("UNKNOWN_SCHEMA");
            db.beginTransaction();
            try {
                if (version == 0) {
                    db.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL, cents INTEGER NOT NULL CHECK(cents>0 AND cents<=100000000), merchant TEXT NOT NULL, channel TEXT NOT NULL CHECK(channel IN ('微信','支付宝')), kind TEXT NOT NULL CHECK(kind IN ('付款','转账')), status INTEGER NOT NULL CHECK(status IN (-1,0,1)), reason TEXT NOT NULL DEFAULT '', source TEXT NOT NULL, source_key TEXT NOT NULL UNIQUE, order_hash TEXT NOT NULL DEFAULT '', signature TEXT NOT NULL)");
                    db.execSQL("CREATE INDEX entries_time ON entries(created DESC)");
                    db.execSQL("CREATE INDEX entries_signature ON entries(signature,created)");
                    db.execSQL("CREATE UNIQUE INDEX entries_order ON entries(order_hash) WHERE order_hash<>''");
                    db.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
                    db.setVersion(1);
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
            // Dedup reads by amount/merchant/time; the unique index alone cannot serve it.
            db.execSQL("CREATE INDEX IF NOT EXISTS entries_dedup ON entries(cents,merchant,created)");
            // rc41: pending review is retired. Promote any pre-existing pending rows so every
            // previously held candidate is now counted in the ledger as a confirmed expense.
            db.execSQL("UPDATE entries SET status=1, reason='' WHERE status=0");
        } catch (Throwable failure) {
            try { db.close(); } catch (Throwable ignored) { }
            throw new LedgerInitException("SCHEMA", failure);
        }
    }
    public String backend() { return "sqlite"; }
    private void pragma(String sql) {
        try (Cursor c = db.rawQuery(sql, null)) { if (c != null && c.moveToFirst()) c.getString(0); }
    }
    public String meta(String key) {
        try (Cursor c = db.rawQuery("SELECT v FROM meta WHERE k=?", new String[]{key})) {
            return c != null && c.moveToFirst() ? c.getString(0) : "";
        }
    }
    private void setMeta(String key, String value) {
        ContentValues v = new ContentValues(); v.put("k", key); v.put("v", value);
        db.insertWithOnConflict("meta", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }
    public void clearSession() {
        if (meta("active_hash").isEmpty() && meta("active_key").isEmpty()) return;
        db.beginTransaction();
        try { setMeta("active_hash", ""); setMeta("active_key", ""); db.setTransactionSuccessful(); }
        finally { db.endTransaction(); }
    }
    /** 1 inserted, 0 already recorded. Failure throws; caller must retry rather than mark processed. */
    public int add(String pkg, PaymentParser.Result r, String pageKey, String fingerprint, long timestamp) {
        if (r == null || r.cents <= 0 || r.cents > 100000000 || r.merchant == null
                || r.merchant.length() > 160 || !SessionGate.validHash(fingerprint)
                || pageKey == null || !pageKey.matches("page:[a-f0-9-]{36}"))
            throw new IllegalArgumentException("INVALID_ENTRY");
        String orderHash = r.orderId.isEmpty() ? "" : SessionGate.hash(pkg + "|" + r.kind + "|" + r.orderId);
        // A list page holds several transactions: row identity is content + card clock, never
        // the page key, which would collide on the UNIQUE source_key column.
        String signature = SessionGate.hash(pkg + "|" + r.kind + "|" + r.cents + "|" + r.merchant
                + "|" + r.timeLabel);
        // A card stamp means a multi-card list: identity must be the card itself.
        // Without one (chat/success page) the page key stays authoritative as before.
        String sourceKey = orderHash.isEmpty()
                ? (r.timeLabel.isEmpty() ? pageKey : "card:" + signature)
                : "order:" + orderHash;
        db.beginTransaction();
        try {
            setMeta("active_hash", fingerprint); setMeta("active_key", pageKey);
            boolean exists;
            try (Cursor c = db.rawQuery("SELECT id FROM entries WHERE source_key=? OR (order_hash<>'' AND order_hash=?) LIMIT 1", new String[]{sourceKey, orderHash})) {
                exists = c != null && c.moveToFirst();
            }
            if (exists) { db.setTransactionSuccessful(); return 0; }
            // A result page can be rediscovered under another page key (list -> detail -> back),
            // so identity for the short window is the content itself: same channel, same
            // kind/merchant/payee and same amount within three minutes is the same transaction.
            // rc61: a notification row has only a channel placeholder as merchant, so when
            // either side is a placeholder identity is channel+kind+amount — a receipt
            // notification and its success-page entry (real shop) are one transaction.
            boolean noticePlaceholder = PaymentParser.isNoticeMerchant(r.merchant);
            boolean recentDuplicate = false;
            String query = noticePlaceholder
                    ? "SELECT merchant FROM entries WHERE created>=? AND cents=? AND channel=? AND kind=? AND status>=0"
                    : "SELECT merchant FROM entries WHERE created>=? AND cents=? AND channel=? AND kind=? AND status>=0 AND (merchant=? OR merchant=? OR merchant=?)";
            String[] args = noticePlaceholder
                    ? new String[]{Long.toString(timestamp - DUP_WINDOW_MS), Long.toString(r.cents), r.channel, r.kind}
                    : new String[]{Long.toString(timestamp - DUP_WINDOW_MS), Long.toString(r.cents), r.channel, r.kind,
                            r.merchant, PaymentParser.NOTICE_MERCHANT_WECHAT, PaymentParser.NOTICE_MERCHANT_ALIPAY};
            try (Cursor c = db.rawQuery(query, args)) {
                while (c != null && c.moveToNext()) { recentDuplicate = true; break; }
            }
            if (recentDuplicate) { db.setTransactionSuccessful(); return 0; }
            ContentValues v = new ContentValues();
            v.put("created", timestamp); v.put("cents", r.cents); v.put("merchant", r.merchant);
            v.put("channel", r.channel); v.put("kind", r.kind);
            // All recognised payments/transfers are booked as confirmed. review is kept only
            // as an internal stability signal in SessionGate; it no longer creates pending rows.
            v.put("status", 1);
            v.put("reason", "");
            v.put("source", noticePlaceholder ? "通知凭证" : "前台成功页"); v.put("source_key", sourceKey);
            v.put("order_hash", orderHash); v.put("signature", signature);
            db.insertOrThrow("entries", null, v);
            db.setTransactionSuccessful(); return 1;
        } finally { db.endTransaction(); }
    }
    public String entries() throws Exception {
        JSONArray out = new JSONArray(); boolean truncated = false;
        try (Cursor c = db.rawQuery("SELECT id,created,cents,merchant,channel,kind,status,reason,source FROM entries WHERE status>=0 ORDER BY created DESC,id DESC LIMIT 1001", null)) {
            while (c != null && c.moveToNext()) {
                if (out.length() >= 1000) { truncated = true; break; }
                out.put(new JSONObject().put("id", c.getLong(0)).put("created", c.getLong(1))
                        .put("cents", c.getLong(2)).put("merchant", c.getString(3))
                        .put("channel", c.getString(4)).put("kind", c.getString(5))
                        .put("status", c.getInt(6) == 1 ? "confirmed" : "pending")
                        .put("reason", c.getString(7)).put("source", c.getString(8)));
            }
        }
        return new JSONObject().put("ok", true).put("entries", out).put("truncated", truncated).toString();
    }
    public boolean confirm(long id) {
        ContentValues v = new ContentValues(); v.put("status", 1); v.put("reason", "");
        return db.update("entries", v, "id=? AND status=0", new String[]{Long.toString(id)}) == 1;
    }
    public boolean delete(long id) {
        // Tombstone keeps the dedup key, so dismissing a visible success page cannot re-add it.
        ContentValues v = new ContentValues(); v.put("status", -1); v.put("reason", "");
        v.put("merchant", "");
        return db.update("entries", v, "id=? AND status>=0", new String[]{Long.toString(id)}) == 1;
    }
    public String export() throws Exception {
        StringBuilder csv = new StringBuilder("\uFEFF编号,时间戳毫秒,金额元,商户,渠道,类型,状态,待确认原因,来源\r\n");
        int count = 0;
        try (Cursor c = db.rawQuery("SELECT id,created,cents,merchant,channel,kind,status,reason,source FROM entries WHERE status>=0 ORDER BY created,id LIMIT 10001", null)) {
            while (c != null && c.moveToNext()) {
                if (count >= 10000) throw new IllegalStateException("EXPORT_LIMIT_REACHED");
                count++;
                csv.append(c.getLong(0)).append(',').append(c.getLong(1)).append(',')
                        .append(Csv.money(c.getLong(2))).append(',').append(Csv.cell(c.getString(3))).append(',')
                        .append(Csv.cell(c.getString(4))).append(',').append(Csv.cell(c.getString(5))).append(',')
                        .append(Csv.cell(c.getInt(6) == 1 ? "已确认" : "待确认")).append(',')
                        .append(Csv.cell(c.getString(7))).append(',').append(Csv.cell(c.getString(8))).append("\r\n");
            }
        }
        return new JSONObject().put("ok", true).put("csv", csv.toString()).put("count", count).toString();
    }
    @Override public void close() { db.close(); }
}
