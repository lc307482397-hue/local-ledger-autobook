package org.localledger.module;

/** RFC 4180 escaping plus spreadsheet formula neutralization. */
public final class Csv {
    private Csv() { }
    public static String money(long cents) {
        if (cents < 0) throw new IllegalArgumentException("NEGATIVE_AMOUNT");
        return String.format(java.util.Locale.ROOT, "%d.%02d", cents / 100, cents % 100);
    }
    public static String cell(String value) {
        String s = value == null ? "" : value;
        String stripped = s.trim();
        if ((!stripped.isEmpty() && "=+-@".indexOf(stripped.charAt(0)) >= 0)
                || s.indexOf('\t') >= 0 || s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0) s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
