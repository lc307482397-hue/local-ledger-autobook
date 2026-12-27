package org.localledger.module;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Initializes the framework defaults in app_process, which never binds an Application. */
final class HeadlessFonts {
    private HeadlessFonts() { }

    static void initialize() throws Exception {
        initialize(Class.forName("android.graphics.Typeface"));
    }

    // Kept Android-independent so the lazy-initialization regression is executable on a JDK.
    static void initialize(Class<?> typeface) throws Exception {
        if (ready(typeface)) return;
        try {
            Method load = typeface.getDeclaredMethod("loadPreinstalledSystemFontMap");
            load.setAccessible(true);
            load.invoke(null);
        } catch (NoSuchMethodException missing) {
            // Framework alternative: null SharedMemory explicitly loads preinstalled fonts.
            Class<?> sharedMemory = Class.forName("android.os.SharedMemory");
            Method load = typeface.getDeclaredMethod("setSystemFontMap", sharedMemory);
            load.setAccessible(true);
            load.invoke(null, new Object[]{null});
        } catch (InvocationTargetException failure) {
            throw new IllegalStateException("FONT_INIT_FAILED", failure.getCause());
        }
        if (!ready(typeface)) throw new IllegalStateException("FONT_DEFAULTS_UNAVAILABLE");
    }

    private static boolean ready(Class<?> typeface) {
        try {
            if (typeface.getField("DEFAULT").get(null) == null
                    || typeface.getField("DEFAULT_BOLD").get(null) == null) return false;
            Method defaults = typeface.getMethod("defaultFromStyle", int.class);
            Method create = typeface.getMethod("create", String.class, int.class);
            return defaults.invoke(null, 0) != null && defaults.invoke(null, 1) != null
                    && create.invoke(null, new Object[]{null, 0}) != null;
        } catch (Exception failure) {
            return false;
        }
    }
}
