import org.localledger.autobook.NotifyText;

/** The notification is the only thing the user sees while paying, so the wording is tested. */
public final class NotifyTextTest {
    private static int checks;

    public static void main(String[] args) {
        eq("one cent", "¥0.01", NotifyText.money(1));
        eq("two decimals", "¥0.12", NotifyText.money(12));
        eq("thousands", "¥1234.50", NotifyText.money(123450));
        eq("zero", "¥0.00", NotifyText.money(0));

        eq("single auto", "已记账 ¥0.12", NotifyText.title(1, 12, 0, 0));
        eq("multi auto", "已记账 3 笔 · ¥31.69", NotifyText.title(3, 3169, 0, 0));
        eq("pending only", "待确认 ¥0.01", NotifyText.title(0, 0, 1, 1));
        eq("pending multi", "待确认 2 笔 · ¥4.40", NotifyText.title(0, 0, 2, 440));
        eq("mixed", "已记账 2 笔 · ¥31.32", NotifyText.title(2, 3132, 1, 439));
        eq("nothing", "", NotifyText.title(0, 0, 0, 0));

        eq("merchant body", "拼多多平台商户", NotifyText.body("拼多多平台商户", 1, 0));
        eq("pending body", "皓澜 · 打开模块核对后再确认", NotifyText.body("皓澜", 0, 1));
        eq("empty merchant", "一笔记录", NotifyText.body("", 1, 0));
        eq("multi body", "网商银行 等 3 笔", NotifyText.body("网商银行", 3, 0));

        // Collapsed 流体云 capsule text: at most ~7 glyphs, so no merchant/punctuation padding.
        eq("capsule single", "¥0.12", NotifyText.capsule(1, 12, 0, 0));
        eq("capsule batch", "3笔", NotifyText.capsule(3, 3169, 0, 0));
        eq("capsule pending", "待确认", NotifyText.capsule(0, 0, 1, 1));
        eq("capsule pending batch", "2笔待确认", NotifyText.capsule(0, 0, 2, 440));
        eq("capsule nothing", "", NotifyText.capsule(0, 0, 0, 0));
        for (String c : new String[]{"¥0.12", "3笔", "待确认", "2笔待确认"}) {
            if (c.length() > 7) throw new AssertionError("capsule too long: " + c);
            checks++;
        }

        System.out.println("NotifyTextTest: " + checks + " assertions passed");
    }

    private static void eq(String name, String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError(name + ": expected [" + expected + "] got [" + actual + "]");
        }
        checks++;
    }
}
