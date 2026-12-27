import org.localledger.autobook.PaymentParser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The standalone Alipay "支付成功" screen: a headline, a top-right 完成 control, then a bare
 * decimal amount. The real-device capture drops the currency sign and puts 完成 between the
 * headline and the amount, which used to make every ordinary purchase unreadable.
 */
public final class AlipaySuccessPageTest {
    private static final String ALIPAY = "com.eg.android.AlipayGphone";
    private static final String WECHAT = "com.tencent.mm";
    private static int checks;

    public static void main(String[] args) {
        List<PaymentParser.Result> page = parse(ALIPAY,
                "支付成功", "完成", "0.12", "拼多多平台商户 0.12",
                "付款方式 网商银行储蓄卡(6645)", "+2 支付宝积分",
                "领2积分，去兑森林保护伞", "立即领", "完成");
        ok(page.size() == 1, "success page yields exactly one entry, got " + page.size());
        check("headline amount is 0.12", page.get(0).cents == 12);
        check("platform payee is kept", "拼多多平台商户".equals(page.get(0).merchant));
        check("a clean success page books automatically", !page.get(0).review);

        List<PaymentParser.Result> withSign = parse(ALIPAY,
                "支付成功", "¥0.12", "拼多多平台商户", "¥0.12",
                "付款方式", "网商银行储蓄卡(6645)", "完成");
        check("amount with a currency sign still works", withSign.size() == 1 && withSign.get(0).cents == 12);

        List<PaymentParser.Result> noButton = parse(ALIPAY,
                "支付成功", "0.12", "拼多多平台商户 0.12", "付款方式 网商银行储蓄卡(6645)");
        check("page without the 完成 control also works", noButton.size() == 1 && noButton.get(0).cents == 12);

        List<PaymentParser.Result> otherShop = parse(ALIPAY,
                "支付成功", "完成", "23.50", "美团平台商户 23.50", "付款方式 余额宝");
        check("another platform payee is recognised", otherShop.size() == 1
                && otherShop.get(0).cents == 2350 && "美团平台商户".equals(otherShop.get(0).merchant));

        List<PaymentParser.Result> thousands = parse(ALIPAY,
                "支付成功", "完成", "1,234.50", "拼多多平台商户 1,234.50", "付款方式 余额宝");
        check("thousands separator is read", thousands.size() == 1 && thousands.get(0).cents == 123450);

        // Safety: WeChat chat text may quote the same headline next to an unrelated number.
        ok(parse(WECHAT, "支付成功", "完成", "0.12", "商户: 小店").isEmpty(),
                "WeChat still rejects a bare amount");

        // Safety: a refund on the same screen must never book.
        ok(parse(ALIPAY, "支付成功", "完成", "0.12", "拼多多平台商户 0.12", "退款").isEmpty(),
                "refund marker blocks the screen");

        // Safety: an unrelated line between headline and amount is not a navigation control.
        ok(parse(ALIPAY, "支付成功", "其他字段", "0.12", "拼多多平台商户 0.12").isEmpty(),
                "unknown line between headline and amount is not skipped");

        // Safety: two different amounts on one screen require review, never a silent pick.
        List<PaymentParser.Result> conflict = parse(ALIPAY,
                "支付成功", "完成", "0.12", "拼多多平台商户 0.13", "付款方式 余额宝");
        check("conflicting amounts are held for review", conflict.size() == 1 && conflict.get(0).review);

        // rc45: the standalone utility payment page appends an ETA note containing 到账
        // ("预计 48小时内 到账成功"). It must not be mistaken for an incoming-credit page.
        List<PaymentParser.Result> eta = parse(ALIPAY,
                "支付成功 ¥0.98", "支付成功", "0.98", "缴费机构 处理中",
                "预计 48小时内 到账成功", "完成", "回首页", "回首页");
        check("预计..到账 ETA note no longer blocks a payment", eta.size() == 1 && eta.get(0).cents == 98);
        // A bare 到账 headline is still an incoming-credit marker and must be rejected.
        ok(parse(ALIPAY, "支付成功", "¥12.30", "到账").isEmpty(),
                "bare 到账 headline is still rejected");
        ok(parse(ALIPAY, "支付成功", "¥12.30", "对方已到账", "完成").isEmpty(),
                "incoming 到账 is still rejected");

        // rc46: a utility receipt names the payee only as "缴费机构 处理中". The category
        // becomes the merchant (auto-book), but a genuine named payee must still win.
        check("utility category becomes the merchant", "缴费机构".equals(eta.get(0).merchant));
        check("utility category auto-books", !eta.get(0).review);
        List<PaymentParser.Result> named = parse(ALIPAY,
                "支付成功", "¥12.30", "商户: 某某自来水公司", "缴费机构 处理中", "完成");
        check("named payee wins over utility category", named.size() == 1
                && "某某自来水公司".equals(named.get(0).merchant) && !named.get(0).review);
        ok(parse(ALIPAY, "支付成功", "¥12.30", "缴费机构余额 处理中", "完成").get(0).merchant.isEmpty(),
                "non-category line is not mistaken for a utility merchant");

        System.out.println("AlipaySuccessPageTest: " + checks + " of " + checks + " passed");
        if (checks != 19) throw new AssertionError("expected 19 checks, ran " + checks);
    }

    private static List<PaymentParser.Result> parse(String pkg, String... lines) {
        return PaymentParser.parseAll(pkg, new ArrayList<String>(Arrays.asList(lines)), false);
    }

    private static void ok(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        checks++;
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        checks++;
    }
}
