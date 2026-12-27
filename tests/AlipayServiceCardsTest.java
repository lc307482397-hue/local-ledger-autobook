import org.localledger.autobook.PaymentParser;
import org.localledger.module.FileLedgerStore;
import org.localledger.module.SessionGate;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Regression suite for Alipay service-message lists.
 *
 * A real screen held three cards (two bank notices and one utility bill) and the collector
 * reported TEXT_NO_MATCH for weeks: the parser only knew 支付成功/付款成功, and it read the whole
 * page as one block, so the three amounts conflicted with each other.
 */
public class AlipayServiceCardsTest {
    static int fail = 0;
    static int count = 0;
    static final String A = PaymentParser.ALIPAY;
    static final String W = PaymentParser.WECHAT;

    static void ok(boolean condition, String name) {
        count++;
        if (!condition) { fail++; System.out.println("FAIL " + name); }
        else System.out.println("PASS " + name);
    }

    /** Verbatim text of the reported screen, in on-screen order. */
    static List<String> page(String... extra) {
        List<String> lines = new ArrayList<String>(Arrays.asList(
                "服务消息", "支付消息",
                "网商银行", "11:49", "交易成功", "¥ 0.10",
                "交易类型 支付宝支付", "账号尾号 6645", "查看详情",
                "网商银行", "10:21", "交易成功", "¥ 4.39",
                "交易类型 支付宝支付", "账号尾号 6645", "抵扣说明 福利金抵扣 ￥0.01", "查看详情",
                "支付宝生活缴费", "10:16", "燃气费缴费成功", "缴费金额 31.20元",
                "缴费户号 1019524042", "缴费户名 *荣明",
                "缴费地址 江苏省苏州市虎丘区浒关街道真武路99号浒墅人家****1509室",
                "缴费单位 苏州华润燃气有限公司"));
        lines.addAll(Arrays.asList(extra));
        return lines;
    }

    static List<PaymentParser.Result> parse(String pkg, List<String> lines) {
        return PaymentParser.parseAll(pkg, lines, false);
    }

    public static void main(String[] args) throws Exception {
        // 1. Three cards, three independent transactions.
        List<PaymentParser.Result> three = parse(A, page());
        ok(three.size() == 3, "three cards produce three results, got " + three.size());
        ok(three.get(0).cents == 10L && three.get(1).cents == 439L && three.get(2).cents == 3120L,
                "each card keeps its own amount");
        ok("11:49".equals(three.get(0).timeLabel) && "10:16".equals(three.get(2).timeLabel),
                "each card keeps its clock stamp");
        ok("苏州华润燃气有限公司".equals(three.get(2).merchant), "utility bill uses the billing company");
        ok(!three.get(2).review, "utility bill with a named company books automatically");
        ok(three.get(0).review && three.get(0).reason.contains("缺少明确商户"),
                "bank notice without a merchant stays pending instead of inventing one");

        // 1b. A merchant payment card may name its payee without the "商户" suffix. The row
        // above the clock is the payee; the bank notice above must keep its pending status.
        List<PaymentParser.Result> merchants = parse(A, new ArrayList<String>(Arrays.asList(
                "服务消息", "支付消息",
                "拼多多平台商户", "11:42", "付款成功", "¥ 56.81",
                "查看详情", "付款方式 招商银行信用卡(0629)",
                "拼多多国际", "11:39", "付款成功", "¥ 857.10",
                "查看详情", "付款方式 招商银行信用卡(0629)")));
        ok(merchants.size() == 2, "two merchant cards produce two results, got " + merchants.size());
        ok(merchants.size() == 2 && merchants.get(1).cents == 85710L
                        && "拼多多国际".equals(merchants.get(1).merchant)
                        && !merchants.get(1).review,
                "suffix-less payee is read from the row above the clock");
        ok(three.get(0).reason.contains("缺少明确商户"),
                "payment-card fallback does not touch the bank notice");

        // 2. The discount row must never be read as the amount.
        ok(three.get(1).cents == 439L, "discount line does not override the paid amount");

        // 3. A single card still parses with the legacy whole-page path.
        List<PaymentParser.Result> single = parse(A, new ArrayList<String>(Arrays.asList(
                "支付宝生活缴费", "10:16", "燃气费缴费成功", "缴费金额 31.20元",
                "缴费单位 苏州华润燃气有限公司")));
        ok(single.size() == 1 && single.get(0).cents == 3120L, "single card without a second stamp still parses");

        // 4. WeChat must not accept Alipay's wording: a chat message can quote it.
        ok(parse(W, new ArrayList<String>(Arrays.asList(
                "交易成功", "¥ 0.10", "商户: 小店"))).isEmpty(), "WeChat still rejects 交易成功");

        // 5. A refund card is rejected on its own; the neighbouring card must survive.
        List<PaymentParser.Result> mixed = parse(A, new ArrayList<String>(Arrays.asList(
                "网商银行", "11:49", "交易成功", "¥ 4.39", "退款", "查看详情",
                "网商银行", "10:21", "交易成功", "¥ 4.39")));
        ok(mixed.size() == 1 && "10:21".equals(mixed.get(0).timeLabel),
                "refund card is dropped without killing the other card");

        // 6. A page without clock stamps keeps legacy behaviour (no accidental splitting).
        List<PaymentParser.Result> legacy = parse(A, new ArrayList<String>(Arrays.asList(
                "支付成功", "¥ 12.30", "商户: 小店")));
        ok(legacy.size() == 1 && legacy.get(0).cents == 1230L, "stampless page parses as before");

        // 7. Ledger: all three cards insert, a rescan inserts nothing.
        File dir = Files.createTempDirectory("localledger-cards").toFile();
        FileLedgerStore store = new FileLedgerStore(dir);
        String pageKey = "page:00000000-0000-0000-0000-000000000001";
        long now = System.currentTimeMillis();
        int added = 0;
        for (PaymentParser.Result result : three) {
            added += store.add(A, result, pageKey, SessionGate.fingerprint(A, result), now);
        }
        ok(added == 3, "all three cards are stored, got " + added);
        ok(store.entries().contains("\"cents\":3120"), "utility bill is visible in the ledger");
        int again = 0;
        for (PaymentParser.Result result : three) {
            again += store.add(A, result, pageKey, SessionGate.fingerprint(A, result), now + 6000);
        }
        ok(again == 0, "rescanning the same screen stores nothing, got " + again);

        // 8. A fourth card appended later must add exactly one row.
        List<PaymentParser.Result> four = parse(A, page("支付宝", "11:52", "支付成功", "¥ 8.80", "商户: 便利店"));
        ok(four.size() == 4, "a newly arrived card is appended");
        int grown = 0;
        for (PaymentParser.Result result : four) {
            grown += store.add(A, result, pageKey, SessionGate.fingerprint(A, result), now + 12000);
        }
        ok(grown == 1, "only the new card is stored, got " + grown);

        // 9. The reported screen in rc15: a 拼多多 service-message list with three cards and a
        // trailing 转账 card. The header统计区 ("回顾11月支出"/"¥2440.03") must never be booked,
        // and each card keeps its own clock stamp and 招商银行 payment method.
        List<PaymentParser.Result> pdd = parse(A, new ArrayList<String>(Arrays.asList(
                "服务消息", "支付消息",
                "回顾11月支出", "11月总支出 ¥2440.03", "0", "大额消费", "52", "自动扣款", "4", "花呗付款", "0", "分期付款",
                "拼多多平台商户", "17:54", "付款成功", "¥0.01", "查看详情", "付款方式  招商银行信用卡(0629)",
                "拼多多平台商户", "17:49", "付款成功", "¥0.01", "查看详情", "付款方式  招商银行信用卡(0629)",
                "拼多多平台商户", "15:12", "付款成功", "¥0.01", "查看详情", "付款方式  招商银行信用卡(0629)",
                "转账", "14:34", "转账成功", "¥0.01")));
        ok(pdd.size() == 4, "拼多多 list yields four entries, got " + pdd.size());
        ok(pdd.get(0).cents == 1L && "17:54".equals(pdd.get(0).timeLabel),
                "first 拼多多 card keeps amount and stamp");
        ok("拼多多平台商户".equals(pdd.get(0).merchant), "拼多多 card uses the platform merchant");
        ok(!pdd.get(0).review, "拼多多 card with a named merchant books automatically");
        ok(!"¥2440.03".equals(pdd.get(0).timeLabel) && pdd.get(0).cents != 244003L,
                "the 回顾11月支出 summary row is never booked");

        System.out.println("AlipayServiceCardsTest: " + (count - fail) + " of " + count + " passed");
        if (fail > 0) throw new AssertionError("Alipay service card failures: " + fail);
    }
}
