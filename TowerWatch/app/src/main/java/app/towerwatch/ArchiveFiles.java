package app.towerwatch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Which archive file a log line belongs in. Pure Java so it can be unit tested. */
final class ArchiveFiles {
    private ArchiveFiles() {}

    /** Folder under the phone's shared storage. */
    static final String FOLDER = "Documents/TowerWatch/";
    static final String ALERTS = "alerts.txt";

    /** "2026-12-10 08:24:54  ALERT  ..." -> "towerwatch-2026-12.txt"; null if the line has no date. */
    static String monthFile(String line) {
        if (line == null || line.length() < 10) return null;
        for (int i = 0; i < 10; i++) {
            char ch = line.charAt(i);
            boolean ok = (i == 4 || i == 7) ? ch == '-' : ch >= '0' && ch <= '9';
            if (!ok) return null;
        }
        return "towerwatch-" + line.substring(0, 7) + ".txt";
    }

    /** ALERT and WARN lines also go to alerts.txt. */
    static boolean isAlert(String line) {
        return line != null && (line.contains("  ALERT  ") || line.contains("  WARN  "));
    }

    /**
     * Groups lines by the files they belong in, keeping their order. A line without a date goes with the
     * line before it; one at the very start is dropped.
     */
    static Map<String, List<String>> group(List<String> lines) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        String month = null;
        for (String l : lines) {
            String m = monthFile(l);
            if (m != null) month = m;
            if (month == null) continue;
            out.computeIfAbsent(month, k -> new ArrayList<>()).add(l);
            if (isAlert(l)) out.computeIfAbsent(ALERTS, k -> new ArrayList<>()).add(l);
        }
        return out;
    }
}
