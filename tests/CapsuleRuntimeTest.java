package org.localledger.module;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class CapsuleRuntimeTest {
    private static int checks;
    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) throw new AssertionError(label);
    }

    public static class LazyTypeface {
        public static Object DEFAULT, DEFAULT_BOLD;
        static boolean defaultsReady;
        static int loads;
        public static Object defaultFromStyle(int style) {
            if (!defaultsReady) throw new NullPointerException("sDefaults");
            return style == 1 ? DEFAULT_BOLD : DEFAULT;
        }
        public static Object create(String family, int style) {
            if (DEFAULT == null) throw new NullPointerException("mStyle");
            return defaultFromStyle(style);
        }
        public static void loadPreinstalledSystemFontMap() {
            loads++;
            DEFAULT = new Object(); DEFAULT_BOLD = new Object(); defaultsReady = true;
        }
    }
    public static class BrokenTypeface extends LazyTypeface {
        public static void loadPreinstalledSystemFontMap() { }
    }
    public static class ThrowingTypeface extends LazyTypeface {
        public static void loadPreinstalledSystemFontMap() {
            throw new IllegalArgumentException("fixture font failure");
        }
    }
    private static void reset() {
        LazyTypeface.DEFAULT = null; LazyTypeface.DEFAULT_BOLD = null;
        LazyTypeface.defaultsReady = false; LazyTypeface.loads = 0;
    }
    public static void main(String[] args) throws Exception {
        reset();
        boolean reproduced = false;
        try { LazyTypeface.create(null, 0); }
        catch (NullPointerException expected) { reproduced = true; }
        check(reproduced, "unbound app_process defaults must reproduce mStyle failure");
        HeadlessFonts.initialize(LazyTypeface.class);
        check(LazyTypeface.DEFAULT != null, "DEFAULT initialized");
        check(LazyTypeface.DEFAULT_BOLD != null, "DEFAULT_BOLD initialized");
        check(LazyTypeface.defaultFromStyle(1) != null, "sDefaults initialized");
        check(LazyTypeface.loads == 1, "initializer invoked once");
        HeadlessFonts.initialize(LazyTypeface.class);
        check(LazyTypeface.loads == 1, "already initialized defaults untouched");
        LazyTypeface.defaultsReady = false;
        HeadlessFonts.initialize(LazyTypeface.class);
        check(LazyTypeface.loads == 2, "non-null public fields alone not enough");
        reset();
        try {
            HeadlessFonts.initialize(BrokenTypeface.class);
            throw new AssertionError("incomplete initializer accepted");
        } catch (IllegalStateException expected) {
            check("FONT_DEFAULTS_UNAVAILABLE".equals(expected.getMessage()), "incomplete defaults diagnosed");
        }
        reset();
        try {
            HeadlessFonts.initialize(ThrowingTypeface.class);
            throw new AssertionError("initializer failure ignored");
        } catch (IllegalStateException expected) {
            check("FONT_INIT_FAILED".equals(expected.getMessage()), "initializer failure reported");
            check(expected.getCause() instanceof IllegalArgumentException, "root cause retained");
        }
        check(CapsuleProtocol.terminal("SHOWN SHELL_APP_OVERLAY_FRAME"), "frame verdict accepted");
        check(CapsuleProtocol.terminal("FAILED FONT_INIT NullPointerException"), "failed stage accepted");
        check(!CapsuleProtocol.terminal(null), "missing verdict not success");
        check(!CapsuleProtocol.terminal(""), "empty verdict not success");
        check(!CapsuleProtocol.terminal("SHOWN"), "incomplete verdict rejected");
        check(!CapsuleProtocol.terminal("STARTING"), "nonterminal verdict ignored");
        check(!CapsuleProtocol.terminal("SHOWN frame\nFAILED other"), "multiline rejected");
        check(!CapsuleProtocol.terminal("SHOWN frame\rFAILED other"), "CR rejected");
        StringBuilder longText = new StringBuilder("FAILED ");
        for (int i = 0; i < 400; i++) longText.append('x');
        check(!CapsuleProtocol.terminal(longText.toString()), "unbounded verdict rejected");
        File directory = Files.createTempDirectory("capsule-runtime-").toFile();
        File first = new File(directory, "source.jar"), second = new File(directory, "staged.jar");
        try {
            Files.write(first.toPath(), "rc24".getBytes(StandardCharsets.UTF_8));
            check(!CapsuleProtocol.samePayload(first, second), "absent staging needs refresh");
            Files.write(second.toPath(), "rc24".getBytes(StandardCharsets.UTF_8));
            check(CapsuleProtocol.samePayload(first, second), "identical bytes reused");
            Files.write(second.toPath(), "rc25".getBytes(StandardCharsets.UTF_8));
            check(first.length() == second.length(), "equal-length upgrade fixture");
            check(!CapsuleProtocol.samePayload(first, second), "equal-length stale payload refreshed");
            Files.write(second.toPath(), "rc25-extra".getBytes(StandardCharsets.UTF_8));
            check(!CapsuleProtocol.samePayload(first, second), "different length refreshed");
        } finally { first.delete(); second.delete(); directory.delete(); }
        check(CapsuleProtocol.terminal("SHOWN ROOT_SURFACE_BUFFER_COMMITTED"), "root commit accepted");
        check(CapsuleProtocol.terminal("SKIPPED SCREEN_SESSION_BLOCKED"), "screen skip accepted");
        check(CapsuleLayout.allowed(true, false, 0), "awake unlocked owner may display");
        check(!CapsuleLayout.allowed(false, false, 0), "screen off denied");
        check(!CapsuleLayout.allowed(true, true, 0), "keyguard denied");
        check(!CapsuleLayout.allowed(true, false, 10), "secondary user denied");
        check(!CapsuleLayout.allowed(false, true, 10), "multiple blockers denied");
        int[] full = CapsuleLayout.bounds(1240, 2772, 3f);
        check(full[0] == 0 && full[1] == 0 && full[2] == 1240 && full[3] == 2772,
                "compositor layer covers the full display (capsule painted in top strip)");
        check(CapsuleLayout.DISPLAY_MILLIS == 3500L, "capsule rests 3.5 seconds");
        int[][] invalid = {{100, 200, 3}, {1240, 200, 3}, {100, 2772, 3}, {1240, 2772, 3}};
        // {100,200,3} too small; {1240,200,3} too short; both must be rejected.
        for (int i = 0; i < 3; i++) {
            int[] input = invalid[i];
            boolean rejected = false;
            try { CapsuleLayout.bounds(input[0], input[1], input[2]); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "invalid/unsafe geometry rejected");
        }
        for (float invalidDensity : new float[]{Float.NaN, Float.POSITIVE_INFINITY, 0f, 9f}) {
            boolean rejected = false;
            try { CapsuleLayout.bounds(1240, 2772, invalidDensity); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "invalid density rejected");
        }
        check("NONE".equals(CapsuleNotice.mode(0, 0)), "empty batch does not display");
        check("BOOKED".equals(CapsuleNotice.mode(1, 0)), "confirmed batch mode");
        check("REVIEW".equals(CapsuleNotice.mode(0, 1)), "pending batch mode");
        check("MIXED".equals(CapsuleNotice.mode(1, 1)), "mixed batch mode");
        check("BOOKED".equals(CapsuleNotice.mode(Integer.MAX_VALUE, 0)), "counts not exposed");
        for (String mode : new String[]{"BOOKED", "REVIEW", "MIXED", "TEST"}) {
            check(CapsuleNotice.valid(mode), "public mode accepted");
        }
        check("A".equals(CapsuleNotice.icon("支付宝")), "alipay ledger name maps to A");
        check("W".equals(CapsuleNotice.icon("微信")), "wechat ledger name maps to W");
        check("N".equals(CapsuleNotice.icon("")), "unknown channel draws no tile");
        check("P".equals(CapsuleNotice.kindCode("付款")), "payment kind code");
        check("T".equals(CapsuleNotice.kindCode("转账")), "transfer kind code");
        check("支出 · 自动识别".equals(CapsuleNotice.typeText("P")), "payment receipt type line");
        check("转账 · 自动识别".equals(CapsuleNotice.typeText("T")), "transfer receipt type line");
        check("备注：微信 · 付款".equals(CapsuleNotice.noteText("W", "P")), "wechat payment note");
        check("备注：支付宝 · 转账".equals(CapsuleNotice.noteText("A", "T")), "alipay transfer note");
        check("¥40.00".equals(CapsuleNotice.amount(4000L)), "receipt amount keeps two decimals");
        check("¥1,234.56".equals(CapsuleNotice.amount(123456L)), "receipt amount groups thousands");
        check("¥0.01".equals(CapsuleNotice.amount(1L)), "one fen on the receipt");
        // rc60: restored static capsule wording.
        check("微信支付12.50元".equals(CapsuleNotice.text("BOOKED", "W", 1250L)), "wechat capsule text");
        check("已消费40元".equals(CapsuleNotice.text("BOOKED", "A", 4000L)), "alipay capsule text");
        check("已记账".equals(CapsuleNotice.text("BOOKED", "W", 0L)), "zero amount capsule text");
        check("12.05".equals(CapsuleNotice.money(1205L)), "fen keeps two digits");
        check("12.50".equals(CapsuleNotice.money(1250L)), "trailing zero kept");
        check("0.01".equals(CapsuleNotice.money(1L)), "one fen");
        boolean badAmount = false;
        try { CapsuleNotice.money(-1L); } catch (IllegalArgumentException expected) { badAmount = true; }
        check(badAmount, "negative amount refused");
        badAmount = false;
        try { CapsuleNotice.money(CapsuleNotice.MAX_CENTS + 1); }
        catch (IllegalArgumentException expected) { badAmount = true; }
        check(badAmount, "unbounded amount refused");
        boolean badChannel = false;
        try { CapsuleNotice.icon("¥1.00 merchant"); }
        catch (IllegalArgumentException expected) { badChannel = true; }
        check(badChannel, "arbitrary channel text refused");
        check(!CapsuleNotice.valid(null), "null mode refused");
        check(!CapsuleNotice.valid("¥1.00 merchant"), "arbitrary transaction text refused");
        check(!CapsuleNotice.valid("NONE"), "empty mode cannot render");
        boolean negative = false;
        try { CapsuleNotice.mode(-1, 0); } catch (IllegalArgumentException expected) { negative = true; }
        check(negative, "negative counts refused");
        String token = CapsuleNotice.encodeMerchant("瑞幸咖啡");
        check(token.matches("[A-Za-z0-9_-]+"), "merchant token is argv-safe");
        check("瑞幸咖啡".equals(CapsuleNotice.merchant(token)), "merchant roundtrip");
        check("已识别消费".equals(CapsuleNotice.merchant("")), "empty token degradation");
        check("已识别消费".equals(CapsuleNotice.merchant("!!not-base64!!")), "bad token refused");
        check(CapsuleNotice.merchant(CapsuleNotice.encodeMerchant("a\u0001b\nc")).equals("abc"),
                "control characters stripped from merchant");
        check(CapsuleNotice.noText(0L, 4000L).matches("NO\\.[0-9A-F]{4}"), "receipt serial format");
        check(CapsuleNotice.timeText(0L).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"),
                "receipt time format");
        System.out.println("CapsuleRuntimeTest: " + checks + " assertions passed");
    }
}
