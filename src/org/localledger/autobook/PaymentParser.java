package org.localledger.autobook;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative, local-only CNY merchant-payment text parser; no Android dependencies. */
public final class PaymentParser {
    public static final String WECHAT = "com.tencent.mm";
    public static final String ALIPAY = "com.eg.android.AlipayGphone";
    /** rc61: merchant placeholder for a notification-sourced entry (no shop name available). */
    public static final String NOTICE_MERCHANT_WECHAT = "微信支付";
    public static final String NOTICE_MERCHANT_ALIPAY = "支付宝";

    /** True when a merchant is a notification channel placeholder rather than a real shop. */
    public static boolean isNoticeMerchant(String merchant) {
        return NOTICE_MERCHANT_WECHAT.equals(merchant) || NOTICE_MERCHANT_ALIPAY.equals(merchant);
    }
    public static final String KIND_PAYMENT = "付款";
    public static final String KIND_TRANSFER = "转账";
    private static final long MAX_CENTS = 100_000_000L; // Trial limit: CNY 1,000,000.
    private static final int MAX_LINES = 256, MAX_LINE = 512, MAX_TOTAL = 32768;
    private static final String NUMBER = "(?:[0-9]+|[1-9][0-9]{0,2}(?:,[0-9]{3})+)"
            + "(?:\\.[0-9]{1,2})?";
    private static final Pattern MONEY = Pattern.compile(
            "^(?:(¥|￥|RMB|CNY|人民币)\\s*)?(" + NUMBER + ")(?:\\s*(元|人民币))?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SUCCESS = Pattern.compile("^(?:支付成功|付款成功)[!！]?$", Pattern.CASE_INSENSITIVE);
    // Alipay cards say "交易成功"; WeChat never does, and a chat message quoting the phrase must
    // stay rejected, so this is channel-scoped rather than added to SUCCESS.
    private static final Pattern ALIPAY_TRADE_SUCCESS = Pattern.compile("^交易成功[!！]?$");
    // Utility bills state success with a product prefix ("燃气费缴费成功"); the prefix is part
    // of the headline, never a merchant name, so it is bounded to six CJK characters.
    private static final Pattern BILL_SUCCESS = Pattern.compile("^(?:[\u4e00-\u9fff]{0,6})?缴费成功[!！]?$");
    private static final Pattern TRANSFER_SUCCESS = Pattern.compile("^(?:转账成功|转账完成)[!！]?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern INLINE_SUCCESS = Pattern.compile(
            "^(?:支付成功|付款成功|转账成功|转账完成)[ :：]+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PENDING_WECHAT = Pattern.compile(
            "^待\\s*(.{1,80}?)\\s*确认收款(?:\\s+(.+))?$");
    private static final String PENDING_REASON = "已付款但待对方确认收款，须核对官方记录";
    // A waiting transfer is money already deducted from this account. The ledger books it as an
    // expense right away; the phrase only explains why it was auto-confirmed.
    private static final String TRANSFER_BOOKED_REASON = "转账已发出，按支出记账";
    private static final Pattern DIRECTION = Pattern.compile("^(?:向|给|转账给|转给)\\s*(.{1,80}?)\\s*(付款|支付|转账)(.*)$");
    private static final Pattern INCOMING_TRANSFER = Pattern.compile("(?:向|给)\\s*(?:你|您|我|本人|自己)\\s*转账");
    // Exact observed Alipay layout only; do not turn arbitrary '*商户' text into a name.
    private static final String PLATFORM_MERCHANT = "拼多多平台商户";
    private static final String BANK_DISCOUNT = "网商银行支付享优惠";
    // A closed, observed promotion grammar, not a keyword/substring exemption.
    private static final String PROMOTION_TITLE = "支付有礼";
    private static final String PROMOTION_COUPON = "到店支付立减红包";
    private static final Pattern PRIVATE_DIGITS = Pattern.compile("[0-9]{11,}");
    private static final Pattern PRIVATE_ORDER_DIGITS = Pattern.compile("(?<![0-9])[0-9]{11,19}(?![0-9])");
    private static final Pattern FOREIGN_MONEY = Pattern.compile(
            "(?i)(?<![A-Z])(?:USD|HKD|JPY|EUR|GBP|AUD|CAD|SGD|KRW|TWD|MOP|CHF|NZD|THB)(?![A-Z])"
            + "|美元|港币|港元|日元|欧元|英镑|新台币|韩元|澳元|加元|澳门元|新加坡元|泰铢|[$€£₩]");
    private static final String[] ACTUAL = {"实际转账金额", "实际支付金额", "实际付款金额", "实付金额", "实际支付",
            "实际付款", "本次实付", "订单实付", "实付款", "实付"};
    private static final String[] PAYMENT = {"转账金额", "实际转账金额", "付款金额", "支付金额", "消费金额",
            "交易金额", "缴费金额", "补缴金额", "金额"};
    private static final String[] TRANSFER_RECIPIENT = {"收款人", "收款方", "转账给", "转给"};
    private static final String[] MERCHANT = {"收款商户", "商户名称", "商家名称", "收款方", "收款人", "转账给",
            "转给", "商家", "商户", "付款给", "缴费单位", "收费单位", "收款单位"};
    private static final String[] PRODUCT = {"商品名称", "商品"};
    private static final String[] ORDER = {"商户订单号", "商家订单号", "交易订单号", "交易单号",
            "订单编号", "交易编号", "订单号", "支付单号", "交易号"};
    private static final String[] EXCLUDED = {"原价", "原金额", "原订单金额", "订单金额", "商品金额",
            "商品总价", "应付金额", "优惠金额", "优惠", "已优惠", "折扣", "立减", "账户余额",
            "零钱余额", "可用余额", "余额", "手续费", "服务费", "积分抵扣", "合计", "总计"};
    private static final String[] FORBIDDEN = {"转入", "转账中", "转账未完成", "转账未成功", "转账待确认",
            "转账结果未知", "转账进行中", "转账待处理", "转账审核中", "等待收款", "等待对方收款",
            "红包", "退款", "退还", "退回", "退货", "收款成功", "待收款", "收款中", "已收款", "对方已收款", "转账失败", "转账处理中", "待转账", "转账取消", "转账撤回", "转账已撤销",
            "到账", "入账", "收入", "收到", "收款金额", "待支付", "待付款", "等待支付", "等待付款",
            "未支付", "未付款", "支付失败", "付款失败", "交易失败", "支付中", "付款中", "支付处理中",
            "付款处理中", "支付结果未知", "支付未完成", "付款未完成", "交易关闭", "已关闭", "已取消",
            "支付取消", "付款取消", "已撤销", "交易记录", "支付记录", "付款记录", "历史记录"};
    // Chat evidence: any of these proves the tree is a conversation, not a result card.
    private static final String[] CHAT_EVIDENCE = {"聊天", "群聊", "聊天记录", "文件传输助手", "引用消息", "微信号"};
    // Chat widget labels. A transfer result is drawn over the chat activity, so its input bar
    // is part of the same tree; only a screen carrying the waiting-transfer card may ignore it.
    private static final String[] CHAT_WIDGET = {"按住说话", "按住 说话", "发送消息", "发消息",
            "撤回了一条消息", "转发"};
    // Page-type words: a bill list or a top-up page announces itself with these as the headline
    // or a field label. Alipay receipts also carry marketing chips that merely contain them
    // ("充值金+15", "账单贴纸+1"), so on Alipay they are matched by position, not by substring.
    private static final String[] FORBIDDEN_HEADLINE = {"充值", "还款", "提现", "汇款", "账单"};

    private PaymentParser() { }

    public static final class Result {
        public final long cents;
        public final String merchant, orderId, channel, kind;
        public final boolean review;
        public final String reason;
        /** Card clock stamp ("11:49"); the only stable per-transaction key on a list screen. */
        public final String timeLabel;

        public Result(long cents, String merchant, String orderId, String channel,
                      boolean review, String reason) {
            this(cents, merchant, orderId, channel, KIND_PAYMENT, review, reason, "");
        }

        public Result(long cents, String merchant, String orderId, String channel,
                      String kind, boolean review, String reason) {
            this(cents, merchant, orderId, channel, kind, review, reason, "");
        }

        public Result(long cents, String merchant, String orderId, String channel,
                      String kind, boolean review, String reason, String timeLabel) {
            this.cents = cents;
            this.merchant = merchant;
            this.orderId = orderId;
            this.channel = channel;
            this.kind = KIND_TRANSFER.equals(kind) ? KIND_TRANSFER : KIND_PAYMENT;
            this.review = review;
            this.reason = reason;
            this.timeLabel = timeLabel == null ? "" : timeLabel;
        }
    }

    /** Null means inapplicable/unsafe. A review result is NEVER an auto-book instruction. */
    public static Result parse(String packageName, List<String> lines, boolean notification) {
        List<Result> all = parseAll(packageName, lines, notification);
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * A service-message list shows several cards at once. Parsing them as one block made the
     * amounts conflict with each other, so every such screen was reported as TEXT_NO_MATCH.
     * Each card is parsed on its own; a page without clear boundaries keeps legacy behaviour.
     */
    public static List<Result> parseAll(String packageName, List<String> lines, boolean notification) {
        List<Result> out = new ArrayList<Result>();
        String channel = WECHAT.equals(packageName) ? "微信"
                : ALIPAY.equals(packageName) ? "支付宝" : null;
        if (channel == null) return out;
        List<String> text = normalize(lines);
        if (text == null || text.isEmpty()) return out;
        // Only Alipay renders this multi-card service-message list. WeChat chat rows also show
        // "11:49" stamps, and splitting them would widen behaviour for no gain.
        List<Card> cards = ALIPAY.equals(packageName)
                ? splitCards(text) : java.util.Collections.singletonList(new Card(text, ""));
        for (Card card : cards) {
            Result result = parseOne(channel, packageName, card.lines, lines, card.time, card.hint, notification);
            if (result != null) out.add(result);
        }
        return out;
    }

    /** The card clock stamp is the only stable boundary; the sender name sits right above it. */
    // The Alipay success screen prints the paid amount on its own line right under the
    // headline. A capture may drop the currency sign, and the top-right "完成" control can
    // sit between the two, so the headline amount is read from a short navigation-only window.
    private static final Pattern HEADER_AMOUNT = Pattern.compile(
            "^(?:\\d{1,3}(?:,\\d{3})*|\\d{1,7})\\.\\d{2}$");
    private static final String[] HEADER_STOP = {"完成", "查看详情", "账单详情", "我知道了", "返回", "关闭"};
    // Alipay names the payee as a suffix ("拼多多平台商户"). The grammar is closed to that
    // shape so ordinary sentences containing 商户 can never become a payee.
    private static final Pattern PAYEE_SUFFIX = Pattern.compile(
            "^[\\u4e00-\\u9fa5A-Za-z0-9()（）·\\-]{2,24}(?:平台)?商户$");

    private static final Pattern CARD_TIME = Pattern.compile(
            "^(?:(?:今天|昨天|前天|\\d{1,2}[-/]\\d{1,2})\\s*)?\\d{1,2}:\\d{2}$");

    private static final class Card {
        final List<String> lines;
        final String time;
        /** The row above the clock stamp: a payee name in Alipay's service-message list. */
        final String hint;
        Card(List<String> lines, String time) { this(lines, time, ""); }
        Card(List<String> lines, String time, String hint) {
            this.lines = lines; this.time = time; this.hint = hint;
        }
    }

    private static List<Card> splitCards(List<String> text) {
        List<Integer> marks = new ArrayList<Integer>();
        for (int i = 0; i < text.size(); i++) {
            if (CARD_TIME.matcher(text.get(i)).matches()) marks.add(Integer.valueOf(i));
        }
        List<Card> cards = new ArrayList<Card>();
        if (marks.size() < 2) { cards.add(new Card(text, "")); return cards; }
        for (int k = 0; k < marks.size(); k++) {
            int mark = marks.get(k).intValue();
            int from = Math.max(0, mark - 1);
            int next = k + 1 < marks.size() ? marks.get(k + 1).intValue() - 1 : text.size();
            int to = Math.max(from + 1, next);
            if (to - from >= 2) {
                String hint = mark > 0 ? text.get(mark - 1) : "";
                cards.add(new Card(new ArrayList<String>(text.subList(from, to)), text.get(mark), hint));
            }
        }
        if (cards.isEmpty()) cards.add(new Card(text, ""));
        return cards;
    }

    private static boolean alipaySuccess(String line) {
        return ALIPAY_TRADE_SUCCESS.matcher(line).matches() || BILL_SUCCESS.matcher(line).matches();
    }

    /**
     * Alipay utility-payment receipts show a generic payee row like "缴费机构 处理中"
     * (a payee-category label plus a status suffix), with no specific company name.
     * Treat the category label as the merchant so the entry is not booked as
     * "缺少明确商户". The status suffix is stripped; a real named payee is still
     * found by the ordinary MERCHANT rules and wins on equal/higher rank.
     */
    private static final String UTILITY_MERCHANT = "缴费机构";
    private static final Pattern UTILITY_PAYEE = Pattern.compile(
            "^(?:缴费机构|缴费单位|收费单位|收款单位)(?:[\\s:：]*(?:处理中|处理成功|处理完成|待处理|已受理|处理))?$");
    private static String utilityPayee(String line) {
        if (line == null) return null;
        return UTILITY_PAYEE.matcher(line.trim()).matches() ? UTILITY_MERCHANT : null;
    }

    /**
     * Alipay payment/utility receipts append an ETA note like "预计 48小时内 到账成功"
     * describing when the payee receives the money. It carries 到账 but is not an
     * incoming-credit page. Only a line that (a) starts with a time/ETA marker and
     * (b) contains 到账/到账成功 qualifies; a bare "到账"/"到账成功" headline, or any
     * line with real incoming-credit words, is still rejected by FORBIDDEN.
     */
    private static boolean arrivalEtaNotice(String line) {
        if (line == null) return false;
        String compact = line.replace(" ", "");
        if (!compact.contains("到账")) return false;
        // Real incoming-credit evidence can never be waived as an ETA note.
        String[] incoming = {"收款", "收入", "收到", "转入", "入账"};
        for (String w : incoming) if (compact.contains(w)) return false;
        // An ETA note is introduced by 预计/大约/约 and usually a duration ("48小时内",
        // "1-3个工作日"). Require the 预计/大约 marker so a plain "到账成功" stays banned.
        return compact.contains("预计") || compact.contains("大约");
    }

    private static boolean standaloneSuccess(String line, boolean alipay) {
        return SUCCESS.matcher(line).matches() || TRANSFER_SUCCESS.matcher(line).matches()
                || (alipay && alipaySuccess(line));
    }

    /** True only for a merchant-payment card, never a bank notice or a utility bill. */
    private static boolean merchantPaymentCard(List<String> text) {
        for (String line : text) {
            if (line != null && SUCCESS.matcher(line.trim()).matches()) return true;
        }
        return false;
    }

    /**
     * The row above an Alipay card's clock is a payee name, but it can also be a bank, a card
     * product or a section label. Reject anything carrying a number, a bank word or known chrome
     * so a missing merchant still goes to review instead of being guessed.
     */
    private static boolean plausibleMerchantHint(String hint) {
        if (hint == null) return false;
        String value = hint.trim();
        if (value.length() < 2 || value.length() > 24) return false;
        if (value.matches(".*\\d.*")) return false;
        String[] blocked = {"支付成功", "付款成功", "转账成功", "自动扣款成功", "查看详情", "完成",
                "账单详情", "交易详情", "支付奖励", "服务消息", "支付消息", "筛选", "账单"};
        for (String word : blocked) if (value.equals(word)) return false;
        return !(value.contains("付款方式") || value.contains("交易对象") || value.contains("账号")
                || value.contains("尾号") || value.contains("银行") || value.contains("商户"));
    }

    private static Result parseOne(String channel, String packageName, List<String> text,
                                   List<String> raw, String timeLabel, String merchantHint,
                                   boolean notification) {
        boolean alipay = ALIPAY.equals(packageName);
        boolean promotion = false;
        if (ALIPAY.equals(packageName)) {
            int boundary = text.indexOf(PROMOTION_TITLE);
            // Alipay also labels the same trailing block "支付奖励" on transfer receipts. Only
            // a transfer page may cut there: it has no coupon caption tail, and letting other
            // page types cut at an arbitrary label would hide status/refund rows.
            if (boundary < 0 && TRANSFER_SUCCESS.matcher(text.get(0)).matches()) {
                boundary = text.indexOf("支付奖励");
            }
            if (boundary >= 0) {
                // Normalize/limit the WHOLE input first. A title must be a complete,
                // independent node after an anchored payment core, never a substring.
                String first = text.get(0);
                if (TRANSFER_SUCCESS.matcher(first).matches()) {
                    // A transfer receipt appends the same block as an advertisement. It is cut
                    // off there instead of being parsed as receipt data; at least the headline
                    // and the amount must survive, otherwise the page is not trustworthy.
                    if (boundary < 2) return null;
                    text = new ArrayList<String>(text.subList(0, boundary));
                } else {
                    if (boundary == 0 || !(SUCCESS.matcher(first).matches()
                            || (INLINE_SUCCESS.matcher(first).matches() && !first.startsWith("转账")))
                            || !promotionTail(text, boundary)) return null;
                    text = new ArrayList<String>(text.subList(0, boundary));
                    promotion = true;
                }
            }
        }
        boolean waitingTransfer = waitingTransferSurface(text);
        for (String line : text) {
            // Exact navigation controls are not transaction states or history titles.
            // Never use substring/prefix exemptions: e.g. "查看账单: 已退款" must fail.
            if (safeNavigation(line)) continue;
            if (!WECHAT.equals(packageName) && line.contains("确认收款")) return null;
            if (FOREIGN_MONEY.matcher(line).find()) return null;
            boolean arrivalEta = arrivalEtaNotice(line);
            for (String word : FORBIDDEN) {
                // "预计 48小时内 到账成功" is an ETA note on Alipay payment/utility
                // receipts (when the payee receives the funds), not an incoming-credit
                // page. Only that narrow notice is exempted from the 到账 ban.
                if (arrivalEta && "到账".equals(word)) continue;
                if (line.contains(word)) return null;
            }
            for (String word : CHAT_EVIDENCE) if (line.contains(word)) return null;
            if (!waitingTransfer) {
                for (String word : CHAT_WIDGET) if (line.contains(word)) return null;
            }
            for (String word : FORBIDDEN_HEADLINE) {
                if (alipay ? labelWord(line, word) : line.contains(word)) return null;
            }
            if (line.startsWith(">") || line.startsWith("“") || line.startsWith("\"")) return null;
        }
        // Pending receipt is not a completed payment. Claim even malformed waiting
        // states before ordinary parsing; rejection must never fall back to auto-booking.
        for (String line : text) {
            if (line.replace(" ", "").contains("确认收款") || line.startsWith("待") || "确认".equals(line)) {
                // The pending path keeps checking the raw lines: normalisation collapses tabs,
                // which would otherwise hide a control-character spoof.
                return parsePendingWechat(packageName, raw, text, notification);
            }
        }
        boolean[] success = new boolean[text.size()];
        List<Amount> amounts = new ArrayList<Amount>();
        boolean hasSuccess = false;
        int successCount = 0;
        boolean hasTransferSuccess = false;
        boolean hasPaymentSuccess = false;
        for (int i = 0; i < text.size(); i++) {
            String line = text.get(i);
            if (TRANSFER_SUCCESS.matcher(line).matches()) {
                success[i] = true;
                hasTransferSuccess = true;
                hasSuccess = true;
            } else if (SUCCESS.matcher(line).matches() || (alipay && alipaySuccess(line))) {
                success[i] = true;
                hasPaymentSuccess = true;
                hasSuccess = true;
            } else {
                Matcher inline = INLINE_SUCCESS.matcher(line);
                if (inline.matches()) {
                    Long value = money(inline.group(1), false);
                    // A malformed second success must not disappear from mixed-state checks.
                    if (value == null) return null;
                    success[i] = true;
                    hasSuccess = true;
                    if (line.startsWith("转账")) { hasTransferSuccess = true; }
                    else hasPaymentSuccess = true;
                    amounts.add(new Amount(value.longValue(), 1));
                }
            }
            if (success[i]) successCount++;
        }
        if (!hasSuccess || (hasTransferSuccess && hasPaymentSuccess)
                || (promotion && successCount != 1)) return null;
        boolean transfer = hasTransferSuccess;
        for (String line : text) {
            if (line.contains("转账") && !transfer) return null;
            // A payer label proves this is an incoming receipt, but "付款方式" merely starts
            // with the same three characters; only a whole label may reject the page.
            if (transfer && (INCOMING_TRANSFER.matcher(line).find() || labelWord(line, "付款人")
                    || labelWord(line, "付款方") || labelWord(line, "转账人"))) return null;
        }
        boolean[] consumed = new boolean[text.size()];
        PlatformLayout platform = !transfer && ALIPAY.equals(packageName)
                ? platformLayout(text) : null;
        if (promotion && platform == null) {
            for (String line : text) if (platformRowValue(line) != null) return null;
        }
        int invalidRank = 0;
        List<String> merchants = new ArrayList<String>();
        List<Integer> merchantRanks = new ArrayList<Integer>();
        List<String> orders = new ArrayList<String>();
        for (int i = 0; i < text.size(); i++) {
            String line = text.get(i);
            String value = field(line, ACTUAL, true);
            int rank = 3;
            if (value == null) {
                value = field(line, PAYMENT, true);
                rank = 2;
            }
            if (value != null) {
                MoneyRead read = readMoney(text, i, value, true);
                consumed[i] = true;
                for (int j = i + 1; j <= read.end && j < text.size(); j++) consumed[j] = true;
                if (read.cents == null) invalidRank = Math.max(invalidRank, rank);
                else amounts.add(new Amount(read.cents.longValue(), rank));
                continue;
            }
            value = field(line, EXCLUDED, true);
            if (value != null) {
                MoneyRead read = readMoney(text, i, value, true);
                if (promotion && read.cents == null) return null;
                consumed[i] = true;
                for (int j = i + 1; j <= read.end && j < text.size(); j++) consumed[j] = true;
                continue;
            }
            value = field(line, ORDER, false);
            if (value != null) {
                String id = nextValue(text, i, value);
                if (validOrder(id)) orders.add(id);
                continue;
            }
            if (!transfer && ALIPAY.equals(packageName) && platformRowValue(line) != null) {
                addMerchant(merchants, merchantRanks, PLATFORM_MERCHANT, 2);
                continue;
            }
            // Alipay utility receipts name the payee only as a category plus status
            // ("缴费机构 处理中"). Take the category as merchant at rank 1 so a genuine
            // named payee found elsewhere on the page always wins over this fallback.
            if (!transfer && ALIPAY.equals(packageName)) {
                String utility = utilityPayee(line);
                if (utility != null) { addMerchant(merchants, merchantRanks, utility, 1); continue; }
            }
            value = field(line, transfer ? TRANSFER_RECIPIENT : MERCHANT, false);
            int merchantRank = 2;
            if (value == null && !transfer) {
                value = field(line, PRODUCT, false);
                merchantRank = 1;
            }
            if (value == null && !transfer && line.startsWith("付款给")) value = line.substring(3).trim();
            if (value == null && !transfer && ALIPAY.equals(packageName)) {
                // Other platforms name the payee the same way ("美团平台商户"). Label words are
                // already claimed above, so only a genuine "<name>商户" row can reach here.
                String payee = suffixPayee(text, i);
                if (payee != null) { addMerchant(merchants, merchantRanks, payee, 2); continue; }
            }
            if (value != null) {
                String name = nextValue(text, i, value);
                if (!transfer || validRecipient(name)) addMerchant(merchants, merchantRanks, name, merchantRank);
                continue;
            }
            Matcher direction = DIRECTION.matcher(line);
            if (direction.matches() && transfer == "转账".equals(direction.group(2))) {
                String tail = direction.group(3).trim();
                Long paid = tail.isEmpty() ? null : money(tail, false);
                String name = direction.group(1).trim();
                if ((tail.isEmpty() || paid != null) && (!transfer || validRecipient(name))) {
                    addMerchant(merchants, merchantRanks, name, 2);
                    if (paid != null) amounts.add(new Amount(paid.longValue(), 2));
                }
            }
        }
        // Bare currency values are only accepted immediately after a standalone success line.
        // This deliberately avoids treating unrelated prices/balances as the payment.
        for (int i = 0; i < text.size(); i++) {
            if ((!success[i] || !standaloneSuccess(text.get(i), alipay)) || i + 1 >= text.size()) continue;
            int at = headlineAmountIndex(text, consumed, i + 1);
            if (at < 0) continue;
            Long cents = null;
            int end = at;
            MoneyRead read = readMoney(text, at, text.get(at), false);
            if (read.cents != null) {
                cents = read.cents;
                end = read.end;
            } else if (alipay) {
                // Only Alipay's success screen drops the currency sign. WeChat chat text can
                // quote "支付成功" next to an unrelated bare number, so it stays strict.
                cents = headlineAmount(text.get(at));
            }
            if (cents != null) {
                amounts.add(new Amount(cents.longValue(), 1));
                for (int j = at; j <= end; j++) consumed[j] = true;
            }
        }
        // WeChat draws the paid amount above the headline ("¥0.12" then "支付成功").
        // Only a currency-signed value in that exact slot may anchor it; a bare number
        // above a quoted headline stays unqualified, as in a chat message.
        if (!alipay) {
            for (int i = 0; i < text.size(); i++) {
                if (!success[i] || !SUCCESS.matcher(text.get(i)).matches() || i == 0) continue;
                if (consumed[i - 1]) continue;
                Long above = money(text.get(i - 1), false);
                if (above == null) continue;
                amounts.add(new Amount(above.longValue(), 1));
                consumed[i - 1] = true;
            }
            // This independently constrained WeChat receipt has one intervening payee row.
            // Read the amount only after the full page layout (including “返回商家”) matches.
            // Decorative footer rows (e.g. “摇一摇，有优惠”) are stripped from the core first.
            if (WECHAT.equals(packageName) && wechatHeaderMerchant(text) != null) {
                List<String> core = receiptCore(text);
                Long header = money(core.get(core.size() - 2), false);
                if (header != null) {
                    amounts.add(new Amount(header.longValue(), 1));
                    int at = text.lastIndexOf(core.get(core.size() - 2));
                    if (at >= 0) consumed[at] = true;
                }
            }
        }
        // The observed Alipay page shows a header actual payment plus a platform's
        // pre-discount price. Exempt exactly that row only if the signed bank discount
        // reconciles it in integer cents; never waive other unlabelled prices.
        boolean platformUncertain = false;
        boolean platformReconciled = false;
        Long unexplainedPlatformPrice = null;
        if (platform != null) {
            Long header = null, actual = null;
            boolean anchorConflict = false;
            for (Amount amount : amounts) {
                if (amount.rank == 1) {
                    if (header == null) header = Long.valueOf(amount.cents);
                    else if (header.longValue() != amount.cents) anchorConflict = true;
                } else if (amount.rank == 3) {
                    if (actual == null) actual = Long.valueOf(amount.cents);
                    else if (actual.longValue() != amount.cents) anchorConflict = true;
                }
            }
            Long paid = actual != null ? actual : header;
            Long original = platform.price != null ? platform.price : (actual != null ? header : null);
            boolean reconciled = !anchorConflict && paid != null && platform.discount != null
                    && original != null && original.longValue() > paid.longValue()
                    && original.longValue() - paid.longValue() == platform.discount.longValue();
            platformReconciled = reconciled;
            if (platform.price != null) {
                for (int j = platform.priceStart; j <= platform.priceEnd; j++) consumed[j] = true;
                // Unreconciled prices remain ambiguity evidence, never payment anchors.
                if (!reconciled) unexplainedPlatformPrice = platform.price;
            }
            if (platform.discountStart >= 0) {
                for (int j = platform.discountStart; j <= platform.discountEnd; j++) consumed[j] = true;
                if (!reconciled) platformUncertain = true;
            }
            if (platform.invalidPrice) platformUncertain = true;
        }
        // An additional unlabelled money value must not silently bypass ambiguity checks.
        // It cannot establish a payment by itself, even with a success flag elsewhere.
        List<Long> orphanMoney = new ArrayList<Long>();
        if (unexplainedPlatformPrice != null) orphanMoney.add(unexplainedPlatformPrice);
        for (int i = 0; i < text.size(); i++) {
            if (!consumed[i] && !success[i]) {
                Long value = money(text.get(i), false);
                if (value != null) orphanMoney.add(value);
            }
        }
        if (promotion && !promotionCoreKnown(text, consumed)) return null;
        if (amounts.isEmpty()) return null;
        int bestRank = 0;
        for (Amount amount : amounts) bestRank = Math.max(bestRank, amount.rank);
        // Never fall back from an invalid labelled actual payment to an unrelated price.
        if (invalidRank >= bestRank || (promotion && invalidRank > 0)) return null;
        long chosen = Long.MAX_VALUE;
        boolean conflict = false;
        Long first = null;
        for (Amount amount : amounts) {
            if (amount.rank != bestRank) continue;
            if (first == null) first = Long.valueOf(amount.cents);
            else if (first.longValue() != amount.cents) conflict = true;
            chosen = Math.min(chosen, amount.cents); // Deterministic provisional value only.
        }
        // Explicit actual-paid amount supersedes generic/standalone payment amounts.
        // Without that stronger evidence, contradictory payment amounts require review.
        if (bestRank < 3) {
            for (Amount amount : amounts) if (amount.cents != chosen) conflict = true;
            for (Long value : orphanMoney) if (value.longValue() != chosen) conflict = true;
        } else if (promotion) {
            // Isolation must not promote an ambiguous core to auto-booking merely
            // because it also contains an 'actual paid' field. Only the existing,
            // cent-exact bank-discount layout explains a different header price.
            for (Amount amount : amounts) {
                if (amount.cents != chosen && !(platformReconciled && amount.rank == 1
                        && amount.cents - chosen == platform.discount.longValue())) conflict = true;
            }
            for (Long value : orphanMoney) if (value.longValue() != chosen) conflict = true;
        }
        String merchant = "";
        int bestMerchantRank = 0;
        boolean merchantConflict = false;
        if (WECHAT.equals(packageName) && !transfer && merchants.isEmpty()) {
            String headerMerchant = wechatHeaderMerchant(text);
            if (headerMerchant != null) addMerchant(merchants, merchantRanks, headerMerchant, 2);
        }
        for (int i = 0; i < merchants.size(); i++) {
            int rank = merchantRanks.get(i).intValue();
            if (rank > bestMerchantRank) {
                bestMerchantRank = rank;
                merchant = merchants.get(i);
                merchantConflict = false;
            } else if (rank == bestMerchantRank && !merchant.equals(merchants.get(i))) {
                merchantConflict = true;
            }
        }
        if (merchantConflict) merchant = "";
        // Alipay's service-message list puts the payee on the row above the clock stamp. Some
        // payees have no "商户" suffix ("拼多多国际"), so the generic merchant rules cannot see
        // them. Only a "付款成功/支付成功" card may use that row; bank notices use "交易成功"
        // and must stay pending rather than inventing a merchant from the bank name.
        if (!merchantConflict && merchant.isEmpty() && !timeLabel.isEmpty()
                && merchantPaymentCard(text) && plausibleMerchantHint(merchantHint)) {
            merchant = merchantHint.trim();
        }
        String orderId = orders.isEmpty() ? "" : orders.get(0);
        boolean orderConflict = false;
        for (String id : orders) if (!id.equals(orderId)) orderConflict = true;
        if (orderConflict) orderId = "";
        StringBuilder reasons = new StringBuilder();
        if (notification) reason(reasons, "通知来源无法排除伪装，须人工核实");
        if (conflict) reason(reasons, transfer ? "转账金额冲突，金额仅为暂定值" : "付款金额冲突，金额仅为暂定值");
        if (platformUncertain) reason(reasons, "平台原金额与优惠无法核实");
        if (merchantConflict) reason(reasons, transfer ? "收款人字段冲突" : "商户字段冲突");
        else if (merchant.isEmpty()) reason(reasons, transfer ? "缺少明确收款人" : "缺少明确商户");
        else if (promotion && bestMerchantRank < 2) reason(reasons, "商品名称不能确认收款商户");
        if (orderConflict) reason(reasons, "订单号冲突");
        boolean review = reasons.length() > 0;
        return new Result(chosen, merchant, orderId, channel,
                transfer ? KIND_TRANSFER : KIND_PAYMENT, review,
                review ? reasons.toString() : (transfer ? "严格转账成功标志、人民币金额及收款人匹配" : "严格成功标志、人民币金额及商户匹配"),
                timeLabel);
    }

    /**
     * The entire suffix must be this one observed card: title, one positive CNY
     * reward amount, exact coupon caption, and optionally one completion control.
     * In particular, real status/refund/chat/transaction fields cannot occur after
     * the title, even when adjacent to otherwise valid promotion text.
     */
    private static boolean promotionTail(List<String> text, int boundary) {
        int amountAt = boundary + 1;
        if (amountAt >= text.size()) return false;
        MoneyRead reward = readMoney(text, amountAt, text.get(amountAt), false);
        if (reward.cents == null) return false;
        int end = reward.end + 1;
        if (end >= text.size() || !PROMOTION_COUPON.equals(text.get(end++))) return false;
        if (end < text.size() && "完成".equals(text.get(end))) end++;
        return end == text.size();
    }

    /**
     * Isolation is stricter than legacy whole-page parsing: unknown core nodes
     * might be pasted status fragments or unqualified amounts, so fail closed.
     * The normal parser still decides amount/merchant conflicts and review status.
     */
    private static boolean promotionCoreKnown(List<String> text, boolean[] consumed) {
        boolean completed = false;
        for (int i = 0; i < text.size(); i++) {
            String line = text.get(i);
            if (consumed[i] || SUCCESS.matcher(line).matches()
                    || INLINE_SUCCESS.matcher(line).matches() || safeNavigation(line)) continue;
            if ("完成".equals(line)) {
                if (completed) return false;
                completed = true;
                continue;
            }
            if (platformRowValue(line) != null) continue;
            if (money(line, false) != null) continue; // Retained as orphan ambiguity evidence.
            String value = field(line, ORDER, false);
            if (value != null) {
                if (!validOrder(nextValue(text, i, value))) return false;
                if (value.isEmpty()) i++;
                continue;
            }
            value = field(line, MERCHANT, false);
            if (value == null) value = field(line, PRODUCT, false);
            if (value == null && line.startsWith("付款给")) value = line.substring(3).trim();
            if (value != null) {
                if (!promotionMerchant(nextValue(text, i, value))) return false;
                if (value.isEmpty()) i++;
                continue;
            }
            Matcher direction = DIRECTION.matcher(line);
            if (direction.matches() && !"转账".equals(direction.group(2))) {
                String tail = direction.group(3).trim();
                if (!promotionMerchant(direction.group(1).trim())
                        || (!tail.isEmpty() && money(tail, false) == null)) return false;
                continue;
            }
            // Only the observed separate payment-method value is recognized here;
            // it is not a merchant, a price, or data that may be persisted.
            if ("付款方式".equals(line) && i + 1 < text.size()
                    && text.get(i + 1).matches("网商银行储蓄卡\\([0-9*]{4}\\)")) {
                i++;
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean promotionMerchant(String value) {
        if (PROMOTION_TITLE.equals(value) || PROMOTION_COUPON.equals(value)
                || "完成".equals(value) || safeNavigation(value)) return false;
        List<String> names = new ArrayList<String>();
        List<Integer> ranks = new ArrayList<Integer>();
        addMerchant(names, ranks, value, 2);
        return names.size() == 1;
    }

    /**
     * WeChat's simple merchant-payment result page exposes an unlabeled merchant row:
     * "支付成功 / 拼多多 / ¥0.50 / 返回商家". Only infer that row when the complete
     * screen matches this exact receipt structure; chat text and generic amounts cannot qualify.
     */
    /**
     * WeChat's standalone payment-success screen appends a marketing/decoration row
     * ("摇一摇，有优惠", "摇一摇") between the amount and the 返回商家 control. These rows
     * carry no transaction data and are never in FORBIDDEN; strip them before matching the
     * receipt core so a real page is not rejected. Strict equality on a short closed set only:
     * a status/refund row can never be silently dropped here (those are rejected earlier).
     */
    private static boolean decorativeFooterRow(String line) {
        if (line == null) return false;
        String s = line.trim();
        return s.startsWith("摇一摇") && s.length() <= 12
                || "有优惠".equals(s) || "领红包".equals(s);
    }

    /** Core receipt rows with decorative footer rows removed, preserving order. */
    private static List<String> receiptCore(List<String> text) {
        List<String> core = new ArrayList<String>(text.size());
        for (String line : text) if (!decorativeFooterRow(line)) core.add(line);
        return core;
    }

    private static String wechatHeaderMerchant(List<String> text) {
        if (text == null) return null;
        List<String> core = receiptCore(text);
        if (core.size() < 4 || core.size() > 6) return null;
        int i = 0, successRows = 0;
        while (i < core.size() && SUCCESS.matcher(core.get(i)).matches() && successRows < 3) {
            i++;
            successRows++;
        }
        if (successRows == 0 || core.size() != i + 3) return null;
        String merchant = core.get(i);
        String amount = core.get(i + 1);
        if (!"返回商家".equals(core.get(i + 2)) || !amount.matches("^[¥￥].+$")
                || money(amount, false) == null) return null;
        List<String> names = new ArrayList<String>();
        List<Integer> ranks = new ArrayList<Integer>();
        addMerchant(names, ranks, merchant, 2);
        return names.size() == 1 ? names.get(0) : null;
    }

    /**
     * WeChat draws a transfer result over the chat activity: the amount is the big value on
     * top, the heading below it is "待 X 确认收款". A single row can be split across several
     * nodes ("待" / name / "确认收款"), so the heading is reassembled before matching.
     *
     * <p>The money has already left this account, so the screen path books it as an expense.
     * A notification-sourced copy stays a review candidate: a notification can be spoofed,
     * while the collector verifies the focused window for the screen path.
     */
    private static Result parsePendingWechat(String packageName, List<String> raw, List<String> text,
                                             boolean notification) {
        if (!WECHAT.equals(packageName) || text.size() < 2) return null;
        for (String line : raw) if (line != null) {
            for (int i = 0; i < line.length(); i++) {
                if (Character.isISOControl(line.charAt(i))) return null;
            }
        }
        int pendingAt = -1, pendingLines = 0;
        String status = null;
        for (int i = 0; i < text.size(); i++) {
            int[] used = new int[1];
            String combined = combinePending(text, i, used);
            if (combined == null) continue;
            // Two waiting headings mean the screen mixes two transfers; never pick one.
            if (pendingAt >= 0) return null;
            pendingAt = i;
            status = combined;
            pendingLines = used[0];
        }
        if (pendingAt < 0) return null;
        // "转账成功 + 待对方确认收款" is consistent: the money left this account and the payee
        // has not accepted yet, so a headline above the card is fine. A second success line
        // below it is not, and neither is "付款成功" or a quoted "支付成功...".
        // The card itself repeats its headline across parent and child nodes, so several exact
        // "支付成功" rows above the waiting heading are one card, not several transactions.
        for (int i = 0; i < text.size(); i++) {
            String line = text.get(i);
            if (line.contains("支付成功")) {
                if (!"支付成功".equals(line) || i > pendingAt) return null;
            } else if (line.contains("付款成功") || line.contains("支付完成")) {
                return null;
            } else if ((line.contains("转账成功") || line.contains("转账完成")) && i > pendingAt) {
                return null;
            }
        }
        // An incoming receipt ("他人向你转账", a payer label) is not this account paying.
        // A merchant field means this is a payment page that merely quotes the waiting text.
        for (String line : text) {
            if (line.contains("向你转账") || line.contains("向你付款")
                    || labelWord(line, "付款人") || labelWord(line, "付款方")
                    || labelWord(line, "转账人") || labelWord(line, "收款人")
                    || labelWord(line, "收款方") || labelWord(line, "商户") || labelWord(line, "商家")
                    || line.contains("商户:") || line.contains("商户：")) return null;
            if (PRIVATE_DIGITS.matcher(line).find()) return null;
        }
        String recipient;
        String inlineValue = null;
        boolean bare = isBarePendingLine(status);
        Matcher pending = PENDING_WECHAT.matcher(status);
        // The anonymous shape must be decided first: "待对方确认收款" also fits the named
        // pattern with "对方" as a name, which is not a person.
        if (bare) {
            recipient = "";
        } else if (pending.matches()) {
            recipient = pending.group(1).trim();
            inlineValue = pending.group(2);
            if (recipient.isEmpty()) return null; // "待 确认收款" names nobody at all.
        } else {
            return null;
        }
        if (!recipient.isEmpty() && !validPendingRecipient(recipient)) return null;
        int after = pendingAt + pendingLines;
        Long cents = null;
        if (inlineValue != null) {
            MoneyRead inline = readMoney(text, after - 1, inlineValue, false);
            if (inline.cents != null) cents = inline.cents;
        }
        if (cents == null && after < text.size()) {
            MoneyRead below = readMoney(text, after, text.get(after), false);
            if (below.cents != null) cents = below.cents;
        }
        // The big amount sits above the heading. Exactly one currency-signed value must exist
        // on the page: a second one, or a labelled amount that disagrees, is ambiguity.
        int priced = 0;
        Long pageCents = null;
        for (int i = 0; i < text.size(); i++) {
            String line = text.get(i);
            if (i >= pendingAt && i < after) continue;
            if (line.matches("^[¥￥]\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?$")) {
                Long value = money(line, false);
                if (value == null) continue;
                priced++;
                Long anchor = cents != null ? cents : pageCents;
                if (anchor != null && anchor.longValue() != value.longValue()) return null;
                if (cents == null) pageCents = value;
            } else {
                Matcher labelled = LABELLED_AMOUNT.matcher(line);
                if (labelled.matches()) {
                    // A labelled amount must parse and must agree with the headline value;
                    // an unparseable one is a layout this parser cannot vouch for.
                    Long value = money(labelled.group(1), true);
                    if (value == null) return null;
                    Long anchor = cents != null ? cents : pageCents;
                    if (anchor != null && anchor.longValue() != value.longValue()) return null;
                }
            }
        }
        if (priced > 1) return null;
        if (cents == null) cents = pageCents;
        if (cents == null || cents.longValue() <= 0) return null;
        return new Result(cents.longValue(), recipient, "", "微信", KIND_TRANSFER,
                notification, notification ? PENDING_REASON : TRANSFER_BOOKED_REASON);
    }

    /**
     * Reassembles "待 / name / 确认收款" from consecutive nodes. A bare "待" always continues;
     * "待 X" continues only while the closing phrase is still missing.
     */
    private static String combinePending(List<String> text, int i, int[] used) {
        String line = text.get(i).trim();
        if (!line.startsWith("待")) return null;
        StringBuilder combined = new StringBuilder(line);
        int n = 1;
        while (combined.indexOf("确认收款") < 0 && i + n < text.size() && n < 4) {
            String next = text.get(i + n).trim();
            if (next.isEmpty()) break;
            combined.append(' ').append(next);
            n++;
        }
        if (combined.indexOf("确认收款") < 0) return null;
        used[0] = n;
        return combined.toString();
    }

    /** A labelled amount row that could contradict the headline value. */
    private static final Pattern LABELLED_AMOUNT = Pattern.compile(
            "^.{0,12}(?:金额|实付)\\s*[:：]\\s*(.+)$");

    /** "待对方确认收款" / "待确认收款" with no person named. */
    private static boolean isBarePendingLine(String line) {
        String compact = line.replace(" ", "").replace("\u3000", "");
        // Only "对方" is an acceptable anonymous payee; a bare "待确认收款" states nothing.
        return compact.equals("待对方确认收款") || compact.equals("等待对方确认收款");
    }

    private static boolean validPendingRecipient(String value) {
        if (value.equals("我") || value.equals("你") || value.equals("您") || value.equals("本人")
                || value.equals("自己") || value.contains("转账") || value.contains("付款")
                || value.contains("支付") || value.contains("成功") || value.contains("完成")
                || value.contains("确认")) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isDigit(c) || Character.isWhitespace(c)) return false;
        }
        List<String> names = new ArrayList<String>();
        List<Integer> ranks = new ArrayList<Integer>();
        addMerchant(names, ranks, value, 2);
        return names.size() == 1;
    }

    private static boolean validRecipient(String value) {
        if (value == null || value.isEmpty() || value.equals("我") || value.equals("你")
                || value.equals("您") || value.equals("本人") || value.equals("自己")) return false;
        return !value.contains("转账") && !value.contains("付款") && !value.contains("支付")
                && !value.contains("成功") && !value.contains("完成") && !value.contains("收款人")
                && !value.contains("付款人");
    }

    /** Null means not this exact known platform row; empty means a separate price node. */
    private static String platformRowValue(String line) {
        if (PLATFORM_MERCHANT.equals(line)) return "";
        if (!line.startsWith(PLATFORM_MERCHANT)) return null;
        String tail = line.substring(PLATFORM_MERCHANT.length());
        char first = tail.charAt(0);
        if (first == ':' || first == '：') return tail.substring(1).trim();
        return Character.isWhitespace(first) ? tail.trim() : null;
    }

    private static PlatformLayout platformLayout(List<String> text) {
        int row = -1;
        for (int i = 0; i < text.size(); i++) if (platformRowValue(text.get(i)) != null) {
            // Duplicate blocks must not let one block explain a different block's amount.
            if (row >= 0) return null;
            row = i;
        }
        if (row < 0) return null;
        PlatformLayout result = new PlatformLayout();
        String value = platformRowValue(text.get(row));
        int after = row + 1;
        if (!value.isEmpty()) {
            result.price = money(value, false);
            if (result.price == null) result.price = headlineAmount(value);
            result.invalidPrice = result.price == null;
            result.priceStart = row;
            result.priceEnd = row;
        } else if (after < text.size()
                && (money(text.get(after), false) != null || currencyOnly(text.get(after))
                    || headlineAmount(text.get(after)) != null)) {
            MoneyRead price = readMoney(text, after, text.get(after), false);
            result.price = price.cents != null ? price.cents : headlineAmount(text.get(after));
            result.invalidPrice = result.price == null;
            result.priceStart = after;
            result.priceEnd = price.end;
            after = price.end + 1;
        }
        if (after < text.size()) {
            String line = text.get(after);
            if (line.equals(BANK_DISCOUNT) || line.startsWith(BANK_DISCOUNT + " ")
                    || line.startsWith(BANK_DISCOUNT + ":")) {
                result.discountStart = after;
                String tail = line.substring(BANK_DISCOUNT.length()).trim();
                if (tail.startsWith(":")) tail = tail.substring(1).trim();
                int end = after;
                if (tail.isEmpty() && end + 1 < text.size()) tail = text.get(++end);
                if (tail.startsWith("-")) {
                    tail = tail.substring(1).trim();
                    if (tail.isEmpty() && end + 1 < text.size()) tail = text.get(++end);
                    if (currencyOnly(tail) && end + 1 < text.size()) tail += text.get(++end);
                    result.discount = money(tail, false);
                }
                result.discountEnd = end;
            }
        }
        return result;
    }

    private static final class PlatformLayout {
        Long price, discount;
        int priceStart, priceEnd, discountStart = -1, discountEnd = -1;
        boolean invalidPrice;
    }

    private static boolean safeNavigation(String line) {
        return "查看账单".equals(line) || "申请退款".equals(line) || "退款服务".equals(line)
                || "对订单有疑问".equals(line) || "返回商家".equals(line);
    }

    private static List<String> normalize(List<String> source) {
        if (source == null || source.size() > MAX_LINES) return null;
        List<String> result = new ArrayList<String>();
        int total = 0;
        for (String raw : source) {
            if (raw == null) continue;
            if (raw.length() > MAX_LINE) return null;
            total += raw.length();
            if (total > MAX_TOTAL) return null;
            // Reject embedded line breaks, bidi and invisible controls rather than silently
            // turning untrusted multi-line chat text into independent trusted labels.
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if ((Character.isISOControl(c) && c != '\t')
                        || Character.getType(c) == Character.FORMAT) return null;
            }
            String line = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                    .replace('\u00a0', ' ').replaceAll("[ \\t]+", " ").trim();
            if (!line.isEmpty()) result.add(line);
        }
        return result;
    }

    /** Returns a field value (possibly empty), or null if the exact label did not match. */
    private static String field(String line, String[] labels, boolean numeric) {
        for (String label : labels) {
            if (line.equals(label)) return "";
            if (!line.startsWith(label)) continue;
            String tail = line.substring(label.length());
            char first = tail.charAt(0);
            if (first == ':' || first == '：') return tail.substring(1).trim();
            if (Character.isWhitespace(first)) return tail.trim();
            // OCR/accessibility may concatenate a numeric label and currency amount.
            if (numeric && (Character.isDigit(first) || "¥￥+-".indexOf(first) >= 0)) return tail.trim();
        }
        return null;
    }

    private static String nextValue(List<String> text, int i, String value) {
        return value.isEmpty() && i + 1 < text.size() ? text.get(i + 1) : value;
    }

    private static MoneyRead readMoney(List<String> text, int i, String value, boolean labelled) {
        int end = i;
        String candidate = value;
        if (candidate.isEmpty() && i + 1 < text.size()) {
            candidate = text.get(++end);
        }
        if (currencyOnly(candidate) && end + 1 < text.size()) {
            candidate = candidate + text.get(++end);
        }
        return new MoneyRead(money(candidate, labelled), end);
    }

    private static boolean currencyOnly(String s) {
        return "¥".equals(s) || "￥".equals(s) || "人民币".equals(s)
                || "CNY".equalsIgnoreCase(s) || "RMB".equalsIgnoreCase(s);
    }

    private static Long money(String text, boolean labelled) {
        if (text.length() > 48) return null;
        Matcher matcher = MONEY.matcher(text);
        if (!matcher.matches()) return null;
        String prefix = matcher.group(1), suffix = matcher.group(3), number = matcher.group(2);
        if (!labelled && prefix == null && suffix == null) return null;
        // Optional prefix and suffix both denote CNY; malformed/mixed currency never matches.
        String plain = number.replace(",", "");
        int dot = plain.indexOf('.');
        int digits = dot < 0 ? plain.length() : dot;
        if (digits > 7 || (digits > 1 && plain.charAt(0) == '0')) return null;
        // Large unpunctuated integers resemble identifiers, not displayed money.
        if (dot < 0 && number.indexOf(',') < 0 && digits >= 6) return null;
        try {
            long cents = new BigDecimal(plain).movePointRight(2).longValueExact();
            return cents > 0 && cents <= MAX_CENTS ? Long.valueOf(cents) : null;
        } catch (ArithmeticException | NumberFormatException ignored) {
            return null;
        }
    }

    /**
     * "<name>商户" / "<name>平台商户", only when an amount sits on the same row or right below.
     * A bare "随便平台商户" proves nothing about a payment and must stay unqualified.
     */
    private static String suffixPayee(List<String> text, int i) {
        String line = text.get(i);
        if (line.equals("商户") || line.equals("商家") || line.startsWith("收款") || line.startsWith("付款")
                || line.startsWith("商家") || line.startsWith("商户") || line.startsWith("交易")) return null;
        if (PAYEE_SUFFIX.matcher(line).matches()) {
            return i + 1 < text.size() && isAmount(text.get(i + 1)) ? line : null;
        }
        int space = line.lastIndexOf(' ');
        if (space <= 2) return null;
        String head = line.substring(0, space).trim();
        if (!PAYEE_SUFFIX.matcher(head).matches()) return null;
        return isAmount(line.substring(space + 1).trim()) ? head : null;
    }

    private static boolean isAmount(String line) {
        return money(line, false) != null || headlineAmount(line) != null;
    }

    /** First non-navigation, unconsumed line under a success headline; -1 when none. */
    private static int headlineAmountIndex(List<String> text, boolean[] consumed, int from) {
        for (int j = from; j < text.size() && j <= from + 2; j++) {
            if (consumed[j]) return -1; // A labelled field already owns this line.
            String line = text.get(j);
            if (standaloneStop(line)) continue;
            return j;
        }
        return -1;
    }

    /** The word is the whole line, or a label followed by a separator, never a chip prefix. */
    private static boolean labelWord(String line, String word) {
        if (line.equals(word)) return true;
        if (!line.startsWith(word)) return false;
        char next = line.charAt(word.length());
        return next == ':' || next == '：' || Character.isWhitespace(next);
    }

    /**
     * A waiting-transfer card is "待 X 确认收款" plus a currency-signed amount. Both are
     * required: the phrase alone also appears in ordinary chat text.
     */
    private static boolean waitingTransferSurface(List<String> text) {
        boolean waiting = false, priced = false;
        for (String line : text) {
            if (line.contains("确认收款")) waiting = true;
            if (line.matches("^[¥￥]\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?$")) priced = true;
        }
        return waiting && priced;
    }

    private static boolean standaloneStop(String line) {
        for (String stop : HEADER_STOP) if (stop.equals(line)) return true;
        return false;
    }

    /** A bare decimal is only read in the headline slot, never as a scanned free value. */
    private static Long headlineAmount(String line) {
        if (!HEADER_AMOUNT.matcher(line).matches()) return null;
        try {
            long cents = new java.math.BigDecimal(line.replace(",", "")).movePointRight(2).longValueExact();
            return cents > 0 && cents <= MAX_CENTS ? Long.valueOf(cents) : null;
        } catch (ArithmeticException | NumberFormatException ignored) {
            return null;
        }
    }

    private static void addMerchant(List<String> names, List<Integer> ranks, String value, int rank) {
        if (value == null || value.isEmpty() || value.length() > 80) return;
        if (value.equals("未知") || value.equals("未知商户") || value.equals("不明商户")
                || value.equals("商户") || value.equals("商家") || value.equals("商品")
                || value.equals("个人") || value.equals("个人收款") || value.equals("收款人")
                || value.equals("对方") || value.equals("商户名称") || value.equals("收款方")
                || value.equals("-") || value.contains("***") || value.contains("待确认")) return;
        if (value.matches("[0-9 .,+¥￥-]+") || PRIVATE_DIGITS.matcher(value).find()
                || PRIVATE_DIGITS.matcher(value.replace(" ", "").replace("-", "")).find()
                || money(value, false) != null || currencyOnly(value)
                || value.matches("(?i)(?:N/?A|NULL|UNKNOWN)")) return;
        if (field(value, ACTUAL, true) != null || field(value, PAYMENT, true) != null
                || field(value, MERCHANT, false) != null || field(value, PRODUCT, false) != null
                || field(value, ORDER, false) != null || field(value, EXCLUDED, true) != null) return;
        if (value.contains(":") || value.contains("：") || value.contains("http")
                || value.contains("支付成功") || value.contains("付款成功")
                || value.contains("银行卡") || value.contains("手机号") || value.contains("验证码")
                || value.contains("支付凭证") || value.contains("身份证")) return;
        names.add(value);
        ranks.add(Integer.valueOf(rank));
    }

    private static boolean validOrder(String id) {
        if (id == null || !id.matches("[A-Za-z0-9]{6,64}")) return false;
        // Numeric-only references of phone/card length cannot safely be distinguished.
        if (PRIVATE_ORDER_DIGITS.matcher(id).find()) return false;
        return !id.matches("([A-Za-z0-9])\\1+");
    }

    private static void reason(StringBuilder builder, String value) {
        if (builder.length() > 0) builder.append('；');
        builder.append(value);
    }

    private static final class Amount {
        final long cents;
        final int rank;
        Amount(long cents, int rank) { this.cents = cents; this.rank = rank; }
    }

    private static final class MoneyRead {
        final Long cents;
        final int end;
        MoneyRead(Long cents, int end) { this.cents = cents; this.end = end; }
    }
}
