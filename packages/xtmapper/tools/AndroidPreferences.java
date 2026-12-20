package org.waydroid.helper;

import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * app_process has no Application context. Use Android's own SharedPreferences
 * XML codec, without opening a second live preferences cache. A speculative
 * read must never rename a .bak file under the running app.
 */
final class AndroidPreferences {
    private final File file;
    private final File backup;
    final Map<String, Object> values;
    private File staged;
    private File original;
    private boolean published;

    AndroidPreferences(File directory, String name) throws Exception {
        file = new File(directory, name + ".xml");
        backup = new File(directory, name + ".xml.bak");
        File source = backup.exists() ? backup : file;
        values = source.exists() ? read(source) : new HashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(File source) throws Exception {
        try (InputStream stream = new FileInputStream(source)) {
            return (Map<String, Object>) Class.forName("com.android.internal.util.XmlUtils")
                    .getMethod("readMapXml", InputStream.class).invoke(null, stream);
        }
    }

    private void stage() throws Exception {
        File dir = file.getParentFile();
        if (!dir.isDirectory() && !dir.mkdir()) throw new IOException("Missing preferences directory");
        staged = File.createTempFile("wdh-", ".tmp", dir);
        Os.chmod(staged.getPath(), 0600);
        try (FileOutputStream stream = new FileOutputStream(staged)) {
            Class.forName("com.android.internal.util.XmlUtils")
                    .getMethod("writeMapXml", Map.class, OutputStream.class).invoke(null, values, stream);
            stream.getFD().sync();
        }
    }

    private void publish() throws ErrnoException {
        if (backup.exists()) {
            original = backup;
        } else if (file.exists()) {
            Os.rename(file.getPath(), backup.getPath());
            original = backup;
        }
        Os.rename(staged.getPath(), file.getPath());
        published = true;
    }

    private void finish() throws ErrnoException {
        if (original != null) {
            // Reuse the now-vacant temporary name. Keep the old data until
            // every .bak has been retired, so even this step can roll back.
            Os.rename(original.getPath(), staged.getPath());
            original = staged;
        }
    }

    private void rollback() throws ErrnoException {
        if (original != null) {
            Os.rename(original.getPath(), file.getPath());
        } else if (published) {
            Os.remove(file.getPath());
        }
    }

    static void commit(AndroidPreferences... files) throws Exception {
        // The caller has stopped the app. Write and fsync every new XML before
        // changing any live file. Publish referenced data before its bindings.
        try {
            for (AndroidPreferences prefs : files) prefs.stage();
            for (AndroidPreferences prefs : files) prefs.publish();
            for (AndroidPreferences prefs : files) prefs.finish();
        } catch (Exception failure) {
            for (int i = files.length - 1; i >= 0; --i) {
                try {
                    files[i].rollback();
                } catch (ErrnoException error) {
                    files[i].staged = null; // retain the old data if recovery itself fails
                    failure.addSuppressed(error);
                }
            }
            throw failure;
        } finally {
            for (AndroidPreferences prefs : files) {
                if (prefs.staged != null && prefs.staged.exists() && !prefs.staged.delete())
                    Log.w("wdh-xtprofiles", "Unable to remove temporary preferences");
            }
        }
    }
}
