package org.localledger.module;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.UiAutomation;
import android.os.Bundle;
import android.content.Context;
import android.os.Build;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.JSONArray;
import org.json.JSONObject;
import org.localledger.autobook.PaymentParser;
import org.localledger.autobook.ScreenCollector;
import org.localledger.autobook.ListRecency;
import org.localledger.autobook.NotificationReceipt;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.lang.reflect.Method;

/** Root app_process entry; no APK, server, network, input injection, or private payment data. */
public final class RootMain {
    public static final String VERSION = "1.0.0-rc61";
    private static final String MODULE = "/data/adb/modules/localledger_autobook";
    private final File dir;
    private final Channel[] channels = {new Channel(), new Channel()};
    private final Object guard = new Object();
    private volatile boolean closing;
    private volatile long heartbeat = SystemClock.elapsedRealtime();
    /** Stage of the current loop pass; a watchdog reports this when a Binder call wedges. */
    private volatile String scanStage = "IDLE";
    private volatile long scanStartedAt, scanMs, rootNulls;
    private long started = System.currentTimeMillis(), bookErrors, inserted, lastWriteAt;
    private String state = "STARTING", error = "NONE", phase = "PRECHECK", exception = "NONE", lastSaved = "";
    private String backend = "NONE", backendNote = "";
    private String[] causes = new String[0];
    // Last screen the rules could not read. The WebUI shows it so a layout change can be
    // reported without guessing; only control-free text nodes, capped, never a screenshot.
    private volatile String[] unmatched = new String[0];
    private volatile long unmatchedAt;
    private int flags;
    private Method rootMethod, currentUser;
    private PowerManager power;
    private KeyguardManager keyguard;
    private volatile boolean eventPending;
    /** Wall-clock end of the short fast-poll window after an event or a half-drawn receipt. */
    private volatile long fastUntil;
    /** rc61: bounded queue of parsed payment-receipt notifications awaiting ledger write. */
    private final java.util.ArrayDeque<PaymentParser.Result> noticeQueue = new java.util.ArrayDeque<PaymentParser.Result>();
    private volatile long noticesSeen, noticesBooked;
    private static final class Channel {
        long events, scans, eventAt, scanAt;
        String activity = "", stage = "NOT_SEEN", lastWindow = "";
        int nodes;
    }
    private RootMain(File data) { dir = data; }
    public static void main(String[] args) {
        relaxHiddenApi();
        String command = args.length == 0 ? "unknown" : args[0];
        String commandStep = "VALIDATE_ARGUMENTS";
        File dir = null;
        try {
            if (android.os.Process.myUid() != 0) throw new IllegalStateException("ROOT_REQUIRED");
            commandStep = "DATA_DIRECTORY";
            dir = SafeFiles.directory();
            if (args.length == 0) throw new IllegalArgumentException("COMMAND_REQUIRED");
            if ("daemon".equals(command) && args.length == 1) {
                new RootMain(dir).daemon();
            } else if ("status".equals(command) && args.length == 1) {
                JSONObject report = null;
                File status = SafeFiles.child(dir, "status.json");
                if (status.isFile() && status.length() <= 16384) {
                    report = new JSONObject(new String(Files.readAllBytes(status.toPath()), StandardCharsets.UTF_8));
                }
                print(new JSONObject().put("ok", true).put("state", report == null ? JSONObject.NULL : report)
                        .put("bootstrap", readBootstrap(dir)).put("commandDiagnostic", readCommandDiagnostic(dir))
                        .put("enabled", SafeFiles.child(dir, "enabled").isFile()).put("running", running(dir)));
            } else if ("bootcheck".equals(command) && args.length == 1) {
                print(new JSONObject().put("ok", true).put("bootstrap", bootstrapCheck(dir)));
            } else if ("notifytest".equals(command) && args.length == 1) {
                print(notifySelfTest());
            } else {
                commandStep = "OPEN_DATABASE";
                try (Ledger store = Stores.open(dir)) {
                    switch (command) {
                        case "ledger":
                            require(args.length == 1); commandStep = "READ_ENTRIES"; printRaw(store.entries()); break;
                        case "export":
                            require(args.length == 1); commandStep = "EXPORT_CSV"; printRaw(store.export()); break;
                        case "confirm":
                            require(args.length == 2); commandStep = "CONFIRM_ENTRY"; print(new JSONObject().put("ok", true).put("changed", store.confirm(id(args[1])))); break;
                        case "delete":
                            require(args.length == 2); commandStep = "DELETE_ENTRY"; print(new JSONObject().put("ok", true).put("changed", store.delete(id(args[1])))); break;
                        default: throw new IllegalArgumentException("UNKNOWN_COMMAND");
                    }
                }
                // One old failure note otherwise keeps claiming the ledger is broken long
                // after the backend recovered; a successful command retires it.
                clearCommandDiagnostic(dir);
            }
        } catch (Throwable failure) {
            if (dir != null && !("status".equals(command) || "bootcheck".equals(command))) {
                writeCommandDiagnostic(dir, command, commandStep, failure);
            }
            System.out.println("{\"ok\":false,\"error\":\"OPERATION_FAILED_NO_DATA_REMOVED\"}");
            System.exit(1);
        }
        System.exit(0);
    }
    /**
     * app_process starts with hidden-API enforcement enabled, so every reflective lookup of
     * ActivityThread.systemMain / IUiAutomationConnection / UiAutomation.connectWithTimeout
     * fails with METHOD_NOT_FOUND unless the whole boot-classpath domain is exempted.
     * Exempting here is what makes the rest of this class reachable on a real device.
     */
    private static void relaxHiddenApi() {
        try {
            Class<?> vmRuntime = Class.forName("dalvik.system.VMRuntime");
            Object runtime = vmRuntime.getMethod("getRuntime").invoke(null);
            vmRuntime.getMethod("setHiddenApiExemptions", String[].class)
                    .invoke(runtime, (Object) new String[]{"L"});
        } catch (Throwable ignored) { }
    }
    private static void print(JSONObject obj) { System.out.println(obj.toString()); }
    /** Backends already return serialized JSON; printing the object would re-encode it. */
    private static void printRaw(String json) { System.out.println(json); }
    private static void require(boolean condition) { if (!condition) throw new IllegalArgumentException("INVALID_ARGUMENT"); }
    private static long id(String s) { require(s.matches("[1-9][0-9]{0,14}")); return Long.parseLong(s); }
    private static boolean running(File dir) throws Exception {
        File file = SafeFiles.child(dir, "pid");
        if (!file.isFile() || file.length() > 16) return false;
        String pid = new String(Files.readAllBytes(file.toPath()), StandardCharsets.US_ASCII).trim();
        if (!pid.matches("[1-9][0-9]{0,8}")) return false;
        File proc = new File("/proc/" + pid + "/cmdline");
        if (!proc.isFile() && !proc.exists()) return false;
        byte[] raw = Files.readAllBytes(proc.toPath());
        String[] args = new String(raw, StandardCharsets.UTF_8).split("\u0000");
        boolean clazz = false, command = false;
        for (String a : args) { if (a.equals(RootMain.class.getName())) clazz = true; if (a.equals("daemon")) command = true; }
        return clazz && command;
    }
    private static int index(String pkg) {
        if (pkg == null) return -1;
        if (pkg.startsWith(PaymentParser.WECHAT)) return 0;
        if (pkg.startsWith(PaymentParser.ALIPAY)) return 1;
        return -1;
    }
    private static JSONObject readBootstrap(File dir) { return readSnapshot(dir, "bootstrap.json"); }
    private static JSONObject readCommandDiagnostic(File dir) { return readSnapshot(dir, "command.json"); }
    /**
     * A snapshot written by another build describes another protocol. Returning it would make
     * the WebUI reject the whole status payload, so an unusable snapshot reads as "unknown".
     */
    private static JSONObject readSnapshot(File dir, String name) {
        try {
            File file = SafeFiles.child(dir, name);
            if (file.isFile() && file.length() <= 4096) {
                JSONObject parsed = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                return VERSION.equals(parsed.optString("version", "")) ? parsed : null;
            }
        } catch (Throwable ignored) { }
        return null;
    }
    private static void clearCommandDiagnostic(File dir) {
        try {
            File file = SafeFiles.child(dir, "command.json");
            if (file.isFile()) file.delete();
        } catch (Throwable ignored) { }
    }
    private static void writeCommandDiagnostic(File dir, String command, String step, Throwable failure) {
        if (!("ledger".equals(command) || "export".equals(command)
                || "confirm".equals(command) || "delete".equals(command))) return;
        try {
            JSONArray causes = new JSONArray();
            for (String item : DiagnosticCodes.chain(failure)) causes.put(item);
            JSONArray frames = new JSONArray();
            for (String frame : DiagnosticCodes.frames(failure)) frames.put(frame);
            JSONObject result = new JSONObject().put("version", VERSION).put("command", command)
                    .put("step", step).put("exception", DiagnosticCodes.category(failure))
                    .put("causes", causes).put("frames", frames).put("updated", System.currentTimeMillis());
            SafeFiles.atomic(dir, "command.json", result.toString() + "\n");
        } catch (Throwable ignored) { }
    }
    /**
     * One-shot capsule probe. It starts the real isolated renderer instead of a
     * synthetic message, so the answer covers the whole path. A failed post is still a
     * successful probe: the report is what the WebUI needs to show.
     */
    private static JSONObject notifySelfTest() {
        JSONObject out = new JSONObject();
        String step = "PREPARE_LOOPER";
        try {
            if (Looper.myLooper() == null) Looper.prepareMainLooper();
            step = "ACTIVITY_THREAD_LOOKUP";
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            step = "SYSTEM_MAIN";
            Object thread = activityThread.getMethod("systemMain").invoke(null);
            step = "GET_SYSTEM_CONTEXT";
            Context context = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
            if (context == null) throw new IllegalStateException("NO_SYSTEM_CONTEXT");
            step = "ATTACH_NOTIFIER";
            Notifier.attach(context);
            // A manual test means "try again": clear the consecutive-failure breaker so a ROM
            // that started working (or a fixed build) is not gated by an older failure streak.
            Notifier.resetCapsuleBreaker();
            step = "POST_NOTIFICATION";
            Notifier.selfTest();
            step = "COMPLETE";
            out.put("ok", true).put("step", step);
        } catch (Throwable failure) {
            try { out.put("ok", true).put("step", step).put("error", DiagnosticCodes.category(failure)); }
            catch (Throwable ignored) { }
        }
        // Includes the bounded 5.2s shell cold-start/first-frame budget. The child owns
        // its own dwell; do not sleep here after receiving its result.
        try { out.put("notify", Notifier.reportSettled(6500L)); } catch (Throwable ignored) { }
        return out;
    }
    private static JSONObject bootstrapCheck(File dir) {
        String step = "PREPARE_LOOPER";
        JSONObject result = new JSONObject();
        Throwable failure = null;
        int sdk = Build.VERSION.SDK_INT;
        int uid = android.os.Process.myUid();
        boolean powerFound = false, keyguardFound = false;
        try {
            if (Looper.myLooper() == null) Looper.prepareMainLooper();
            step = "ACTIVITY_THREAD_LOOKUP";
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            step = "SYSTEM_MAIN";
            Object thread = activityThread.getMethod("systemMain").invoke(null);
            step = "GET_SYSTEM_CONTEXT";
            Context context = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
            if (context == null) throw new IllegalStateException("NO_SYSTEM_CONTEXT");
            step = "POWER_SERVICE";
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            powerFound = power != null;
            if (!powerFound) throw new IllegalStateException("POWER_SERVICE_UNAVAILABLE");
            step = "KEYGUARD_SERVICE";
            KeyguardManager keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            keyguardFound = keyguard != null;
            if (!keyguardFound) throw new IllegalStateException("KEYGUARD_SERVICE_UNAVAILABLE");
            step = "CURRENT_USER_LOOKUP";
            Method currentUser = Class.forName("android.app.ActivityManager").getMethod("getCurrentUser");
            if (currentUser == null) throw new NoSuchMethodException("CURRENT_USER_METHOD_UNAVAILABLE");
            // Class/method availability only: no UiAutomation instance is created or connected
            // here, so this check stays side-effect free while still telling the user whether
            // the ROM exposes the hidden surface the daemon needs.
            step = "UI_AUTOMATION_API";
            Class<?> automation = Class.forName("android.app.UiAutomation");
            Class.forName("android.app.UiAutomationConnection");
            Class.forName("android.app.IUiAutomationConnection");
            automation.getField("FLAG_NOT_ACCESSIBILITY_TOOL").getInt(null);
            automation.getField("FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES").getInt(null);
            try {
                automation.getMethod("getRootInActiveWindow", int.class);
            } catch (NoSuchMethodException missing) {
                automation.getMethod("getRootInActiveWindow");
            }
            try {
                automation.getMethod("connectWithTimeout", int.class, long.class);
            } catch (NoSuchMethodException legacy) {
                automation.getMethod("connect", int.class);
            }
        } catch (Throwable t) {
            failure = t;
        }
        String exception = DiagnosticCodes.category(failure);
        JSONArray causes = new JSONArray();
        for (String item : DiagnosticCodes.chain(failure)) causes.put(item);
        try {
            result.put("version", VERSION).put("sdk", sdk).put("uid", uid)
                    .put("state", failure == null ? "PASSED" : "FAILED").put("step", failure == null ? "COMPLETE" : step)
                    .put("exception", exception).put("causes", causes).put("powerService", powerFound)
                    .put("keyguardService", keyguardFound).put("updated", System.currentTimeMillis());
            SafeFiles.atomic(dir, "bootstrap.json", result.toString() + "\n");
        } catch (Throwable ignored) { }
        return result;
    }
    private boolean stopRequested() {
        return closing || !new File(dir, "enabled").isFile() || new File(MODULE, "disable").exists()
                || new File(MODULE, "remove").exists() || !new File(MODULE, "module.prop").isFile();
    }
    private void daemon() throws Exception {
        clearCommandDiagnostic(dir); // A fresh session retires the previous failure note.
        try (RandomAccessFile lockFile = new RandomAccessFile(SafeFiles.child(dir, "session.lock"), "rw")) {
            android.system.Os.chmod(new File(dir, "session.lock").getAbsolutePath(), 0600);
            FileLock lock = lockFile.getChannel().tryLock();
            if (lock == null) return;
            try { run(); } finally { lock.release(); }
        }
    }
    private void run() {
        HandlerThread callbacks = null; UiAutomation ui = null;
        final Thread self = Thread.currentThread();
        Thread watchdog = new Thread(() -> {
            while (!closing) {
                SystemClock.sleep(2000);
                long started = scanStartedAt;
                // A healthy scan is tens of milliseconds. Eight seconds in one stage means a
                // Binder call wedged (usually getRootInActiveWindow on a window that is being
                // replaced). Killing is the only way to release the main thread; the boot
                // supervisor restarts the collector and it rescans the still-open page.
                if (started != 0L && SystemClock.elapsedRealtime() - started > 8000L) {
                    String stage = scanStage;
                    state = "FAILED"; error = "SCAN_TIMEOUT"; phase = "SCAN_" + stage;
                    write(true);
                    SystemClock.sleep(200);
                    android.os.Process.killProcess(android.os.Process.myPid());
                    Runtime.getRuntime().halt(1);
                    return;
                }
                // A slow but healthy scan (or a su prompt) must not look like a dead loop.
                if (SystemClock.elapsedRealtime() - heartbeat > 30000L) {
                    state = "FAILED"; error = "WATCHDOG_TIMEOUT"; write();
                    android.os.Process.killProcess(android.os.Process.myPid()); return;
                }
            }
        }, "ll-watchdog");
        watchdog.setDaemon(true); watchdog.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> closing = true, "ll-shutdown"));
        try {
            SafeFiles.atomic(dir, "pid", Integer.toString(android.os.Process.myPid()) + "\n");
            write();
            if (Build.VERSION.SDK_INT < 34) { error = "ANDROID_14_REQUIRED"; state = "UNSUPPORTED"; return; }
            int notTool = UiAutomation.class.getField("FLAG_NOT_ACCESSIBILITY_TOOL").getInt(null);
            int noSuppress = UiAutomation.class.getField("FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES").getInt(null);
            // Trust the platform constants themselves instead of pinning numeric values:
            // the guarantee we need is "not a tool" + "keep real accessibility services alive".
            flags = notTool | noSuppress;
            phase = "PREPARE_LOOPER";
            if (Looper.myLooper() == null) Looper.prepareMainLooper();
            phase = "ACTIVITY_THREAD_LOOKUP";
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            phase = "SYSTEM_MAIN";
            Object thread = activityThread.getMethod("systemMain").invoke(null);
            phase = "GET_SYSTEM_CONTEXT";
            Context context = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
            if (context == null) throw new IllegalStateException("NO_SYSTEM_CONTEXT");
            phase = "NOTIFIER";
            Notifier.attach(context);
            phase = "POWER_SERVICE";
            power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            phase = "KEYGUARD_SERVICE";
            keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            phase = "CURRENT_USER_LOOKUP";
            currentUser = Class.forName("android.app.ActivityManager").getMethod("getCurrentUser");
            if (power == null || keyguard == null || currentUser == null) throw new IllegalStateException("LOCK_CHECK_UNAVAILABLE");
            phase = "CONSTRUCT";
            // getRootInActiveWindow(int) is hidden and missing on some builds; fall back to the
            // public no-argument form instead of failing the whole daemon.
            try {
                rootMethod = UiAutomation.class.getMethod("getRootInActiveWindow", int.class);
            } catch (NoSuchMethodException missing) {
                rootMethod = UiAutomation.class.getMethod("getRootInActiveWindow");
            }
            callbacks = new HandlerThread("ll-callbacks"); callbacks.start();
            Class<?> connectionType = Class.forName("android.app.IUiAutomationConnection");
            Object connection = Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance();
            ui = (UiAutomation) UiAutomation.class.getConstructor(Looper.class, connectionType)
                    .newInstance(callbacks.getLooper(), connection);
            phase = "CONNECT"; state = "CONNECTING"; write();
            connect(ui, flags);
            phase = "CONFIGURE";
            AccessibilityServiceInfo info = ui.getServiceInfo();
            if (info == null || info.isAccessibilityTool()) { error = "NON_TOOL_CHECK_FAILED"; state = "UNSUPPORTED"; return; }
            // rc61: also listen to notification events from the two payment apps so a receipt
            // that flashes by (or is paid inside a mini-program) is still captured from its
            // "微信支付 / 已支付¥23.49" notification. packageNames below already restricts
            // delivery to those two apps, so no other app's notification can reach us.
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED;
            info.packageNames = new String[]{PaymentParser.WECHAT, PaymentParser.ALIPAY};
            // 120ms merge: the event itself is already delayed by this window, so every
            // millisecond here is added to how long the success page stays invisible to us.
            info.notificationTimeout = 120;
            // Merge instead of overwrite: UiAutomationConnection already asked for
            // FLAG_INCLUDE_NOT_IMPORTANT_VIEWS, and WeChat/Alipay draw much of their text in
            // nodes marked not-important-for-accessibility. Overwriting it hides the amounts.
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            ui.setServiceInfo(info);
            info = ui.getServiceInfo();
            if (info == null || info.isAccessibilityTool()) { error = "NON_TOOL_CHECK_FAILED"; state = "UNSUPPORTED"; return; }
            ui.setOnAccessibilityEventListener(event -> {
                if (closing || event == null) return;
                CharSequence p = event.getPackageName();
                String pkg = p == null ? "" : p.toString();
                if (event.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
                    PaymentParser.Result notice = readNotice(pkg, event);
                    if (notice != null) {
                        synchronized (guard) {
                            if (noticeQueue.size() < 16) noticeQueue.addLast(notice);
                            noticesSeen++;
                            eventPending = true;
                            guard.notifyAll();
                        }
                    }
                    return;
                }
                int i = index(pkg); if (i < 0) return;
                synchronized (guard) {
                    // Wake the scan loop now instead of waiting out its poll interval.
                    eventPending = true;
                    Channel c = channels[i]; c.events++; c.eventAt = System.currentTimeMillis();
                    if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                        CharSequence cl = event.getClassName();
                        String name = cl == null ? "" : cl.toString();
                        // A dialog/popup reports a framework class (android.*). Keeping the
                        // previous activity name would keep blocking a readable result page
                        // that is drawn on top of a chat or bill list, so clear it instead.
                        c.activity = name.isEmpty() || name.startsWith("android.") ? "" : name;
                    }
                    guard.notifyAll();
                }
            });
            phase = "LEDGER";
            try (Ledger store = Stores.open(dir)) {
                backend = store.backend();
                if (store instanceof FileLedgerStore) backendNote = ((FileLedgerStore) store).fallbackNote();
                SessionGate gate = new SessionGate(store.meta("active_hash"), store.meta("active_key"));
                phase = "RUN"; state = "CONNECTED"; write();
                while (!stopRequested()) {
                    heartbeat = SystemClock.elapsedRealtime();
                    scanStartedAt = heartbeat;
                    scanStage = "SCREEN_CHECK";
                    if (!allowedScreen()) {
                        state = "PAUSED_LOCKED_OR_OTHER_USER"; lastSaved = "";
                    } else {
                        state = "CONNECTED"; scan(ui, gate, store);
                        drainNotices(store);
                    }
                    scanStage = "WRITE";
                    write();
                    scanStage = "WAIT";
                    scanStartedAt = 0L;
                    // A result card can be visible for only a couple of seconds. Poll faster and
                    // skip the wait when a fresh window event just arrived, so a scan is never
                    // consistently one tick behind the screen.
                    // A new event wakes this wait immediately; otherwise poll just often enough
                    // for the confirming sample, and use a short 120ms window while a receipt is
                    // settling or animating. rc31 always waited 400ms here, so an early wake
                    // could push the confirmation a further full interval away.
                    long poll = 400L;
                    if (gate.pending()) poll = gate.waitHint(SystemClock.elapsedRealtime());
                    if (System.currentTimeMillis() < fastUntil) poll = Math.min(poll, 120L);
                    poll = Math.max(60L, Math.min(400L, poll));
                    synchronized (guard) {
                        if (!eventPending) {
                            try { guard.wait(poll); } catch (InterruptedException ignored) { }
                        }
                        eventPending = false;
                    }
                }
                state = "STOPPED";
            }
        } catch (Throwable failure) {
            state = "FAILED";
            // Keep the failing phase plus a finite category, e.g. CONNECT_SECURITY_DENIED.
            error = phase + "_" + DiagnosticCodes.category(failure);
        } finally {
            closing = true;
            if (ui != null) {
                try { ui.setOnAccessibilityEventListener(null); ui.clearCache(); } catch (Throwable ignored) { }
                try { UiAutomation.class.getMethod("disconnect").invoke(ui); } catch (Throwable ignored) { }
            }
            if (callbacks != null) callbacks.quitSafely();
            write(true);
        }
    }
    /** Prefer the bounded (int) overload; older builds only expose the no-argument form. */
    private static void connect(UiAutomation ui, int flags) throws Exception {
        try {
            UiAutomation.class.getMethod("connectWithTimeout", int.class, long.class)
                    .invoke(ui, flags, 10000L);
        } catch (NoSuchMethodException missing) {
            UiAutomation.class.getMethod("connect", int.class).invoke(ui, flags);
        }
    }
    private AccessibilityNodeInfo activeRoot(UiAutomation ui) throws Exception {
        return rootMethod.getParameterCount() == 0
                ? (AccessibilityNodeInfo) rootMethod.invoke(ui)
                : (AccessibilityNodeInfo) rootMethod.invoke(ui, 0);
    }
    private boolean allowedScreen() {
        try {
            return power.isInteractive() && !keyguard.isKeyguardLocked() && !keyguard.isDeviceLocked()
                    && ((Integer) currentUser.invoke(null)).intValue() == 0;
        } catch (Throwable ignored) { error = "LOCK_CHECK_UNAVAILABLE"; return false; }
    }
    /**
     * rc61: read a payment-receipt notification's bounded text lines from the notification
     * extras (title, text, bigText), falling back to the event text. Raw text never leaves
     * this method: only a whitelisted {@link NotificationReceipt.Result} is returned.
     */
    private static PaymentParser.Result readNotice(String pkg, AccessibilityEvent event) {
        if (!PaymentParser.WECHAT.equals(pkg) && !PaymentParser.ALIPAY.equals(pkg)) return null;
        java.util.List<String> lines = new java.util.ArrayList<String>();
        try {
            Object data = event.getParcelableData();
            if (data instanceof Notification) {
                Bundle extras = ((Notification) data).extras;
                if (extras != null) {
                    addNoticeLine(lines, extras.getCharSequence("android.title"));
                    addNoticeLine(lines, extras.getCharSequence("android.title.bigText"));
                    addNoticeLine(lines, extras.getCharSequence("android.text"));
                    addNoticeLine(lines, extras.getCharSequence("android.bigText"));
                }
            }
        } catch (Throwable ignored) { }
        if (lines.isEmpty()) {
            java.util.List<CharSequence> text = event.getText();
            if (text != null) for (CharSequence line : text) addNoticeLine(lines, line);
        }
        try {
            return NotificationReceipt.parse(pkg, lines);
        } finally {
            lines.clear(); // Raw notification text never leaves transient memory.
        }
    }
    private static void addNoticeLine(java.util.List<String> lines, CharSequence raw) {
        if (raw == null) return;
        String line = raw.toString().trim();
        if (!line.isEmpty() && line.length() <= 200) lines.add(line);
    }

    /** Book parsed receipt notifications on the main loop thread; never block the event callback. */
    private void drainNotices(Ledger store) {
        java.util.List<PaymentParser.Result> batch = null;
        synchronized (guard) {
            if (noticeQueue.isEmpty()) return;
            batch = new java.util.ArrayList<PaymentParser.Result>(noticeQueue);
            noticeQueue.clear();
        }
        for (PaymentParser.Result result : batch) {
            try {
                String pkg = "微信".equals(result.channel) ? PaymentParser.WECHAT : PaymentParser.ALIPAY;
                String key = "page:" + java.util.UUID.randomUUID().toString();
                String fingerprint = SessionGate.hash(pkg + "|notice|" + result.cents);
                int added = store.add(pkg, result, key, fingerprint, System.currentTimeMillis());
                if (added <= 0) continue;
                inserted += added;
                error = "NONE";
                noticesBooked++;
                Notifier.booked(added, result.cents, 0, 0L,
                        result.channel, result.merchant, result.kind);
                synchronized (guard) {
                    int i = index(pkg);
                    if (i >= 0) channels[i].stage = "NOTICE_SAVED";
                }
            } catch (Exception ignored) {
                bookErrors++; error = "LEDGER_WRITE_FAILED";
            }
        }
    }

    private void scan(UiAutomation ui, SessionGate gate, Ledger store) {
        AccessibilityNodeInfo root = null;
        long scanBegin = SystemClock.elapsedRealtime();
        long elapsed = scanBegin;
        scanStartedAt = scanBegin;
        scanStage = "ROOT";
        try {
            // The previous pass cleared the interaction cache in its finally block. Clearing
            // again here was redundant and put a blocking Binder call in front of the one
            // operation that must happen promptly when a result page appears.
            root = activeRoot(ui); // no descendant prefetch
            if (root == null) {
                // The active root is briefly null during a window transition. Retry once rather
                // than miss the only moment a payment result is on screen.
                scanStage = "ROOT_RETRY";
                SystemClock.sleep(120);
                root = activeRoot(ui);
            }
            if (root == null) { rootNulls++; scanStage = "ROOT_NULL"; return; }
            CharSequence owner = root.getPackageName();
            String pkg = owner == null ? "" : owner.toString();
            synchronized (guard) { channels[0].lastWindow = pkg; channels[1].lastWindow = pkg; }
            int i = index(pkg);
            if (i < 0) { absent(gate, store, elapsed); return; }
            boolean chat;
            long quiet;
            synchronized (guard) {
                Channel c = channels[i]; c.scans++; c.scanAt = System.currentTimeMillis();
                long now = System.currentTimeMillis();
                quiet = c.eventAt == 0L ? Long.MAX_VALUE : Math.max(0L, now - c.eventAt);
                if (ScreenCollector.blockedActivity(c.activity)) {
                    c.stage = "BLOCKED_SURFACE"; absent(gate, store, elapsed); return;
                }
                chat = ScreenCollector.chatActivity(c.activity);
            }
            scanStage = "COLLECT";
            SafeCollector.Snapshot snapshot = SafeCollector.collect(new AndroidNode(root), pkg);
            synchronized (guard) { channels[i].stage = snapshot.stage(); channels[i].nodes = snapshot.nodes; }
            // WeChat paints its result cards over the chat Activity, so a chat screen is only
            // rejected when the text does not prove that a receipt is on top of it.
            boolean receipt = ScreenCollector.settlementEvidence(snapshot.lines);
            boolean messageList = false;
            for (String line : snapshot.lines) {
                if ("支付消息".equals(line)) { messageList = true; break; }
            }
            boolean chatBlocked = chat && !receipt;
            if (!snapshot.safe() || chatBlocked || ScreenCollector.blockedSurface(snapshot.lines)) {
                // safe()==false keeps its own reason (SENSITIVE/PASSWORD/FOREIGN/LIMIT);
                // otherwise the text itself proves this is a chat or bill-detail surface.
                if (snapshot.safe()) synchronized (guard) {
                    channels[i].stage = chatBlocked ? "BLOCKED_CHAT" : "BLOCKED_SURFACE";
                }
                absent(gate, store, elapsed); return;
            }
            scanStage = "PARSE";
            java.util.List<PaymentParser.Result> results = PaymentParser.parseAll(pkg, snapshot.lines, false);
            if (PaymentParser.ALIPAY.equals(pkg) && messageList) {
                // The service-message list is a fallback for a payment completed in another
                // app. Keep only cards from the last half hour; older rows are history.
                java.util.List<PaymentParser.Result> recent = new java.util.ArrayList<PaymentParser.Result>();
                long clock = System.currentTimeMillis();
                for (PaymentParser.Result result : results) {
                    if (ListRecency.recent(result, clock, ListRecency.WINDOW_MS)) recent.add(result);
                }
                results = recent;
            }
            if (results.isEmpty()) {
                rememberUnmatched(snapshot.lines);
                // A receipt that is readable but not yet parsable is usually still being laid
                // out (amount drawn before the merchant line). Poll fast for the missing field.
                if (receipt) fastUntil = System.currentTimeMillis() + 800L;
            }
            snapshot.lines.clear(); // Raw screen fragments never leave transient memory.
            if (results.isEmpty()) {
                // Readable text, but no rule matched: a new page format, not a wiring fault.
                synchronized (guard) { channels[i].stage = "TEXT_NO_MATCH"; }
                absent(gate, store, elapsed); return;
            }
            // Stability is judged on the whole card set: a list page shows several cards, and a
            // per-card gate would keep replacing its single candidate and never settle.
            String pageFingerprint = SessionGate.fingerprintPage(pkg, results);
            // A pending candidate can be a half-drawn page that has the amount but not the
            // merchant yet. Only a single, fully parsed result may use the 300ms quiet path;
            // lists and anything held for review still wait the full 400ms hard floor.
            boolean early = SessionGate.maySettleEarly(results);
            String key = gate.observe(pageFingerprint, elapsed, early ? quiet : 0L);
            if (key == null || key.equals(lastSaved) || !allowedScreen() || stopRequested()) return;
            AccessibilityNodeInfo check = null;
            scanStage = "VERIFY";
            try {
                check = activeRoot(ui);
                if (check == null || check.getWindowId() != root.getWindowId()
                        || check.getPackageName() == null || !pkg.equals(check.getPackageName().toString())) return;
            } finally { if (check != null) check.recycle(); }
            scanStage = "SAVE";
            try {
                int added = 0;
                boolean autoBooked = false;
                int autoCount = 0, pendingCount = 0;
                long autoCents = 0, pendingCents = 0;
                String firstChannel = "";
                String firstMerchant = "";
                String firstKind = PaymentParser.KIND_PAYMENT;
                long now = System.currentTimeMillis();
                for (PaymentParser.Result result : results) {
                    int grown = store.add(pkg, result, key, SessionGate.fingerprint(pkg, result), now);
                    added += grown;
                    if (grown <= 0) continue;
                    if (firstChannel.isEmpty()) {
                        firstChannel = result.channel;
                        firstMerchant = result.merchant;
                        firstKind = result.kind;
                    }
                    // rc47: every recognised payment/transfer is booked as a confirmed expense;
                    // review is only an internal stability signal, never a pending candidate.
                    autoCount++; autoCents += result.cents; autoBooked = true;
                }
                lastSaved = key;
                if (added > 0) {
                    inserted += added;
                    error = "NONE";
                    // The ledger lives inside the WebUI, so without this a successful capture
                    // is indistinguishable from a silent failure while the user is paying.
                    Notifier.booked(autoCount, autoCents, pendingCount, pendingCents,
                            firstChannel, firstMerchant, firstKind);
                }
                synchronized (guard) {
                    channels[i].stage = added == 0 ? "DUPLICATE_SKIPPED" : autoBooked ? "ENTRY_SAVED" : "PENDING_SAVED";
                }
            } catch (Exception ignored) { bookErrors++; error = "LEDGER_WRITE_FAILED"; }
        } catch (Throwable ignored) {
            error = "READ_UNAVAILABLE"; // Do not store exception messages or raw UI text.
        } finally {
            if (root != null) root.recycle();
            scanStage = "RELEASE";
            try { ui.clearCache(); } catch (Throwable ignored) { }
            scanMs = SystemClock.elapsedRealtime() - scanBegin;
            scanStage = "IDLE";
        }
    }
    private void rememberUnmatched(java.util.List<String> lines) {
        int size = Math.min(lines.size(), 16);
        String[] copy = new String[size];
        for (int i = 0; i < size; i++) {
            String line = lines.get(i);
            copy[i] = line.length() > 100 ? line.substring(0, 100) : line;
        }
        unmatched = copy;
        unmatchedAt = System.currentTimeMillis();
    }
    private void absent(SessionGate gate, Ledger store, long elapsed) {
        gate.absent(elapsed);
        if (gate.activeKey().isEmpty()) {
            lastSaved = "";
            try { store.clearSession(); } catch (Exception ignored) { bookErrors++; error = "LEDGER_WRITE_FAILED"; }
        }
    }
    private void write() { write(false); }
    /**
     * status.json is fsynced on every write, so a 1s heartbeat is enough for the WebUI while
     * keeping the scan loop free of a disk sync on every pass. State transitions force a write.
     */
    private void write(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastWriteAt < 1000L) return;
        lastWriteAt = now;
        try {
            JSONObject out = new JSONObject().put("version", VERSION).put("state", state).put("error", error)
                    .put("phase", phase).put("sdk", Build.VERSION.SDK_INT).put("flags", flags).put("started", started)
                    .put("backend", backend).put("backendNote", backendNote)
                    .put("updated", System.currentTimeMillis()).put("inserted", inserted).put("writeErrors", bookErrors)
                    .put("scanStage", scanStage).put("scanMs", scanMs).put("rootNulls", rootNulls)
                    .put("noticesSeen", noticesSeen).put("noticesBooked", noticesBooked);
            JSONObject notice = Notifier.report();
            if (notice != null) out.put("notify", notice);
            JSONArray page = new JSONArray();
            for (String line : unmatched) page.put(line);
            out.put("unmatched", new JSONObject().put("at", unmatchedAt).put("lines", page));
            synchronized (guard) { out.put("wechat", channelJson(channels[0])); out.put("alipay", channelJson(channels[1])); }
            SafeFiles.atomic(dir, "status.json", out.toString() + "\n");
        } catch (Throwable ignored) { }
    }
    private static JSONObject channelJson(Channel c) throws Exception {
        return new JSONObject().put("events", c.events).put("scans", c.scans).put("eventAt", c.eventAt)
                .put("scanAt", c.scanAt).put("stage", c.stage).put("nodes", c.nodes)
                .put("lastWindow", c.lastWindow);
    }
    private static final class AndroidNode implements SafeCollector.Node {
        private final AccessibilityNodeInfo node;
        AndroidNode(AccessibilityNodeInfo n) { node = n; }
        public boolean sensitive() {
            // API 34+; older builds simply have no sensitivity marking.
            try { return node.isAccessibilityDataSensitive(); } catch (Throwable ignored) { return false; }
        }
        public boolean password() { return node.isPassword(); }
        public boolean visible() { return node.isVisibleToUser(); }
        public boolean editable() { return node.isEditable(); }
        public String owner() { CharSequence p = node.getPackageName(); return p == null ? null : p.toString(); }
        public String text() { CharSequence s = node.getText(); return s == null ? null : s.toString(); }
        public String description() { CharSequence s = node.getContentDescription(); return s == null ? null : s.toString(); }
        public int children() { return node.getChildCount(); }
        public SafeCollector.Node child(int i) { AccessibilityNodeInfo n = node.getChild(i); return n == null ? null : new AndroidNode(n); }
        public void close() { node.recycle(); }
    }
}
