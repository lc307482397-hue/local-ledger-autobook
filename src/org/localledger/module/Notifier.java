package org.localledger.module;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;

import org.json.JSONObject;

/**
 * rc20: an immersive status-bar capsule per batch of entries. Without it a capture that worked
 * silently looks exactly like one that failed, because the ledger is only visible in the WebUI.
 *
 * The notification-bar route was removed at the user's request ("太丑了"): this ROM accepted
 * Shell notifications but never drew them as banners, and the Toast path threw SecurityException
 * because a headless root process cannot register a toast under the system context's package.
 * rc26: Android 16 rejects unmanaged app_process PIDs in WindowManager Session.
 * An isolated Root SurfaceControl/BLAST renderer submits one bounded, non-interactive
 * layer. It cannot prove human visibility; it stops on lock/screen-off/user/rotation change.
 */
final class Notifier {
    /**
     * rc9 shipped "localledger_entries"; if the ROM or the user muted that channel, Android
     * never lets the app raise it again. A new id is the only way to get a clean default.
     */
    private static final String CHANNEL = "localledger_entries_v2";
    private static final String LEGACY_CHANNEL = "localledger_entries";
    private static final int ID = 1002;
    private static volatile Context context;
    private static volatile NotificationManager manager;
    private static volatile String state = "NOT_ATTACHED";
    private static volatile String detail = "";
    private static volatile int importance = -1;
    private static volatile int filter = -1;
    private static volatile String buzzState = "NOT_ATTACHED";
    private static volatile int shellRoute;
    /** Self-drawn overlay; not a system/vendor promoted notification or permission bypass. */
    private static volatile String capsuleState = "NOT_ATTACHED";
    private static volatile String capsuleDetail = "";
    /** rc24 breaker. Every attempt forks an app_process and waits for its verdict, so a ROM
     *  that can never render the overlay would make every single payment pay that cost. After
     *  three consecutive failures the capsule stops trying and reporting says so, which keeps
     *  the capture path fast. Restarting this process resets its counter. */
    private static final int CAPSULE_FAILURE_LIMIT = 3;
    private static volatile int capsuleFailures;
    private static volatile boolean capsuleOff;
    private static volatile long at;
    /** rc59: warm standby renderer; a payment then costs one frame instead of a process start. */
    private static volatile Process warm;
    private static volatile java.io.BufferedWriter warmIn;
    /** Set once the standby renderer proved unhealthy; it is not restarted in this daemon run. */
    private static volatile boolean warmOff;

    private Notifier() { }

    static void attach(Context systemContext) {
        // rc20: the notification channel is no longer used for the tip. Setting it up is kept
        // best-effort (harmless on ROMs that allow it) but can never block the capsule, which
        // uses its own isolated Root renderer.
        context = systemContext;
        try {
            manager = (NotificationManager) systemContext.getSystemService(Context.NOTIFICATION_SERVICE);
        } catch (Throwable ignored) { }
        if (manager != null && Build.VERSION.SDK_INT >= 26) {
            try {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL, "记账结果", NotificationManager.IMPORTANCE_HIGH);
                channel.setDescription("付款或转账被识别并记账后的提示");
                channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                manager.createNotificationChannel(channel);
                NotificationChannel created = manager.getNotificationChannel(CHANNEL);
                importance = created == null ? -1 : created.getImportance();
            } catch (Throwable ignored) { }
        }
        capsuleState = "READY";
        capsuleDetail = "";
        state = "CAPSULE_ONLY";
        detail = "";
        // rc59: pay the app_process start, fonts, SurfaceControl and first buffer once, at daemon
        // start, so the first payment of a session is not the slow one.
        warmOff = false;
        ensurePostThread();
        postHandler.post(Notifier::ensureWarm);
    }

    static void booked(int autoCount, long autoCents, int pendingCount, long pendingCents,
                       String channel, String merchant, String kind) {
        // rc51: the receipt shows a bounded merchant token and a P/T kind flag alongside the
        // channel and total; order id and card clock label still never leave the ledger.
        long total = autoCents + pendingCents;
        if (total < 0 || total > CapsuleNotice.MAX_CENTS) total = CapsuleNotice.MAX_CENTS;
        enqueue(CapsuleNotice.mode(autoCount, pendingCount), CapsuleNotice.icon(channel), total,
                CapsuleNotice.encodeMerchant(merchant), CapsuleNotice.kindCode(kind));
    }

    /** The probe shows the real receipt layout with a 0.01 example amount, then disappears. */
    static void selfTest() {
        enqueue("TEST", "A", 1L, CapsuleNotice.encodeMerchant("示例商户"), "P");
    }

    private static void enqueue(final String mode, final String icon, final long cents,
                                final String merchant, final String kind) {
        final Context ctx = context;
        final NotificationManager service = manager;
        if (ctx == null) { state = "NOT_ATTACHED"; return; }
        if (!CapsuleNotice.valid(mode)) return;
        // Binder calls and app_process cold start never run on the collector thread.
        setDelivering(true);
        ensurePostThread();
        postHandler.post(new Runnable() {
            public void run() { deliver(ctx, service, mode, icon, cents, merchant, kind); }
        });
    }

    private static void deliver(Context ctx, NotificationManager service, String mode, String icon,
                                long cents, String merchant, String kind) {
        // rc20: the user asked to remove notification-bar posts entirely ("太丑了") and to show
        // an immersive status-bar capsule instead. Both the notification post and the Toast path
        // are gone: on this ROM the system context's package (uid 1000) does not match the process
        // uid (0), so NotificationService rejects toast registration with SecurityException, and
        // the "Shell" notification is accepted but never drawn as a heads-up banner. This path now does vibration plus an isolated compositor layer.
        try {
            buzz(ctx);
            filter = currentFilter(service);
        } catch (Throwable ignored) { }
        try {
            showCapsule(mode, icon, cents, merchant, kind);
        } catch (Throwable failure) {
            capsuleState = "FAILED";
            capsuleDetail = failure.getClass().getSimpleName();
        }
        state = "CAPSULE_ONLY";
        detail = "";
        at = System.currentTimeMillis();
        setDelivering(false);
    }

    /** Render out-of-process so a ViewRootImpl traversal failure cannot kill the collector. */
    private static void showCapsule(String mode, String icon, long cents, String merchant,
                                    String kind) {
        if (capsuleOff) {
            capsuleState = "GAVE_UP";
            capsuleDetail = "连续 " + capsuleFailures + " 次失败，已停止尝试";
            return;
        }
        String verdict = rootCapsule(mode, icon, cents, merchant, kind);
        if (verdict.startsWith("SHOWN")) {
            capsuleState = "SHOWN";
            capsuleDetail = verdict.substring("SHOWN".length()).trim();
            capsuleFailures = 0;
            at = System.currentTimeMillis();
            return;
        }
        if (verdict.startsWith("SKIPPED")) {
            capsuleState = "SKIPPED";
            capsuleDetail = verdict;
            return;
        }
        if (verdict.startsWith("TIMEOUT")) {
            capsuleState = "TIMEOUT";
            capsuleDetail = verdict;
            return; // A slow start is not evidence of a permanent ROM failure.
        }
        capsuleFailures++;
        if (capsuleFailures >= CAPSULE_FAILURE_LIMIT) {
            capsuleOff = true;
            capsuleState = "GAVE_UP";
            capsuleDetail = (verdict.isEmpty() ? "NO_ROOT_CHILD" : verdict);
            return;
        }
        capsuleState = "FAILED";
        capsuleDetail = verdict.isEmpty() ? "NO_ROOT_CHILD" : verdict;
    }

    /** Reset this process only. The one-shot probe cannot reset the daemon's static fields. */
    static void resetCapsuleBreaker() {
        capsuleFailures = 0;
        capsuleOff = false;
    }

    private static volatile boolean delivering;
    private static Handler postHandler;
    private static void ensurePostThread() {
        if (postHandler != null) return;
        synchronized (Notifier.class) {
            if (postHandler == null) {
                HandlerThread thread = new HandlerThread("localledger-notify");
                thread.start();
                postHandler = new Handler(thread.getLooper());
            }
        }
    }
    private static void setDelivering(boolean active) { delivering = active; }

    private static void buzz(Context ctx) {
        try {
            Vibrator vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) { buzzState = "NO_VIBRATOR"; return; }
            vibrator.vibrate(VibrationEffect.createOneShot(120L, VibrationEffect.DEFAULT_AMPLITUDE));
            buzzState = "VIBRATED";
        } catch (Throwable failure) {
            buzzState = "FAILED";
        }
    }

    private static int currentFilter(NotificationManager service) {
        try { return service.getCurrentInterruptionFilter(); } catch (Throwable ignored) { return -1; }
    }

    private static String rootCapsule(String mode, String icon, long cents, String merchant,
                                      String kind) {
        // rc59: prefer the warm standby renderer. It already owns a hidden layer and its surface,
        // so a payment costs one frame plus the buffer commit instead of a full process start.
        String verdict = warmCapsule(mode, icon, cents, merchant, kind);
        if (verdict != null && (verdict.startsWith("SHOWN") || verdict.startsWith("SKIPPED"))) {
            return verdict;
        }
        if (verdict != null) {
            // The standby renderer is unhealthy: drop it and never try it again in this run.
            warmOff = true;
            closeWarm();
        } else {
            // Not running yet: start it now so the next payment is already warm.
            ensureWarm();
        }
        return coldCapsule(mode, icon, cents, merchant, kind);
    }

    /** Start (or restart) the standby renderer. Best effort: a failure just keeps the cold path. */
    private static void ensureWarm() {
        if (warmOff) return;
        try {
            if (warm != null && warm.isAlive() && warmIn != null) return;
            closeWarm();
            java.io.File payload = new java.io.File(
                    "/data/adb/modules/localledger_autobook/ledger.jar");
            if (!payload.isFile() || !payload.getCanonicalPath().equals(payload.getPath())) return;
            ProcessBuilder builder = new ProcessBuilder("/system/bin/app_process", "/system/bin",
                    "org.localledger.module.CapsuleWarm");
            builder.environment().put("CLASSPATH", payload.getAbsolutePath());
            builder.redirectErrorStream(true).redirectOutput(new java.io.File("/dev/null"));
            Process process = builder.start();
            warm = process;
            warmIn = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                    process.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            // A renderer that cannot even start will not start on the next payment either.
            warmOff = true;
            closeWarm();
        }
    }

    private static void closeWarm() {
        java.io.BufferedWriter writer = warmIn;
        warmIn = null;
        Process process = warm;
        warm = null;
        try { if (writer != null) writer.close(); } catch (Throwable ignored) { }
        try { if (process != null && process.isAlive()) process.destroyForcibly(); }
        catch (Throwable ignored) { }
    }

    /** Returns null when no standby renderer is available; otherwise its verdict. */
    private static String warmCapsule(String mode, String icon, long cents, String merchant,
                                      String kind) {
        Process process = warm;
        java.io.BufferedWriter writer = warmIn;
        if (process == null || writer == null || !process.isAlive()) return null;
        java.io.File result = null;
        try {
            java.io.File data = SafeFiles.directory();
            sweepStaleResults(data);
            result = SafeFiles.child(data, "capsule-" + java.util.UUID.randomUUID() + ".result");
            synchronized (Notifier.class) {
                writer.write("SHOW " + mode + " " + icon + " " + cents + " "
                        + result.getAbsolutePath() + " " + merchant + " " + kind);
                writer.newLine();
                writer.flush();
            }
            long deadline = SystemClock.elapsedRealtime() + 5200L;
            while (SystemClock.elapsedRealtime() < deadline) {
                String text = readVerdict(result.getPath());
                if (text != null) return text;
                if (!process.isAlive()) {
                    text = readVerdict(result.getPath());
                    return text != null ? text : "FAILED WARM_EXIT_" + process.exitValue();
                }
                Thread.sleep(30L);
            }
            return "TIMEOUT WARM_SURFACE_COMMIT";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "TIMEOUT WARM_INTERRUPTED";
        } catch (Throwable failure) {
            return "FAILED WARM_WRITE " + failure.getClass().getSimpleName();
        } finally {
            if (result != null) {
                result.delete();
                new java.io.File(result.getPath() + ".new").delete();
            }
        }
    }

    private static String coldCapsule(String mode, String icon, long cents, String merchant,
                                      String kind) {
        // Already Root: no su-to-shell, /data/local/tmp staging or process registration spoof.
        // Android 16 WMS rejects unmanaged PIDs. CapsuleMain uses only SurfaceControl/BLAST.
        java.io.File result = null;
        Process process = null;
        boolean committed = false;
        try {
            java.io.File data = SafeFiles.directory();
            sweepStaleResults(data);
            result = SafeFiles.child(data, "capsule-" + java.util.UUID.randomUUID() + ".result");
            java.io.File payload = new java.io.File(
                    "/data/adb/modules/localledger_autobook/ledger.jar");
            if (!payload.isFile() || !payload.getCanonicalPath().equals(payload.getPath())) {
                return "FAILED PAYLOAD_MISSING";
            }
            ProcessBuilder builder = new ProcessBuilder("/system/bin/app_process", "/system/bin",
                    "org.localledger.module.CapsuleMain", mode, icon, Long.toString(cents),
                    result.getAbsolutePath(), merchant, kind);
            builder.environment().put("CLASSPATH", payload.getAbsolutePath());
            builder.redirectInput(new java.io.File("/dev/null"));
            builder.redirectErrorStream(true).redirectOutput(new java.io.File("/dev/null"));
            process = builder.start();
            long deadline = SystemClock.elapsedRealtime() + 5200L;
            while (SystemClock.elapsedRealtime() < deadline) {
                String text = readVerdict(result.getPath());
                if (text != null) { committed = text.startsWith("SHOWN "); return text; }
                if (!process.isAlive()) {
                    text = readVerdict(result.getPath());
                    return text != null ? text : "FAILED ROOT_CHILD_EXIT_" + process.exitValue();
                }
                Thread.sleep(50L);
            }
            return "TIMEOUT SURFACE_COMMIT";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "TIMEOUT INTERRUPTED";
        } catch (Throwable failure) {
            return "FAILED ROOT_CHILD_START " + failure.getClass().getSimpleName();
        } finally {
            if (!committed && process != null && process.isAlive()) {
                try { process.destroyForcibly(); } catch (Throwable ignored) { }
            }
            if (result != null) {
                result.delete();
                new java.io.File(result.getPath() + ".new").delete();
            }
        }
    }

    /**
     * Each attempt writes one one-shot verdict file and deletes it in {@code finally}. A child
     * killed between write and delete (watchdog, ROM, user force-stop) leaves the file behind,
     * and every later attempt adds another, so the root-only data directory would slowly fill
     * with dead verdicts. Anything older than ten minutes cannot belong to a live attempt: the
     * child's own watchdog ends it after fourteen seconds.
     */
    private static void sweepStaleResults(java.io.File data) {
        try {
            java.io.File[] files = data.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - 600000L;
            for (java.io.File file : files) {
                String name = file.getName();
                if (!name.startsWith("capsule-")) continue;
                if (!name.endsWith(".result") && !name.endsWith(".result.new")) continue;
                if (file.lastModified() < cutoff) file.delete();
            }
        } catch (Throwable ignored) { }
    }

    private static String readVerdict(String path) {
        try {
            java.io.File file = new java.io.File(path);
            if (!file.isFile() || file.length() > 512) return null;
            byte[] raw = new byte[(int) file.length()];
            java.io.FileInputStream stream = new java.io.FileInputStream(file);
            try {
                int offset = 0;
                while (offset < raw.length) {
                    int read = stream.read(raw, offset, raw.length - offset);
                    if (read <= 0) break;
                    offset += read;
                }
            } finally {
                stream.close();
            }
            String text = new String(raw, java.nio.charset.StandardCharsets.UTF_8).trim();
            return CapsuleProtocol.terminal(text) ? text : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
    static JSONObject report() {
        try {
            return new JSONObject().put("state", state).put("detail", detail).put("at", at)
                    .put("importance", importance).put("filter", filter)
                    .put("toast", "DISABLED").put("toastDetail", "")
                    .put("buzz", buzzState).put("shellRoute", shellRoute)
                    .put("live", capsuleState).put("liveDetail", capsuleDetail)
                    .put("liveFailures", capsuleFailures).put("liveOff", capsuleOff);
        } catch (Throwable ignored) {
            return null;
        }
    }
    /** The probe runs in its own process and exits immediately; wait for the async delivery. */
    static JSONObject reportSettled(long millis) {
        long deadline = System.currentTimeMillis() + millis;
        while (delivering && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50L); } catch (InterruptedException ignored) { break; }
        }
        return report();
    }
}
