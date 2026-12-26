package nxy.io.port2port;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Copies a file the user chose into Download/port2port, where the connected computer can take it. */
final class PickedFiles {
    private PickedFiles() {}

    static boolean copy(Context c, Uri u) {
        File part = null;
        try {
            File dir = HostPrefs.storage(c).inbox();
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            String name = cleanName(name(c, u));
            part = File.createTempFile("copy", ".part", dir);
            try (InputStream in = c.getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(part)) {
                if (in == null) throw new java.io.IOException("no data");
                byte[] b = new byte[64 * 1024];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            }
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
            for (int i = 1; i < 1000; i++) {
                File to = new File(dir, i == 1 ? name : base + " (" + i + ")" + ext);
                if (!to.exists() && part.renameTo(to)) {
                    android.media.MediaScannerConnection.scanFile(c, new String[]{to.getPath()}, null, null);
                    return true;
                }
            }
        } catch (Exception e) {
            HostService.diag(c, "copy: " + e);
        }
        if (part != null) part.delete();
        return false;
    }

    private static String name(Context c, Uri u) {
        try (Cursor q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        }
        return "file";
    }

    /** The name comes from another app: never a path. */
    static String cleanName(String n) {
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.length() > 120) {
            int dot = n.lastIndexOf('.');
            String ext = dot > n.length() - 12 && dot > 0 ? n.substring(dot) : "";
            n = n.substring(0, 120 - ext.length()) + ext;
        }
        return n.isEmpty() ? "file" : n;
    }
}
