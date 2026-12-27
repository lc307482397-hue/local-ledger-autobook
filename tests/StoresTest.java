import org.localledger.autobook.PaymentParser;
import org.localledger.module.FileLedgerStore;
import org.localledger.module.Ledger;
import org.localledger.module.SessionGate;
import org.localledger.module.Stores;

import java.io.File;
import java.nio.file.Files;

/**
 * Exercises the fallback selector outside Android: the SQLite backend cannot even load here,
 * which is exactly the platform-level failure the selector must survive.
 */
public class StoresTest {
    static int fail = 0;
    static int count = 0;

    static void ok(boolean condition, String name) {
        count++;
        if (!condition) { fail++; System.out.println("FAIL " + name); }
        else System.out.println("PASS " + name);
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("localledger-stores").toFile();
        Ledger ledger = Stores.open(dir);
        ok("file".equals(ledger.backend()), "falls back when SQLite cannot load");
        ok(ledger instanceof FileLedgerStore, "fallback uses the file backend");

        long now = System.currentTimeMillis();
        int added = ledger.add("com.tencent.mm",
                new PaymentParser.Result(1200, "测试商户", "", "微信", false, ""),
                "page:00000000-0000-0000-0000-000000000001", SessionGate.hash("f"), now);
        ok(added == 1, "fallback records an entry");
        ok(ledger.entries().contains("\"cents\":1200"), "fallback returns entries");
        ok(ledger.export().contains("测试商户"), "fallback exports CSV");
        ledger.close();

        System.out.println(fail == 0 ? "StoresTest: " + count + " assertions passed"
                : "StoresTest: " + fail + " of " + count + " FAILED");
        if (fail != 0) System.exit(1);
    }
}
