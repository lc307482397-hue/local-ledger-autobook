package org.localledger.module;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceControl;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * rc60: warm standby renderer. The overlay used to fork a fresh app_process for every payment,
 * so the first frame appeared one to two seconds after the vibration: process start,
 * ActivityThread.systemMain, font setup, SurfaceControl/BLAST creation and the first buffer commit
 * all happened on the notification path.
 *
 * This process does that work once, keeps the (hidden) layer and its surface alive, and waits on
 * stdin for a single "SHOW ..." line. A payment then costs one static capsule frame plus the
 * commit — no animation, no frame loop, nothing to stutter. Every show still re-checks the screen
 * gate and rotation, writes the same one-shot verdict file the cold renderer writes, and hides the
 * layer again when the dwell ends. A newer request supersedes a running show. The process exits
 * when stdin closes (daemon gone), after fifteen idle minutes, or after two hours; the daemon
 * falls back to the cold renderer whenever this one is unavailable or fails.
 */
public final class CapsuleWarm {
    private static final long IDLE_TIMEOUT_MILLIS = 15L * 60L * 1000L;
    private static final long MAX_LIFETIME_MILLIS = 2L * 60L * 60L * 1000L;
    private static final int DEFAULT_DISPLAY = Display.DEFAULT_DISPLAY;

    private static final Object LAYER_LOCK = new Object();
    private static final ConcurrentLinkedQueue<String> COMMANDS = new ConcurrentLinkedQueue<>();

    private static volatile boolean done;
    private static volatile boolean busy;
    private static SurfaceControl layer;
    private static Surface surface;
    private static Object queue;
    private static Handler handler;
    private static Gate gate;
    private static Display display;
    private static DisplayMetrics metrics;
    private static int rotation;
    private static int stack;
    private static int[] box;
    private static int statusBar;
    private static long lastActive;

    public static void main(String[] args) {
        Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> shutdown());
        Thread watchdog = new Thread(() -> {
            try { Thread.sleep(MAX_LIFETIME_MILLIS); } catch (InterruptedException ignored) { return; }
            android.os.Process.killProcess(android.os.Process.myPid());
            Runtime.getRuntime().halt(0);
        }, "localledger-warm-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            if (android.os.Process.myUid() != 0) System.exit(2);
            relaxHiddenApi();
            if (Looper.myLooper() == null) Looper.prepareMainLooper();
            HeadlessFonts.initialize();
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("systemMain").invoke(null);
            Context context = (Context) at.getMethod("getSystemContext").invoke(thread);
            if (context == null) throw new IllegalStateException("NO_SYSTEM_CONTEXT");
            SafeFiles.directory();
            if (context.checkCallingOrSelfPermission("android.permission.ACCESS_SURFACE_FLINGER")
                    != PackageManager.PERMISSION_GRANTED) {
                System.exit(3);
            }
            gate = new Gate(context);
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            display = dm == null ? null : dm.getDisplay(DEFAULT_DISPLAY);
            if (display == null) throw new IllegalStateException("NO_DEFAULT_DISPLAY");
            metrics = new DisplayMetrics();
            display.getRealMetrics(metrics);
            rotation = display.getRotation();
            int statusId = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
            statusBar = statusId == 0 ? 0 : context.getResources().getDimensionPixelSize(statusId);
            box = CapsuleLayout.bounds(metrics.widthPixels, metrics.heightPixels, metrics.density);
            stack = (Integer) Display.class.getDeclaredMethod("getLayerStack").invoke(display);
            layer = new SurfaceControl.Builder().setName("LocalLedgerCapsule")
                    .setBufferSize(box[2], box[3]).setFormat(PixelFormat.TRANSLUCENT)
                    .setOpaque(false).setHidden(true).build();
            if (!layer.isValid()) throw new IllegalStateException("INVALID_SURFACE_CONTROL");
            Class<?> blast = Class.forName("android.graphics.BLASTBufferQueue");
            queue = blast.getConstructor(String.class, boolean.class)
                    .newInstance("LocalLedgerCapsule", false);
            blast.getMethod("update", SurfaceControl.class, int.class, int.class, int.class)
                    .invoke(queue, layer, box[2], box[3], PixelFormat.TRANSLUCENT);
            surface = (Surface) blast.getMethod("createSurface").invoke(queue);
            if (surface == null || !surface.isValid()) throw new IllegalStateException("INVALID_SURFACE");
            handler = new Handler(Looper.myLooper());
            lastActive = SystemClock.elapsedRealtime();
            startReader();
            handler.post(IDLE_CHECK);
            Looper.loop();
        } catch (Throwable failure) {
            shutdown();
        }
    }

    // ---------------------------------------------------------------- commands

    private static void startReader() {
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while (!done && (line = in.readLine()) != null) {
                    String command = line.trim();
                    if (command.isEmpty()) continue;
                    COMMANDS.add(command);
                    handler.post(CapsuleWarm::drain);
                }
            } catch (Throwable ignored) { }
            // stdin closed: the daemon is gone, so this process must not outlive it.
            handler.post(CapsuleWarm::shutdown);
        }, "localledger-warm-stdin");
        reader.setDaemon(true);
        reader.start();
    }

    private static void drain() {
        if (done || busy) return;
        String command;
        while (!done && (command = COMMANDS.poll()) != null) show(command);
    }

    private static final Runnable IDLE_CHECK = new Runnable() {
        public void run() {
            if (done) return;
            if (!busy && SystemClock.elapsedRealtime() - lastActive > IDLE_TIMEOUT_MILLIS) {
                shutdown();
                return;
            }
            handler.postDelayed(this, 30000L);
        }
    };

    /** One "SHOW <mode> <icon> <cents> <result> <merchant token> <kind>" line, all whitelisted. */
    private static void show(String command) {
        if (done || busy) return;
        String[] parts = command.split(" ");
        if (parts.length != 7 || !"SHOW".equals(parts[0])) return;
        String mode = parts[1];
        String icon = parts[2];
        String centsText = parts[3];
        String resultPath = parts[4];
        String merchant = parts[5];
        String kind = parts[6];
        // Same whitelist as the cold renderer: nothing else can ever reach the layer.
        if (!CapsuleNotice.valid(mode) || !icon.matches("[AWN]") || !centsText.matches("\\d{1,10}")
                || !merchant.matches("[A-Za-z0-9_-]{0,120}") || !kind.matches("[PT]")
                || !resultPath.matches("/data/adb/localledger/capsule-[a-f0-9-]{36}\\.result")) {
            return;
        }
        busy = true;
        try {
            cycle(mode, icon, Long.parseLong(centsText), resultPath, merchant, kind);
        } catch (Throwable failure) {
            write(resultPath, "FAILED WARM_CYCLE " + failure.getClass().getSimpleName());
        } finally {
            hide();
            busy = false;
            lastActive = SystemClock.elapsedRealtime();
        }
    }

    private static void cycle(String mode, String icon, long cents, String resultPath,
                              String merchant, String kind) throws Exception {
        if (!gate.allowed()) {
            write(resultPath, "SKIPPED SCREEN_SESSION_BLOCKED");
            return;
        }
        if (display.getRotation() != rotation) {
            write(resultPath, "SKIPPED SCREEN_SESSION_CHANGED");
            shutdown();
            return;
        }
        // rc60: one static capsule label; merchant/kind never reach the compositor.
        final String label = CapsuleNotice.text(mode, icon, cents);

        CountDownLatch submitted = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Consumer<SurfaceControl.Transaction> buffer = transaction -> {
            try (SurfaceControl.Transaction tx = transaction) {
                synchronized (LAYER_LOCK) {
                    if (done || layer == null || !layer.isValid()) return;
                    if (!gate.allowed() || display.getRotation() != rotation) {
                        throw new IllegalStateException("SCREEN_SESSION_CHANGED");
                    }
                    SurfaceControl.Transaction.class.getDeclaredMethod("setLayerStack",
                            SurfaceControl.class, int.class).invoke(tx, layer, stack);
                    tx.setPosition(layer, box[0], box[1]).setLayer(layer, 100000)
                            .setAlpha(layer, 1f).setVisibility(layer, true);
                    tx.addTransactionCommittedListener(Runnable::run, submitted::countDown);
                    tx.apply();
                }
            } catch (Throwable failure) {
                error.set(failure);
                submitted.countDown();
            }
        };
        queue.getClass().getMethod("syncNextTransaction", boolean.class, Consumer.class)
                .invoke(queue, true, buffer);
        // The capsule is fully drawn at t = 0, so payment feedback lands with the vibration.
        Canvas canvas = surface.lockCanvas(null);
        try { CapsulePainter.draw(canvas, box[2], box[3], statusBar, metrics.density, label, icon); }
        finally { surface.unlockCanvasAndPost(canvas); }
        if (!submitted.await(2200L, TimeUnit.MILLISECONDS)) {
            write(resultPath, "FAILED NO_BUFFER_COMMIT");
            return;
        }
        if (error.get() != null) {
            write(resultPath, "FAILED BUFFER_COMMIT_FAILED");
            return;
        }
        write(resultPath, "SHOWN ROOT_SURFACE_BUFFER_COMMITTED");

        // rc60: a static pill — hold the single frame for the dwell, cancel early on a newer
        // request or a screen-session change. Nothing is redrawn, so there is no stutter.
        long startedAt = SystemClock.elapsedRealtime();
        while (!done) {
            long elapsed = SystemClock.elapsedRealtime() - startedAt;
            if (elapsed >= CapsuleLayout.DISPLAY_MILLIS) break;
            if (!gate.allowed() || display.getRotation() != rotation) break;
            // A newer request supersedes this capsule instead of waiting behind it.
            if (!COMMANDS.isEmpty()) break;
            try { Thread.sleep(60L); } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    // ---------------------------------------------------------------- layer lifecycle

    private static void hide() {
        synchronized (LAYER_LOCK) {
            if (layer == null || !layer.isValid()) return;
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                tx.setVisibility(layer, false).apply();
            } catch (Throwable ignored) { }
        }
    }

    private static void shutdown() {
        if (done) return;
        done = true;
        hide();
        synchronized (LAYER_LOCK) {
            if (surface != null) try { surface.release(); } catch (Throwable ignored) { }
            if (queue != null) {
                try { queue.getClass().getMethod("destroy").invoke(queue); }
                catch (Throwable ignored) { }
            }
            if (layer != null) try { layer.release(); } catch (Throwable ignored) { }
        }
        System.exit(0);
    }

    // ---------------------------------------------------------------- helpers

    private static final class Gate {
        private final PowerManager power;
        private final KeyguardManager keyguard;
        private final Method currentUser;

        Gate(Context context) throws Exception {
            power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            currentUser = Class.forName("android.app.ActivityManager").getMethod("getCurrentUser");
            if (power == null || keyguard == null) throw new IllegalStateException("SESSION_SERVICE_MISSING");
        }

        boolean allowed() {
            try {
                return CapsuleLayout.allowed(power.isInteractive(), keyguard.isKeyguardLocked(),
                        (Integer) currentUser.invoke(null));
            } catch (Throwable ignored) { return false; }
        }
    }

    private static void write(String path, String text) {
        if (path == null || text == null) return;
        if (text.length() > 400) text = text.substring(0, 400);
        File temporary = new File(path + ".new");
        try {
            java.io.FileDescriptor fd = android.system.Os.open(temporary.getPath(),
                    android.system.OsConstants.O_WRONLY | android.system.OsConstants.O_CREAT
                            | android.system.OsConstants.O_EXCL
                            | android.system.OsConstants.O_NOFOLLOW, 0600);
            try (FileOutputStream out = new FileOutputStream(fd)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            android.system.Os.rename(temporary.getPath(), path);
        } catch (Throwable ignored) { }
    }

    private static void relaxHiddenApi() {
        try {
            Class<?> vm = Class.forName("dalvik.system.VMRuntime");
            Object runtime = vm.getMethod("getRuntime").invoke(null);
            vm.getMethod("setHiddenApiExemptions", String[].class)
                    .invoke(runtime, (Object) new String[]{"L"});
        } catch (Throwable ignored) { }
    }
}
