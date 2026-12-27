import org.localledger.autobook.PaymentParser;
import org.localledger.module.FileLedgerStore;
import org.localledger.module.SessionGate;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Regression suite for the dependency-free JSONL ledger used when SQLite is unavailable. */
public class FileLedgerStoreTest {
    static int fail = 0;
    static int count = 0;

    static void ok(boolean condition, String name) {
        count++;
        if (!condition) { fail++; System.out.println("FAIL " + name); }
        else System.out.println("PASS " + name);
    }

    static String page(int n) {
        return "page:00000000-0000-0000-0000-" + String.format("%012d", n);
    }

    static PaymentParser.Result pay(long cents, String merchant, String order, String channel,
                                    boolean review, String reason) {
        return new PaymentParser.Result(cents, merchant, order, channel, review, reason);
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("localledger").toFile();
        String fp = SessionGate.hash("fingerprint-1");
        long now = System.currentTimeMillis();

        FileLedgerStore store = new FileLedgerStore(dir);
        String line = "{\"op\":\"add\",\"id\":1,\"created\":" + now + ",\"cents\":1234,"
                + "\"merchant\":\"老王, 面馆\\\"总店\\\"\",\"channel\":\"微信\",\"kind\":\"付款\","
                + "\"status\":1,\"reason\":\"\",\"source\":\"前台成功页\","
                + "\"source_key\":\"" + page(1) + "\",\"order_hash\":\"\",\"signature\":\""
                + SessionGate.hash("sig") + "\"}";
        Files.write(storeDir(dir, "ledger.jsonl").toPath(), (line + "\n").getBytes(StandardCharsets.UTF_8));
        ok(store.entries().contains("老王, 面馆\\\"总店\\\""), "tolerates escaped quotes and commas");
        ok(store.entries().contains("\"cents\":1234"), "reads amount");

        // Fresh store: insertion, ordering and dedup by page key.
        FileLedgerStore ledger = new FileLedgerStore(dir);
        ok(ledger.backend().equals("file"), "backend is file");
        ok(ledger.add("com.tencent.mm", pay(2550, "张三", "", "微信", false, ""),
                page(2), fp, now) == 1, "first add inserts");
        ok(ledger.add("com.tencent.mm", pay(2550, "张三", "", "微信", false, ""),
                page(2), fp, now) == 0, "same page is not recorded twice");
        ok(ledger.add("com.tencent.mm", pay(888, "商户", "", "微信", false, ""),
                page(3), fp, now + 1000) == 1, "second page inserts");
        String entries = ledger.entries();
        ok(entries.indexOf("\"id\":3") < entries.indexOf("\"id\":2"), "newest entry first");
        ok(entries.contains("\"channel\":\"微信\""), "channel serialized");
        ok(entries.contains("\"status\":\"confirmed\""), "auto-confirmed entry");

        // Same merchant/payee + amount within three minutes is one transaction: skipped
        // outright, never queued as a candidate.
        ok(ledger.add("com.tencent.mm", pay(2550, "张三", "", "微信", false, ""),
                page(4), fp, now + 2000) == 0, "same merchant/amount inside three minutes is skipped");
        ok(ledger.add("com.tencent.mm", pay(2550, "张三", "", "微信", false, ""),
                page(5), fp, now + 179000) == 0, "still skipped just inside three minutes");
        ok(ledger.add("com.tencent.mm", pay(2551, "张三", "", "微信", false, ""),
                page(6), fp, now + 1000) == 1, "different amount inserts");
        ok(ledger.add("com.tencent.mm", pay(2550, "李四", "", "微信", false, ""),
                page(7), fp, now + 1000) == 1, "different payee inserts");
        ok(ledger.add("com.eg.android.AlipayGphone", pay(2550, "张三", "", "支付宝", false, ""),
                page(8), fp, now + 1000) == 1, "same amount on another channel inserts");
        ok(ledger.add("com.tencent.mm", pay(2550, "张三", "", "微信", false, ""),
                page(9), fp, now + 180001) == 1, "same transaction after three minutes inserts");

        // Order-id dedup wins over page key.
        ok(ledger.add("com.eg.android.AlipayGphone", pay(439, "便利蜂", "ORDER-9", "支付宝", false, ""),
                page(10), fp, now) == 1, "order id inserts");
        ok(ledger.add("com.eg.android.AlipayGphone", pay(439, "便利蜂", "ORDER-9", "支付宝", false, ""),
                page(11), fp, now) == 0, "same order id is rejected across pages");

        // rc61: a notification carries only the channel name as merchant. It and the matching
        // success-page entry (real shop) are the same transaction in either arrival order.
        ok(ledger.add("com.tencent.mm", pay(2349, "瑞幸咖啡", "", "微信", false, ""),
                page(101), fp, now + 600000) == 1, "success page with real shop inserts");
        ok(ledger.add("com.tencent.mm", pay(2349, "微信支付", "", "微信", false, ""),
                page(102), fp, now + 601000) == 0, "notification after success page is skipped");
        ok(ledger.add("com.tencent.mm", pay(2349, "微信支付", "", "微信", false, ""),
                page(103), fp, now + 900000) == 1, "notification with channel placeholder inserts");
        ok(ledger.add("com.tencent.mm", pay(2349, "星巴克", "", "微信", false, ""),
                page(104), fp, now + 901000) == 0, "success page after notification is skipped");
        ok(ledger.entries().contains("\"source\":\"通知凭证\""), "notification source is labelled");

        // rc41: review is only an internal stability signal; it books as confirmed too.
        ok(ledger.add("com.eg.android.AlipayGphone", pay(3120, "燃气", "", "支付宝", true, "需核对"),
                page(12), fp, now + 500000) == 1, "review result stored");
        ok(!ledger.entries().contains("\"status\":\"pending\""), "no pending rows remain");
        ok(ledger.entries().contains("\"status\":\"confirmed\""), "review result is confirmed");

        // Confirm is legacy-compatible: no pending rows exist, so it is a no-op now.
        ok(!ledger.confirm(9), "confirm is a no-op without pending rows");
        ok(!ledger.confirm(999999), "confirm unknown id is false");

        // Delete tombstones and keeps the page from being re-added.
        ok(ledger.delete(2), "delete existing row");
        ok(!ledger.delete(2), "delete is idempotent");
        ok(!ledger.entries().contains("\"id\":2,"), "deleted row hidden from entries");
        ok(ledger.add("com.tencent.mm", pay(2550, "张三", "", "微信", false, ""),
                page(2), fp, now) == 0, "deleted page cannot be re-added");

        // Session metadata survives a reopen.
        ok(fp.equals(new FileLedgerStore(dir).meta("active_hash")), "session meta persisted");
        ok(page(2).equals(new FileLedgerStore(dir).meta("active_key")), "active page persisted");
        new FileLedgerStore(dir).clearSession();
        ok("".equals(new FileLedgerStore(dir).meta("active_hash")), "clearSession wipes meta");

        // Export keeps CSV shape and protects formula injection.
        String csv = new FileLedgerStore(dir).export();
        ok(csv.contains("\"count\":"), "export returns count");
        ok(csv.contains("25.50"), "export formats money");
        ok(csv.contains("便利蜂"), "export includes merchant");

        // Reopen sees everything written so far.
        ok(new FileLedgerStore(dir).entries().contains("\"id\":9"), "reopen keeps records");

        // Invalid input is rejected before touching the file.
        boolean rejected = false;
        try {
            ledger.add("com.tencent.mm", pay(0, "x", "", "微信", false, ""), page(13), fp, now);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        ok(rejected, "zero amount rejected");

        // rc41: a historical pending row (status 0) is promoted to confirmed on read, so
        // candidates held by older versions are counted in the ledger without rewriting the file.
        File legacyDir = Files.createTempDirectory("localledger-legacy").toFile();
        String legacyLine = "{\"op\":\"add\",\"id\":1,\"created\":" + now + ",\"cents\":880,"
                + "\"merchant\":\"旧商户\",\"channel\":\"支付宝\",\"kind\":\"付款\","
                + "\"status\":0,\"reason\":\"需核对\",\"source\":\"前台成功页\","
                + "\"source_key\":\"" + page(1) + "\",\"order_hash\":\"\",\"signature\":\""
                + SessionGate.hash("legacy-sig") + "\"}";
        Files.write(storeDir(legacyDir, "ledger.jsonl").toPath(),
                (legacyLine + "\n").getBytes(StandardCharsets.UTF_8));
        String legacyEntries = new FileLedgerStore(legacyDir).entries();
        ok(legacyEntries.contains("\"status\":\"confirmed\""), "legacy pending reads as confirmed");
        ok(!legacyEntries.contains("\"status\":\"pending\""), "legacy pending no longer pending");
        ok(!legacyEntries.contains("需核对"), "legacy pending reason cleared");

        System.out.println(fail == 0 ? "FileLedgerStoreTest: " + count + " assertions passed"
                : "FileLedgerStoreTest: " + fail + " of " + count + " FAILED");
        if (fail != 0) System.exit(1);
    }

    static File storeDir(File dir, String name) {
        return new File(dir, name);
    }
}
