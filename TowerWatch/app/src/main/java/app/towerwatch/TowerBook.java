package app.towerwatch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Every tower this phone has used, so a new one can be told apart from the usual ones.
 *
 * <p>Real towers keep the same identity: operator code, area code (LAC for 2G/3G, TAC for 4G/5G)
 * and cell ID. A fake tower shows up as one that was never seen before, typically with an area
 * code the operator does not use nearby, since a new area code makes phones register with it.
 *
 * <p>Pure Java so it can be unit tested; the service saves it with {@link #toLines()}.
 */
final class TowerBook {
    static final int NORMAL = 0;
    /** Raised an unfamiliar-tower alert and the user did not say it was normal. */
    static final int SUSPECT = 1;
    /** The user tapped "This is normal". */
    static final int TRUSTED = 2;

    static final int MAX_TOWERS = 5000;

    static final class Tower {
        final String key;
        long firstSeen;
        long lastSeen;
        int times;
        double lat = Double.NaN;
        double lon = Double.NaN;
        int flag = NORMAL;

        Tower(String key) {
            this.key = key;
        }
    }

    /** What was known about a tower just before this sighting. */
    static final class Sighting {
        final boolean newTower;
        final boolean newArea;
        final boolean newOperator;
        final int flag;
        final int timesBefore;
        /** 2, 3, 4 or 5 (2G to 5G). */
        final int generation;

        Sighting(boolean newTower, boolean newArea, boolean newOperator, int flag, int timesBefore, int generation) {
            this.newTower = newTower;
            this.newArea = newArea;
            this.newOperator = newOperator;
            this.flag = flag;
            this.timesBefore = timesBefore;
            this.generation = generation;
        }
    }

    private final Map<String, Tower> towers = new HashMap<>();
    private final Set<String> areas = new HashSet<>();
    private final Set<String> operators = new HashSet<>();
    private long learnedMs;
    private boolean dirty;

    /** "50212|2|2189": operator, generation (2/3/4/5), area code. */
    static String areaKey(String plmn, int generation, long area) {
        return plmn + "|" + generation + "|" + area;
    }

    /** "50212|2|2189|24871": area key plus cell ID. */
    static String towerKey(String plmn, int generation, long area, long cell) {
        return areaKey(plmn, generation, area) + "|" + cell;
    }

    /** Records that the phone is using this tower now. */
    Sighting observe(String plmn, int generation, long area, long cell, long nowWall, double lat, double lon) {
        String key = towerKey(plmn, generation, area, cell);
        String areaKey = areaKey(plmn, generation, area);
        Tower t = towers.get(key);
        Sighting s = new Sighting(t == null, !areas.contains(areaKey), !operators.contains(plmn),
                t == null ? NORMAL : t.flag, t == null ? 0 : t.times, generation);
        if (t == null) {
            t = new Tower(key);
            t.firstSeen = nowWall;
            t.lat = lat;
            t.lon = lon;
            towers.put(key, t);
            areas.add(areaKey);
            operators.add(plmn);
            if (towers.size() > MAX_TOWERS) pruneOldest();
        }
        t.lastSeen = nowWall;
        t.times++;
        dirty = true;
        return s;
    }

    Tower get(String key) {
        return towers.get(key);
    }

    void setFlag(String key, int flag) {
        Tower t = towers.get(key);
        if (t != null && t.flag != flag) {
            t.flag = flag;
            dirty = true;
        }
    }

    /** Turns every suspicious tower back to normal; returns how many changed. */
    int clearSuspects() {
        int n = 0;
        for (Tower t : towers.values()) {
            if (t.flag == SUSPECT) {
                t.flag = NORMAL;
                n++;
            }
        }
        if (n > 0) dirty = true;
        return n;
    }

    /** Monitoring time spent learning, capped by the caller per step. */
    void addLearned(long ms) {
        if (ms > 0) {
            learnedMs += ms;
            dirty = true;
        }
    }

    long learnedMs() {
        return learnedMs;
    }

    int size() {
        return towers.size();
    }

    boolean isDirty() {
        return dirty;
    }

    void markSaved() {
        dirty = false;
    }

    void clear() {
        towers.clear();
        areas.clear();
        operators.clear();
        learnedMs = 0;
        dirty = true;
    }

    /** Area codes seen per operator, e.g. {"50212" -> [2018, 2020, 2189]}. */
    Map<String, Set<Long>> areasByOperator() {
        Map<String, Set<Long>> m = new TreeMap<>();
        for (String a : areas) {
            String[] p = a.split("\\|");
            m.computeIfAbsent(p[0], k -> new TreeSet<>()).add(Long.parseLong(p[2]));
        }
        return m;
    }

    private void pruneOldest() {
        List<Tower> all = new ArrayList<>(towers.values());
        Collections.sort(all, (a, b) -> Long.compare(a.lastSeen, b.lastSeen));
        for (int i = 0; i < all.size() - MAX_TOWERS; i++) {
            if (all.get(i).flag == NORMAL) towers.remove(all.get(i).key);
        }
        rebuildIndexes();
    }

    private void rebuildIndexes() {
        areas.clear();
        operators.clear();
        for (String key : towers.keySet()) {
            String[] p = key.split("\\|");
            areas.add(p[0] + "|" + p[1] + "|" + p[2]);
            operators.add(p[0]);
        }
    }

    // ---- Saving -------------------------------------------------------------------------------

    List<String> toLines() {
        List<String> lines = new ArrayList<>();
        lines.add("#learned\t" + learnedMs);
        for (Tower t : towers.values()) {
            lines.add(t.key + "\t" + t.firstSeen + "\t" + t.lastSeen + "\t" + t.times + "\t"
                    + (Double.isNaN(t.lat) ? "" : t.lat) + "\t" + (Double.isNaN(t.lon) ? "" : t.lon) + "\t" + t.flag);
        }
        return lines;
    }

    static TowerBook fromLines(List<String> lines) {
        TowerBook b = new TowerBook();
        for (String line : lines) {
            String[] f = line.split("\t", -1);
            try {
                if (f.length == 2 && f[0].equals("#learned")) {
                    b.learnedMs = Long.parseLong(f[1]);
                } else if (f.length == 7 && f[0].matches("\\d{5,6}\\|[2-5]\\|\\d+\\|\\d+")) {
                    Tower t = new Tower(f[0]);
                    t.firstSeen = Long.parseLong(f[1]);
                    t.lastSeen = Long.parseLong(f[2]);
                    t.times = Integer.parseInt(f[3]);
                    t.lat = f[4].isEmpty() ? Double.NaN : Double.parseDouble(f[4]);
                    t.lon = f[5].isEmpty() ? Double.NaN : Double.parseDouble(f[5]);
                    t.flag = Integer.parseInt(f[6]);
                    b.towers.put(t.key, t);
                }
            } catch (NumberFormatException ignored) {
                // Skip a damaged line.
            }
        }
        b.rebuildIndexes();
        return b;
    }
}
