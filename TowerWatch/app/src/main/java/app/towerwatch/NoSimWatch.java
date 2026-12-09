package app.towerwatch;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Experimental check for a phone without a working SIM.
 *
 * <p>Without a SIM the phone listens to (camps on) whatever tower it can hear for emergency calls,
 * normally one operator's. This learns which operator that is, by time spent on each, and reports
 * when the phone stays on a different operator's network for {@link #CONFIRM_MS}. Switching between
 * towers of the same operator is normal and ignored.
 *
 * <p>Pure Java with injected times so it can be unit tested.
 */
final class NoSimWatch {
    /** Time on one network before it counts as the learned normal network. */
    static final long LEARN_MS = 10 * 60_000L;
    /** A different network must last this long before it is reported (ignores quick flickers). */
    static final long CONFIRM_MS = 15_000L;
    /** Caps one step so a long pause (e.g. the app was asleep) does not count as camped time. */
    private static final long MAX_STEP_MS = 60_000L;

    enum Event { NONE, ALERT, BACK_TO_NORMAL }

    private final Map<String, Long> timeOn = new HashMap<>();
    private String current;
    private long lastAt = -1;
    private String pending;
    private long pendingSince;
    private String alerted;

    /**
     * Feeds one reading.
     *
     * @param plmn network code the phone is camped on, or empty if none
     * @param now monotonic time in milliseconds
     * @param extraNormal networks the user marked or typed in as normal
     */
    Event update(String plmn, long now, Set<String> extraNormal) {
        if (current != null && lastAt >= 0) {
            long dt = Math.min(Math.max(0, now - lastAt), MAX_STEP_MS);
            timeOn.merge(current, dt, Long::sum);
        }
        current = plmn == null || plmn.isEmpty() ? null : plmn;
        lastAt = now;
        if (current == null) {
            pending = null;
            return Event.NONE;
        }

        Set<String> normal = normal(extraNormal);
        if (normal.isEmpty()) return Event.NONE; // Still learning.

        if (normal.contains(current)) {
            pending = null;
            if (alerted != null) {
                alerted = null;
                return Event.BACK_TO_NORMAL;
            }
            return Event.NONE;
        }
        if (!current.equals(pending)) {
            pending = current;
            pendingSince = now;
        }
        if (now - pendingSince >= CONFIRM_MS && !current.equals(alerted)) {
            alerted = current;
            return Event.ALERT;
        }
        return Event.NONE;
    }

    /** Forgets the in-progress state, e.g. when a working SIM takes over. Keeps what was learned. */
    void clearTransient() {
        current = null;
        lastAt = -1;
        pending = null;
        alerted = null;
    }

    void reset() {
        clearTransient();
        timeOn.clear();
    }

    /** The learned normal network, or null while still learning. */
    String learned() {
        return learned(timeOn);
    }

    Set<String> normal(Set<String> extraNormal) {
        Set<String> s = new LinkedHashSet<>(extraNormal);
        String l = learned();
        if (l != null) s.add(l);
        return s;
    }

    static String learned(Map<String, Long> timeOn) {
        String best = null;
        long bestMs = 0;
        for (Map.Entry<String, Long> e : timeOn.entrySet()) {
            if (e.getValue() > bestMs) {
                best = e.getKey();
                bestMs = e.getValue();
            }
        }
        return bestMs >= LEARN_MS ? best : null;
    }

    /** Milliseconds learned on the most-used network, for showing progress. */
    static long progressMs(Map<String, Long> timeOn) {
        long max = 0;
        for (long v : timeOn.values()) max = Math.max(max, v);
        return max;
    }

    Map<String, Long> snapshot() {
        return Collections.unmodifiableMap(new HashMap<>(timeOn));
    }

    void load(Map<String, Long> saved) {
        timeOn.clear();
        timeOn.putAll(saved);
    }

    /** "50213:600000;50212:30000" -> map. Ignores malformed parts. */
    static Map<String, Long> parse(String text) {
        Map<String, Long> m = new HashMap<>();
        if (text == null || text.isEmpty()) return m;
        for (String part : text.split(";")) {
            String[] kv = part.split(":");
            if (kv.length != 2) continue;
            try {
                long v = Long.parseLong(kv[1]);
                if (kv[0].matches("\\d{5,6}") && v > 0) m.put(kv[0], v);
            } catch (NumberFormatException ignored) {
                // Skip the bad part.
            }
        }
        return m;
    }

    static String format(Map<String, Long> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Long> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        return sb.toString();
    }
}
