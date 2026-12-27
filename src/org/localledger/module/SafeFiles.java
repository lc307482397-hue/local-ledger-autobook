package org.localledger.module;

import android.system.Os;
import android.system.StructStat;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** All persistent data stays in a root-only directory outside the replaceable module. */
public final class SafeFiles {
    public static final String DATA = "/data/adb/localledger";
    private SafeFiles() { }
    public static File directory() throws Exception {
        File dir = new File(DATA);
        if (!dir.getCanonicalPath().equals(DATA) || !dir.isDirectory()) throw new Exception("UNSAFE_DATA_PATH");
        StructStat stat = Os.stat(DATA);
        if (stat.st_uid != 0 || (stat.st_mode & 0077) != 0) throw new Exception("UNSAFE_DATA_MODE");
        return dir;
    }
    public static File child(File dir, String name) throws Exception {
        if (!name.matches("[a-zA-Z0-9_.-]+")) throw new Exception("UNSAFE_NAME");
        File f = new File(dir, name);
        if (!f.getCanonicalPath().equals(f.getAbsolutePath())) throw new Exception("UNSAFE_FILE_PATH");
        // lstat also catches broken links (canonical alone can miss those).
        try {
            StructStat st = Os.lstat(f.getAbsolutePath());
            if ((st.st_mode & 0170000) != 0100000 || st.st_uid != 0 || (st.st_mode & 0077) != 0)
                throw new IllegalStateException("UNSAFE_FILE_MODE");
        } catch (android.system.ErrnoException e) {
            if (e.errno != android.system.OsConstants.ENOENT) throw e;
        }
        return f;
    }
    public static void atomic(File dir, String name, String text) throws Exception {
        File target = child(dir, name), temp = child(dir, name + ".tmp");
        try (FileOutputStream stream = new FileOutputStream(temp)) {
            Os.chmod(temp.getAbsolutePath(), 0600);
            stream.write(text.getBytes(StandardCharsets.UTF_8)); stream.getFD().sync();
        }
        if (!temp.renameTo(target)) throw new Exception("RENAME_FAILED");
    }
}
