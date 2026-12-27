package org.localledger.module;

import java.lang.reflect.InvocationTargetException;

public final class DiagnosticCodesTest {
    private static int assertions;
    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        Throwable privateMessage = new IllegalStateException("merchant=private; amount=123.45");
        Throwable wrapped = new InvocationTargetException(privateMessage, "raw framework message");
        check("REFLECTION_TARGET".equals(DiagnosticCodes.category(wrapped)), "wrapper category");
        check(DiagnosticCodes.chain(wrapped).size() == 2, "bounded cause chain");
        check("ILLEGAL_STATE".equals(DiagnosticCodes.leaf(wrapped)), "leaf category");
        check(!DiagnosticCodes.chain(wrapped).toString().contains("private"), "no exception messages");
        check(DiagnosticCodes.chain(null).isEmpty(), "null chain");
        System.out.println("DiagnosticCodes assertions: " + assertions);
    }
}
