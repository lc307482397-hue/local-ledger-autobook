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

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * rc60: the classic rc50 status-bar capsule is back. An isolated Root SurfaceControl/BLAST
 * layer (no ViewRootImpl, no WindowManager session, no APK) draws ONE static frame — a 26dp dark
 * pill below the status bar with the channel badge and "已消费/微信支付 X 元" — and holds it for
 * 3.5s. There is no frame loop, so there is nothing to stutter. The warm standby renderer (rc59)
 * still paints the first buffer ahead of the vibration. Inputs are whitelisted argv tokens only.
 */
public final class CapsuleMain {
    private static volatile String phase = "START";
    private static String resultPath;
    private static final Object LAYER_LOCK = new Object();
    private static SurfaceControl layer;
    private static Surface surface;
    private static Object queue;
    private static volatile boolean done;
    private static final AtomicBoolean verdictWritten = new AtomicBoolean();

    public static void main(String[] args) {
        // mode, channel, cents, result path, merchant token, kind. Everything the layer draws
        // is whitelisted or bounded here; arbitrary text can never reach the compositor.
        if (args.length != 6 || !CapsuleNotice.valid(args[0]) || !args[1].matches("[AWN]")
                || !args[2].matches("\\d{1,10}") || !args[4].matches("[A-Za-z0-9_-]{0,120}")
                || !args[5].matches("[PT]") || !args[3].matches(
                "/data/adb/localledger/capsule-[a-f0-9-]{36}\\.result")) {
            System.exit(2); return;
        }
        final long cents = Long.parseLong(args[2]);
        // rc60: whitelisted label only. Merchant/kind are deliberately not drawn on the pill.
        final String label = CapsuleNotice.text(args[0], args[1], cents);
        final String icon = args[1];
        resultPath = args[3];
        Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> fail(failure));
        Thread watchdog = new Thread(() -> {
            try { Thread.sleep(14000L); } catch (InterruptedException ignored) { return; }
            // No logging, locks, fsync, cleanup or shutdown hooks on the hard-stop path.
            // Killing this process releases its compositor handles even if Binder is stuck.
            android.os.Process.killProcess(android.os.Process.myPid());
            Runtime.getRuntime().halt(1);
        }, "localledger-layer-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            phase = "UID_CHECK";
            if (android.os.Process.myUid() != 0) throw new SecurityException("ROOT_REQUIRED");
            relaxHiddenApi();
            if (Looper.myLooper() == null) Looper.prepareMainLooper();
            phase = "FONT_INIT";
            HeadlessFonts.initialize();
            phase = "SYSTEM_CONTEXT";
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("systemMain").invoke(null);
            Context context = (Context) at.getMethod("getSystemContext").invoke(thread);
            if (context == null) throw new IllegalStateException("NO_SYSTEM_CONTEXT");
            SafeFiles.directory();
            // Root can still be restricted by a ROM/SELinux; do not silently grant permission.
            phase = "SURFACE_PERMISSION";
            if (context.checkCallingOrSelfPermission("android.permission.ACCESS_SURFACE_FLINGER")
                    != PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("SURFACE_PERMISSION_DENIED");
            }
            phase = "SESSION_GATE";
            Gate gate = new Gate(context);
            if (!gate.allowed()) {
                write("SKIPPED SCREEN_SESSION_BLOCKED");
                System.exit(0); return;
            }
            phase = "DISPLAY_METRICS";
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            Display display = dm == null ? null : dm.getDisplay(DEFAULT_DISPLAY);
            if (display == null) throw new IllegalStateException("NO_DEFAULT_DISPLAY");
            DisplayMetrics metrics = new DisplayMetrics();
            display.getRealMetrics(metrics);
            int rotation = display.getRotation();
            int statusId = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
            int statusBar = statusId == 0 ? 0 : context.getResources().getDimensionPixelSize(statusId);
            // The layer stays full-screen so the capsule can sit below the status bar; the pill
            // itself is painted into the top strip by CapsulePainter.
            int[] box = CapsuleLayout.bounds(metrics.widthPixels, metrics.heightPixels, metrics.density);
            int stack = (Integer) Display.class.getDeclaredMethod("getLayerStack").invoke(display);
            phase = "SURFACE_CREATE";
            layer = new SurfaceControl.Builder().setName("LocalLedgerCapsule")
                    .setBufferSize(box[2], box[3]).setFormat(PixelFormat.TRANSLUCENT)
                    .setOpaque(false).setHidden(true).build();
            if (!layer.isValid()) throw new IllegalStateException("INVALID_SURFACE_CONTROL");
            phase = "BLAST_CREATE";
            Class<?> blast = Class.forName("android.graphics.BLASTBufferQueue");
            queue = blast.getConstructor(String.class, boolean.class)
                    .newInstance("LocalLedgerCapsule", false);
            blast.getMethod("update", SurfaceControl.class, int.class, int.class, int.class)
                    .invoke(queue, layer, box[2], box[3], PixelFormat.TRANSLUCENT);
            surface = (Surface) blast.getMethod("createSurface").invoke(queue);
            if (surface == null || !surface.isValid()) throw new IllegalStateException("INVALID_SURFACE");
            CountDownLatch submitted = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            phase = "BUFFER_CALLBACK";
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
                        // Wait for the buffer+geometry transaction to be accepted, not merely drawn.
                        tx.addTransactionCommittedListener(Runnable::run, submitted::countDown);
                        tx.apply();
                    }
                } catch (Throwable failure) {
                    error.set(failure); submitted.countDown();
                }
            };
            blast.getMethod("syncNextTransaction", boolean.class, Consumer.class)
                    .invoke(queue, true, buffer);
            phase = "DRAW_BUFFER";
            // One static capsule frame. Raw transaction fields never enter this process or buffer.
            Canvas canvas = surface.lockCanvas(null);
            try { CapsulePainter.draw(canvas, box[2], box[3], statusBar, metrics.density, label, icon); }
            finally { surface.unlockCanvasAndPost(canvas); }
            phase = "SURFACE_COMMIT";
            if (!submitted.await(2200L, TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("NO_BUFFER_COMMIT");
            }
            if (error.get() != null) throw new IllegalStateException("BUFFER_COMMIT_FAILED", error.get());
            // Arm before post-commit Binder checks and result I/O: neither may extend the dwell.
            final long startedAt = SystemClock.elapsedRealtime();
            final long expiry = startedAt + CapsuleLayout.DISPLAY_MILLIS;
            Thread dwellTimer = new Thread(() -> {
                long remaining;
                while ((remaining = expiry - SystemClock.elapsedRealtime()) > 0L) {
                    try { Thread.sleep(remaining); } catch (InterruptedException ignored) { }
                }
                android.os.Process.killProcess(android.os.Process.myPid());
                Runtime.getRuntime().halt(0);
            }, "localledger-capsule-dwell");
            dwellTimer.setDaemon(true);
            dwellTimer.start();
            if (!gate.allowed() || display.getRotation() != rotation) {
                cleanup();
                write("SKIPPED SCREEN_SESSION_CHANGED");
                System.exit(0); return;
            }
            write("SHOWN ROOT_SURFACE_BUFFER_COMMITTED");
            phase = "DWELL";
            // rc60: the pill is a single static frame. We only keep the process alive for its
            // dwell and cancel early if the screen locks/rotates — no redraw, no frame pacing.
            Handler handler = new Handler(Looper.myLooper());
            handler.post(new Runnable() {
                public void run() {
                    try {
                        long elapsed = SystemClock.elapsedRealtime() - startedAt;
                        if (elapsed >= CapsuleLayout.DISPLAY_MILLIS || !gate.allowed()
                                || display.getRotation() != rotation) {
                            cleanup(); System.exit(0); return;
                        }
                        handler.postDelayed(this, 150L);
                    } catch (Throwable failure) { fail(failure); }
                }
            });
            Looper.loop();
        } catch (Throwable failure) { fail(failure); }
    }

    private static final int DEFAULT_DISPLAY = Display.DEFAULT_DISPLAY;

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

    private static void cleanup() {
        synchronized (LAYER_LOCK) {
            if (done) return;
            done = true;
            if (layer != null && layer.isValid()) {
                try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                    tx.setVisibility(layer, false).reparent(layer, null).apply();
                } catch (Throwable ignored) { }
            }
            if (surface != null) try { surface.release(); } catch (Throwable ignored) { }
            if (queue != null) {
                try { queue.getClass().getMethod("destroy").invoke(queue); }
                catch (Throwable ignored) { }
            }
            if (layer != null) try { layer.release(); } catch (Throwable ignored) { }
        }
    }

    private static void fail(Throwable failure) {
        while (failure.getCause() != null) failure = failure.getCause();
        // Error messages can embed arguments. Keep only known-safe framework code locations.
        StringBuilder frames = new StringBuilder();
        int count = 0;
        for (StackTraceElement frame : failure.getStackTrace()) {
            String name = frame.getClassName();
            if (!(name.startsWith("android.") || name.startsWith("com.android."))) continue;
            if (count++ >= 2) break;
            frames.append(' ').append(name).append('.').append(frame.getMethodName());
        }
        String message = failure.getMessage();
        String code = message != null && message.matches("[A-Z][A-Z0-9_]{0,47}") ? " " + message : "";
        write("FAILED " + phase + " " + failure.getClass().getSimpleName() + code + frames);
        cleanup();
        System.exit(1);
    }

    private static void write(String text) {
        // Report the first terminal outcome only. The consumer deletes this one-shot file.
        if (resultPath == null || !verdictWritten.compareAndSet(false, true)) return;
        if (text.length() > 400) text = text.substring(0, 400);
        File temporary = new File(resultPath + ".new");
        try {
            java.io.FileDescriptor fd = android.system.Os.open(temporary.getPath(),
                    android.system.OsConstants.O_WRONLY | android.system.OsConstants.O_CREAT
                            | android.system.OsConstants.O_EXCL
                            | android.system.OsConstants.O_NOFOLLOW, 0600);
            try (FileOutputStream out = new FileOutputStream(fd)) {
                out.write(text.getBytes(StandardCharsets.UTF_8)); out.getFD().sync();
            }
            android.system.Os.rename(temporary.getPath(), resultPath);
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
