package org.localledger.module;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Finite error vocabulary only: never exception messages, class names or stack traces. */
public final class DiagnosticCodes {
    private DiagnosticCodes() { }
    public static String category(Throwable t) {
        if (t == null) return "NONE";
        if (t instanceof LedgerInitException) return "INIT_" + ((LedgerInitException) t).step;
        String name = t.getClass().getName();
        if (name.equals("android.content.res.Resources$NotFoundException")) return "RESOURCES_NOT_FOUND";
        if (name.equals("android.os.ServiceManager$ServiceNotFoundException")) return "SERVICE_NOT_FOUND";
        if (name.equals("android.os.DeadObjectException")) return "DEAD_OBJECT";
        if (name.equals("android.os.RemoteException")) return "REMOTE_EXCEPTION";
        if (name.equals("android.system.ErrnoException")) return "FILE_ERRNO";
        if (name.equals("android.database.sqlite.SQLiteCantOpenDatabaseException")) return "SQL_CANT_OPEN";
        if (name.equals("android.database.sqlite.SQLiteDatabaseCorruptException")) return "SQL_CORRUPT";
        if (name.equals("android.database.sqlite.SQLiteDatabaseLockedException")) return "SQL_LOCKED";
        if (name.startsWith("android.database.sqlite.SQLite")) return "SQL_ERROR";
        if (t instanceof java.lang.reflect.InvocationTargetException) return "REFLECTION_TARGET";
        if (t instanceof ExceptionInInitializerError) return "CLASS_INIT";
        if (t instanceof ClassNotFoundException || t instanceof NoClassDefFoundError) return "CLASS_NOT_FOUND";
        if (t instanceof NoSuchMethodException || t instanceof NoSuchMethodError) return "METHOD_NOT_FOUND";
        if (t instanceof NoSuchFieldException || t instanceof NoSuchFieldError) return "FIELD_NOT_FOUND";
        if (t instanceof IllegalAccessException || t instanceof IllegalAccessError) return "ILLEGAL_ACCESS";
        if (t instanceof SecurityException) return "SECURITY_DENIED";
        if (t instanceof IllegalStateException) return "ILLEGAL_STATE";
        if (t instanceof IllegalArgumentException) return "ILLEGAL_ARGUMENT";
        if (t instanceof NullPointerException) return "NULL_POINTER";
        if (t instanceof OutOfMemoryError) return "OUT_OF_MEMORY";
        if (t instanceof LinkageError) return "LINKAGE_ERROR";
        if (t instanceof java.io.IOException) return "IO_ERROR";
        if (t instanceof java.util.concurrent.TimeoutException) return "TIMEOUT";
        return "UNKNOWN_FAILURE";
    }
    /**
     * Locates a failure without leaking data: simple class name, method and line only.
     * Framework frames are what identify a platform-side NPE, and they carry no user content.
     */
    public static java.util.List<String> frames(Throwable t) {
        java.util.List<String> out = new ArrayList<String>();
        if (t == null) return out;
        StackTraceElement[] trace = t.getStackTrace();
        for (StackTraceElement element : trace) {
            if (out.size() >= 4) break;
            String owner = element.getClassName();
            int dot = owner.lastIndexOf('.');
            if (dot >= 0) owner = owner.substring(dot + 1);
            out.add(owner + "." + element.getMethodName() + ":" + element.getLineNumber());
        }
        return out;
    }
    public static List<String> chain(Throwable t) {
        List<String> out = new ArrayList<String>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        while (t != null && out.size() < 4 && seen.add(t)) {
            out.add(category(t));
            try { t = t.getCause(); } catch (Throwable ignored) { break; }
        }
        return out;
    }
    public static String leaf(Throwable t) {
        List<String> chain = chain(t);
        return chain.isEmpty() ? "NONE" : chain.get(chain.size() - 1);
    }
}
