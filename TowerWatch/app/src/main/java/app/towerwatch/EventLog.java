package app.towerwatch;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Append-only event log kept in the app's private storage. */
final class EventLog {
    private EventLog() {}

    private static final String FILE = "events.log";
    private static final long MAX_BYTES = 512 * 1024;
    private static final int KEEP_LINES = 2000;

    static synchronized void add(Context c, String level, String message) {
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        String line = ts + "  " + level + "  " + message.replace('\n', ' ');
        if (Prefs.archiveOn(c)) {
            if (!Prefs.archiveSeeded(c)) {
                // First time the archive is used: copy what the log already holds, then carry on.
                Prefs.setArchiveSeeded(c);
                List<String> old = read(c);
                if (!old.isEmpty()) Archive.write(c, old);
            }
            Archive.add(c, line);
        }
        File f = file(c);
        try (FileWriter w = new FileWriter(f, true)) {
            w.write(line);
            w.write('\n');
        } catch (IOException ignored) {
            // Nothing useful to do; the log is best-effort.
        }
        if (f.length() > MAX_BYTES) trim(c);
        MainActivity.notifyChanged();
    }

    static synchronized List<String> read(Context c) {
        List<String> lines = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return lines;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String l;
            while ((l = r.readLine()) != null) lines.add(l);
        } catch (IOException ignored) {
            // Return what was read.
        }
        return lines;
    }

    static synchronized void clear(Context c) {
        //noinspection ResultOfMethodCallIgnored
        file(c).delete();
        MainActivity.notifyChanged();
    }

    private static void trim(Context c) {
        List<String> lines = read(c);
        List<String> keep = lines.subList(Math.max(0, lines.size() - KEEP_LINES), lines.size());
        try (FileWriter w = new FileWriter(file(c), false)) {
            for (String l : keep) {
                w.write(l);
                w.write('\n');
            }
        } catch (IOException ignored) {
            // Best-effort.
        }
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }
}
