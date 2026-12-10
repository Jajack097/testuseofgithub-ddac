package app.towerwatch;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keepsake copy of the log in the phone's shared Documents/TowerWatch folder: one file per month plus
 * alerts.txt. Unlike events.log it is never trimmed, and it stays if the app is uninstalled.
 * Written on a background thread, in order.
 */
final class Archive {
    private Archive() {}

    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Files this install created, by name. Only touched on the io thread. */
    private static final Map<String, Uri> uris = new HashMap<>();

    /** For the screen: the file last written, when, or the last error. */
    static volatile String lastFile = "";
    static volatile String lastSaved = "";
    static volatile String lastError = "";

    /** Appends one log line (to its month file, and to alerts.txt if it is an alert). */
    static void add(Context c, String line) {
        write(c, Collections.singletonList(line));
    }

    /** Appends many lines, e.g. the existing log the first time the archive is used. */
    static void write(Context c, List<String> lines) {
        Context app = c.getApplicationContext();
        io.execute(() -> {
            for (Map.Entry<String, List<String>> e : ArchiveFiles.group(lines).entrySet()) {
                append(app, e.getKey(), e.getValue());
            }
            MainActivity.notifyChanged();
        });
    }

    private static void append(Context c, String name, List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        ContentResolver cr = c.getContentResolver();
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Uri uri = uriFor(cr, name);
                try (OutputStream os = cr.openOutputStream(uri, "wa")) {
                    if (os == null) throw new IOException("could not open " + name);
                    os.write(bytes);
                }
                if (!ArchiveFiles.ALERTS.equals(name)) lastFile = name;
                lastSaved = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                lastError = "";
                return;
            } catch (IOException | RuntimeException e) {
                // The file may have been deleted in the Files app; look it up again once.
                uris.remove(name);
                lastError = name + ": " + e.getMessage();
            }
        }
    }

    /** Finds this install's file in Documents/TowerWatch, creating it if needed. */
    private static Uri uriFor(ContentResolver cr, String name) throws IOException {
        Uri cached = uris.get(name);
        if (cached != null) return cached;
        Uri collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String where = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                + MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        try (Cursor cur = cr.query(collection, new String[] {MediaStore.MediaColumns._ID}, where,
                new String[] {ArchiveFiles.FOLDER, name}, null)) {
            if (cur != null && cur.moveToFirst()) {
                Uri uri = Uri.withAppendedPath(collection, String.valueOf(cur.getLong(0)));
                uris.put(name, uri);
                return uri;
            }
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, ArchiveFiles.FOLDER);
        Uri uri = cr.insert(collection, v);
        if (uri == null) throw new IOException("could not create " + name);
        uris.put(name, uri);
        return uri;
    }

    /** One line for the screen. */
    static String status(Context c) {
        if (!Prefs.archiveOn(c)) return "Archive is off.";
        StringBuilder sb = new StringBuilder("Saving to " + ArchiveFiles.FOLDER);
        if (!lastFile.isEmpty()) sb.append("\nLast saved ").append(lastSaved).append(" to ").append(lastFile);
        if (!lastError.isEmpty()) sb.append("\nProblem: ").append(lastError);
        return sb.toString();
    }
}
