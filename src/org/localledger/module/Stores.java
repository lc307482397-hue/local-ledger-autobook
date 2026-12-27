package org.localledger.module;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Picks a usable ledger backend.
 *
 * <p>SQLite is tried first. It is only abandoned for platform-level failures (the surface is
 * missing or throws an internal NPE), never for lock contention, so two live processes cannot
 * silently split into different stores. The choice is remembered in {@code data/backend} so a
 * deterministic platform failure is not re-attempted on every daemon start; deleting that file
 * makes the next start probe SQLite again.
 */
public final class Stores {
    private Stores() { }

    /** Platform-level failures that make SQLite unusable regardless of how we call it. */
    private static boolean environmental(String leaf) {
        return "NULL_POINTER".equals(leaf) || "CLASS_INIT".equals(leaf)
                || "CLASS_NOT_FOUND".equals(leaf) || "METHOD_NOT_FOUND".equals(leaf)
                || "FIELD_NOT_FOUND".equals(leaf) || "LINKAGE_ERROR".equals(leaf);
    }

    private static boolean remembered(File dir) {
        try {
            File marker = new File(dir, "backend");
            if (!marker.isFile() || marker.length() > 32) return false;
            String value = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.US_ASCII).trim();
            return "file".equals(value);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Ledger open(File dir) throws Exception {
        if (remembered(dir)) {
            FileLedgerStore fallback = new FileLedgerStore(dir);
            fallback.noteFallback("REMEMBERED");
            return fallback;
        }
        Throwable failure;
        try {
            return new LedgerStore(dir);
        } catch (Throwable sqliteFailure) {
            failure = sqliteFailure;
        }
        String leaf = DiagnosticCodes.leaf(failure);
        if (!environmental(leaf)) {
            if (failure instanceof Exception) throw (Exception) failure;
            throw new LedgerInitException("SQLITE", failure);
        }
        // Keep a previous database for inspection instead of deleting user data.
        File database = new File(dir, "ledger.db");
        if (database.isFile() && database.length() > 0) {
            File preserved = new File(dir, "ledger.db.preserved");
            if (!preserved.exists()) database.renameTo(preserved);
        }
        for (String name : new String[]{"ledger.db", "ledger.db-journal", "ledger.db-wal", "ledger.db-shm"}) {
            File leftover = new File(dir, name);
            if (leftover.isFile() && leftover.length() == 0) leftover.delete();
        }
        FileLedgerStore fallback = new FileLedgerStore(dir);
        fallback.noteFallback(leaf);
        try {
            SafeFiles.atomic(dir, "backend", "file\n");
        } catch (Throwable ignored) { }
        return fallback;
    }
}
