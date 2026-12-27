package org.localledger.module;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;

/** Small, testable transport primitives; files never contain the payment text. */
final class CapsuleProtocol {
    private CapsuleProtocol() { }

    static boolean terminal(String text) {
        return text != null && text.length() <= 400
                && (text.startsWith("SHOWN ") || text.startsWith("FAILED ")
                    || text.startsWith("SKIPPED "))
                && text.indexOf('\n') < 0 && text.indexOf('\r') < 0;
    }

    static boolean samePayload(File first, File second) throws Exception {
        return first.isFile() && second.isFile() && first.length() == second.length()
                && MessageDigest.isEqual(digest(first), digest(second));
    }

    private static byte[] digest(File file) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (count == 0) throw new IOException("EMPTY_READ");
                hash.update(buffer, 0, count);
            }
        }
        return hash.digest();
    }
}
