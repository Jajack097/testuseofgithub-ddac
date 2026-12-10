package app.towerwatch;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Decides when an unfamiliar tower deserves an alert.
 *
 * <ul>
 *   <li><b>ALERT</b>: the phone has been still for {@link #STILL_MS} (in a shop, at home) and then
 *       switches to a <b>2G</b> tower it has never used, in an area code (or operator) it has never
 *       seen. SMS blasters are 2G, and use a new area code so phones register with them. Also when
 *       a tower that raised an alert before (and was not marked normal) comes back.
 *   <li><b>NOTE</b> (log only): a never-used tower in a known area code while still, or a
 *       never-used 4G/5G tower in a new area code (field logs showed those are usually real).
 *   <li>While moving, new towers are normal and only get learned.
 * </ul>
 *
 * A tower must stay in use for {@link #CONFIRM_MS} before it is judged, and nothing is judged
 * until the book has learned for {@link #WARMUP_MS}.
 */
final class UnfamiliarRule {
    static final long CONFIRM_MS = 15_000L;
    static final long STILL_MS = 5 * 60_000L;
    /**
     * A full day, so home and the daily routine are learned first. One night was not enough: the
     * phone stayed on one tower family all night and used others in the morning.
     */
    static final long WARMUP_MS = 24 * 60 * 60_000L;
    /** Remembers how new a tower was when first seen, so a brief flicker away does not hide it. */
    private static final long NOVELTY_MEMORY_MS = 30 * 60_000L;

    enum Event { NONE, ALERT, NOTE }

    private static final class First {
        final TowerBook.Sighting sighting;
        final long stillMs;
        final long at;

        First(TowerBook.Sighting sighting, long stillMs, long at) {
            this.sighting = sighting;
            this.stillMs = stillMs;
            this.at = at;
        }
    }

    private final Map<String, First> recent = new HashMap<>();
    private String pendingKey;
    private long pendingSince;
    private boolean decided;

    /**
     * @param key tower key, or null when there is no usable tower
     * @param sighting what the book knew before this reading
     * @param stillMs how long the phone has been still, -1 if unknown
     * @param learnedMs how long the book has been learning
     * @param now monotonic time in milliseconds
     */
    Event update(String key, TowerBook.Sighting sighting, long stillMs, long learnedMs, long now) {
        for (Iterator<First> it = recent.values().iterator(); it.hasNext(); ) {
            if (now - it.next().at > NOVELTY_MEMORY_MS) it.remove();
        }
        if (key == null) {
            pendingKey = null;
            return Event.NONE;
        }
        if (!key.equals(pendingKey)) {
            pendingKey = key;
            pendingSince = now;
            decided = false;
            // A flag set since (suspect or trusted) overrides the remembered first sighting.
            if (!recent.containsKey(key) || sighting.flag != TowerBook.NORMAL) {
                recent.put(key, new First(sighting, stillMs, now));
            }
        }
        if (decided || now - pendingSince < CONFIRM_MS) return Event.NONE;
        decided = true;

        First first = recent.get(key);
        TowerBook.Sighting s = first.sighting;
        if (s.flag == TowerBook.TRUSTED) return Event.NONE;
        if (s.flag == TowerBook.SUSPECT) return Event.ALERT;
        if (learnedMs < WARMUP_MS || first.stillMs < STILL_MS) return Event.NONE;
        if (s.newArea || s.newOperator) return s.generation == 2 ? Event.ALERT : Event.NOTE;
        if (s.newTower) return Event.NOTE;
        return Event.NONE;
    }
}
