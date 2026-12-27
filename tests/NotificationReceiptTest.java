import org.localledger.autobook.NotificationReceipt;
import org.localledger.autobook.PaymentParser;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** rc61: strict whitelist for payment-receipt notifications; no Android dependency. */
public final class NotificationReceiptTest {
    private static int checks;
    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) throw new AssertionError(label);
    }
    private static List<String> lines(String... values) { return Arrays.asList(values); }

    private static PaymentParser.Result ok(String pkg, String... values) {
        PaymentParser.Result r = NotificationReceipt.parse(pkg, lines(values));
        check(r != null, "expected a result for " + Arrays.toString(values));
        return r;
    }
    private static void none(String pkg, String... values) {
        check(NotificationReceipt.parse(pkg, lines(values)) == null,
                "expected rejection for " + Arrays.toString(values));
    }

    public static void main(String[] args) {
        // The exact WeChat notification the user reported as missed.
        PaymentParser.Result wechat = ok(PaymentParser.WECHAT, "微信支付", "已支付¥23.49");
        check(wechat.cents == 2349L, "wechat 23.49 yuan -> 2349 cents");
        check("微信".equals(wechat.channel), "wechat channel");
        check("微信支付".equals(wechat.merchant), "wechat channel placeholder merchant");
        check(!wechat.review, "auto-booked, no review");
        check(PaymentParser.KIND_PAYMENT.equals(wechat.kind), "kind is payment");
        check(wechat.orderId.isEmpty() && wechat.timeLabel.isEmpty(), "no order/time leak");

        // Alipay receipt wording and amount shapes.
        PaymentParser.Result alipay = ok(PaymentParser.ALIPAY, "支付宝", "付款成功¥1,234");
        check(alipay.cents == 123400L, "grouped thousands, no decimals");
        check("支付宝".equals(alipay.channel) && "支付宝".equals(alipay.merchant), "alipay channel + placeholder");
        check(!alipay.review, "alipay auto-booked");
        check(ok(PaymentParser.WECHAT, "微信支付", "支付成功", "¥0.98").cents == 98L,
                "success verb on preceding line, fen amount");
        check(ok(PaymentParser.WECHAT, "微信支付", "已支付 ￥ 40").cents == 4000L,
                "full-width yen and whole yuan");

        // Only the two payment apps' own packages are ever accepted.
        none("com.android.systemui", "微信支付", "已支付¥23.49");
        none("com.tencent.mm.chatroom", "微信支付", "已支付¥23.49");
        none("com.ebay", "支付宝", "付款成功¥10");
        none(null, "微信支付", "已支付¥23.49");

        // A concrete receipt title is required: service accounts, groups and articles are rejected.
        none(PaymentParser.WECHAT, "免疫力“斩杀线”", "已支付¥23.49");
        none(PaymentParser.WECHAT, "B466小淘高返群", "已支付¥23.49");
        none(PaymentParser.WECHAT, "招商银行信用卡", "交易成功提醒 ¥23.49");
        none(PaymentParser.ALIPAY, "逆战小羊", "付款成功¥23.49");

        // Incoming money, refunds, marketing and chatter must never be booked as expenses.
        none(PaymentParser.WECHAT, "微信支付", "已收款¥23.49");
        none(PaymentParser.WECHAT, "微信支付", "收到转账¥23.49");
        none(PaymentParser.WECHAT, "微信支付", "退款¥23.49");
        none(PaymentParser.WECHAT, "微信支付", "向你转账¥23.49");
        none(PaymentParser.WECHAT, "微信支付", "红包¥23.49");
        none(PaymentParser.WECHAT, "微信支付", "高返活动¥23.49");
        none(PaymentParser.ALIPAY, "支付宝", "余额到账¥23.49");
        none(PaymentParser.ALIPAY, "支付宝", "预计¥23.49");

        // Missing success verb, missing currency sign, ambiguous amounts and bounds.
        none(PaymentParser.WECHAT, "微信支付", "¥23.49");
        none(PaymentParser.WECHAT, "微信支付", "已支付23.49");
        none(PaymentParser.WECHAT, "微信支付", "已支付¥23.49 已支付¥9.90");
        none(PaymentParser.WECHAT, "微信支付", "已支付¥23.49", "已支付¥9.90");
        none(PaymentParser.WECHAT, "微信支付", "已支付¥0");
        none(PaymentParser.WECHAT, "微信支付", "已支付¥1000001");
        none(PaymentParser.WECHAT, "微信支付", "已支付¥" + new String(new char[210]).replace('\0', '1'));
        none(PaymentParser.WECHAT);
        none(PaymentParser.WECHAT, Collections.<String>emptyList().toArray(new String[0]));

        // Channel placeholder helpers used by both ledger backends for cross-source dedupe.
        check(PaymentParser.isNoticeMerchant("微信支付"), "wechat placeholder recognised");
        check(PaymentParser.isNoticeMerchant("支付宝"), "alipay placeholder recognised");
        check(!PaymentParser.isNoticeMerchant("瑞幸咖啡"), "real merchant not a placeholder");
        check(!PaymentParser.isNoticeMerchant(""), "empty merchant not a placeholder");

        System.out.println("NotificationReceiptTest: " + checks + " assertions passed");
    }
}
