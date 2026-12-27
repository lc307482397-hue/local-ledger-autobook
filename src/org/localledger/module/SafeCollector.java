package org.localledger.module;

import java.util.ArrayList;
import java.util.List;

/** Bounded read-only tree collector. Sensitive/visible-input surfaces fail closed. */
public final class SafeCollector {
    public interface Node {
        boolean sensitive(); boolean password(); boolean visible(); boolean editable();
        String owner(); String text(); String description();
        int children(); Node child(int index); void close();
    }
    public static final class Snapshot {
        public final List<String> lines = new ArrayList<String>();
        public int nodes, visible, textNodes, descriptions, chars;
        public boolean sensitive, password, input, foreign, limited;
        /**
         * Visible editable nodes are skipped together with their subtree: their content is
         * never read. A search box or a remark field on an otherwise readable success page
         * must not reject the whole page, otherwise nearly every real payment page is lost.
         * Password / sensitive / foreign / truncated surfaces still fail closed.
         */
        public boolean safe() { return !sensitive && !password && !foreign && !limited; }
        public String stage() {
            if (password) return "PASSWORD_BLOCKED";
            if (sensitive) return "SENSITIVE_BLOCKED";
            if (foreign) return "FOREIGN_BLOCKED";
            if (limited) return "LIMIT_REACHED";
            if (lines.isEmpty()) return input ? "INPUT_ONLY" : "NO_TEXT";
            return "TEXT_AVAILABLE";
        }
        private void clear() { lines.clear(); chars = 0; }
    }
    private SafeCollector() { }
    public static Snapshot collect(Node root, String pkg) {
        if (pkg == null || (!"com.tencent.mm".equals(pkg) && !"com.eg.android.AlipayGphone".equals(pkg)))
            throw new IllegalArgumentException("PACKAGE_NOT_ALLOWED");
        Snapshot out = new Snapshot();
        visit(root, pkg, out, 0);
        if (!out.safe()) out.clear();
        return out;
    }
    private static void visit(Node n, String pkg, Snapshot s, int depth) {
        if (n == null || !s.safe()) return;
        if (depth > 40 || s.nodes >= 600) { s.limited = true; return; }
        s.nodes++;
        // Never call text/description/child on a sensitive, password or editable node.
        if (n.sensitive()) { if (n.visible()) s.sensitive = true; return; }
        if (n.password()) { if (n.visible()) s.password = true; return; }
        if (n.editable()) { if (n.visible()) s.input = true; return; }
        String owner = n.owner();
        if (owner != null && !owner.isEmpty() && !pkg.equals(owner)) { s.foreign = true; return; }
        if (n.visible()) {
            s.visible++;
            String v = n.text();
            if (v == null || v.trim().isEmpty()) {
                v = n.description();
                if (v != null && !v.trim().isEmpty()) s.descriptions++;
            } else s.textNodes++;
            append(v, s);
        }
        int count = n.children();
        if (count < 0 || count > 120) { s.limited = true; return; }
        for (int i = 0; i < count && s.safe(); i++) {
            if (s.nodes >= 600) { s.limited = true; return; }
            Node child = n.child(i);
            if (child == null) continue;
            try { visit(child, pkg, s, depth + 1); } finally { child.close(); }
        }
    }
    private static void append(String v, Snapshot s) {
        if (v == null || v.trim().isEmpty()) return;
        if (v.length() > 4096) { s.limited = true; return; }
        for (String raw : v.split("[\\r\\n]+")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.length() > 512 || s.lines.size() >= 256 || s.chars + line.length() > 32768) {
                s.limited = true; return;
            }
            s.lines.add(line); s.chars += line.length();
        }
    }
}
