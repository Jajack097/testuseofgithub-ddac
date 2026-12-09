package app.towerwatch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class NoSimWatchTest {
    private static final Set<String> NONE = Collections.emptySet();
    private static final String CELCOM = "50213";
    private static final String MAXIS = "50212";

    /** Feeds readings every 5 seconds from {@code from} for {@code ms}; returns the next time. */
    private static long camp(NoSimWatch w, String plmn, long from, long ms) {
        long t = from;
        for (; t < from + ms; t += 5_000) {
            NoSimWatch.Event e = w.update(plmn, t, NONE);
            if (!plmn.equals(CELCOM)) {
                // Callers check events themselves when they care.
                continue;
            }
            assertEquals(NoSimWatch.Event.NONE, e);
        }
        return t;
    }

    @Test
    public void learnsNormalNetworkAfterTenMinutes() {
        NoSimWatch w = new NoSimWatch();
        long t = camp(w, CELCOM, 0, 9 * 60_000);
        assertNull(w.learned());
        camp(w, CELCOM, t, 2 * 60_000);
        assertEquals(CELCOM, w.learned());
    }

    @Test
    public void noAlertWhileStillLearning() {
        NoSimWatch w = new NoSimWatch();
        long t = camp(w, CELCOM, 0, 60_000);
        for (int i = 0; i < 10; i++, t += 5_000) {
            assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t, NONE));
        }
    }

    @Test
    public void alertsOnceAfterFifteenSecondsOnAnotherOperator() {
        NoSimWatch w = new NoSimWatch();
        long t = camp(w, CELCOM, 0, 11 * 60_000);
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t, NONE));
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t + 5_000, NONE));
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t + 10_000, NONE));
        assertEquals(NoSimWatch.Event.ALERT, w.update(MAXIS, t + 15_000, NONE));
        // Staying there does not alert again.
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t + 20_000, NONE));
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t + 60_000, NONE));
        // Coming back is reported once.
        assertEquals(NoSimWatch.Event.BACK_TO_NORMAL, w.update(CELCOM, t + 65_000, NONE));
        assertEquals(NoSimWatch.Event.NONE, w.update(CELCOM, t + 70_000, NONE));
    }

    @Test
    public void ignoresShortFlicker() {
        NoSimWatch w = new NoSimWatch();
        long t = camp(w, CELCOM, 0, 11 * 60_000);
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t, NONE));
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t + 10_000, NONE));
        assertEquals(NoSimWatch.Event.NONE, w.update(CELCOM, t + 12_000, NONE));
        // The 15 seconds start again from scratch.
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t + 20_000, NONE));
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t + 30_000, NONE));
        assertEquals(NoSimWatch.Event.ALERT, w.update(MAXIS, t + 35_000, NONE));
    }

    @Test
    public void markedNormalNetworkDoesNotAlert() {
        NoSimWatch w = new NoSimWatch();
        long t = camp(w, CELCOM, 0, 11 * 60_000);
        Set<String> marked = Collections.singleton(MAXIS);
        for (int i = 0; i < 10; i++, t += 5_000) {
            assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, t, marked));
        }
    }

    @Test
    public void typedExpectedNetworkWorksWithoutLearning() {
        NoSimWatch w = new NoSimWatch();
        Set<String> expected = Collections.singleton(CELCOM);
        assertEquals(NoSimWatch.Event.NONE, w.update(MAXIS, 0, expected));
        assertEquals(NoSimWatch.Event.ALERT, w.update(MAXIS, 15_000, expected));
    }

    @Test
    public void longGapDoesNotCountAsLearningTime() {
        NoSimWatch w = new NoSimWatch();
        w.update(CELCOM, 0, NONE);
        w.update(CELCOM, 60 * 60_000, NONE); // One reading an hour later counts as at most a minute.
        assertNull(w.learned());
    }

    @Test
    public void savedLearningRoundTrips() {
        NoSimWatch w = new NoSimWatch();
        camp(w, CELCOM, 0, 11 * 60_000);
        Map<String, Long> back = NoSimWatch.parse(NoSimWatch.format(w.snapshot()));
        assertEquals(w.snapshot(), back);
        assertEquals(CELCOM, NoSimWatch.learned(back));
        assertEquals(0, NoSimWatch.parse("junk;50213:x;1:2").size());
    }
}
