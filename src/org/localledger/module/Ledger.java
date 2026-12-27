package org.localledger.module;

import org.localledger.autobook.PaymentParser;

/**
 * Storage contract with two interchangeable backends.
 *
 * <p>SQLite is preferred, but it depends on framework internals that are not guaranteed inside
 * an {@code app_process} root daemon. {@link FileLedgerStore} is a dependency-free JSONL backend
 * used automatically when SQLite cannot be initialized, so a broken platform surface degrades
 * into a working ledger instead of a dead module.
 */
public interface Ledger extends AutoCloseable {
    /** "sqlite" or "file". */
    String backend();

    String meta(String key) throws Exception;

    void clearSession() throws Exception;

    int add(String pkg, PaymentParser.Result r, String pageKey, String fingerprint, long timestamp)
            throws Exception;

    /** JSON text: {"ok":true,"entries":[...],"truncated":bool}. */
    String entries() throws Exception;

    /** JSON text: {"ok":true,"csv":"...","count":n}. */
    String export() throws Exception;

    boolean confirm(long id) throws Exception;

    boolean delete(long id) throws Exception;

    @Override
    void close();
}
