package org.localledger.module;

/**
 * Names the exact initialization step that failed. Only the step label is exposed through
 * diagnostics; the underlying cause is kept for the finite {@link DiagnosticCodes} chain.
 */
public final class LedgerInitException extends Exception {
    private static final long serialVersionUID = 1L;
    public final String step;

    public LedgerInitException(String step, Throwable cause) {
        super(step, cause);
        this.step = step;
    }
}
