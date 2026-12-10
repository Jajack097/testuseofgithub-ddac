package app.towerwatch;

import static org.junit.Assert.assertEquals;

import org.junit.Before;
import org.junit.Test;

public class UnfamiliarRuleTest {
    private static final long MIN = 60_000L;
    private static final long WARM = UnfamiliarRule.WARMUP_MS;

    private TowerBook book;
    private UnfamiliarRule rule;
    private long now;

    @Before
    public void setUp() {
        book = new TowerBook();
        rule = new UnfamiliarRule();
        now = 0;
    }

    /** Uses one tower for {@code seconds}, readings every 10 s; returns the first non-NONE event. */
    private UnfamiliarRule.Event use(String plmn, long area, long cell, long stillMs, long learnedMs, int seconds) {
        return use(2, plmn, area, cell, stillMs, learnedMs, seconds);
    }

    private UnfamiliarRule.Event use(int gen, String plmn, long area, long cell, long stillMs, long learnedMs,
            int seconds) {
        TowerBook.Sighting s = book.observe(plmn, gen, area, cell, now, Double.NaN, Double.NaN);
        String key = TowerBook.towerKey(plmn, gen, area, cell);
        UnfamiliarRule.Event result = UnfamiliarRule.Event.NONE;
        for (int i = 0; i <= seconds / 10; i++, now += 10_000) {
            UnfamiliarRule.Event e = rule.update(key, s, stillMs + i * 10_000L, learnedMs, now);
            if (e != UnfamiliarRule.Event.NONE && result == UnfamiliarRule.Event.NONE) result = e;
            if (e == UnfamiliarRule.Event.ALERT) book.setFlag(key, TowerBook.SUSPECT);
        }
        return result;
    }

    private void learnHome() {
        use("50213", 21167, 26131, 0, 0, 60);
        use("50213", 21167, 25981, 0, 0, 60);
        use("50212", 2189, 24871, 0, 0, 60);
    }

    @Test
    public void fakeTowerWithNewAreaCodeWhileStillAlerts() {
        learnHome();
        // At home, still for 20 minutes, a "Maxis" tower with an area code never used here appears.
        assertEquals(UnfamiliarRule.Event.ALERT, use("50212", 9999, 1, 20 * MIN, WARM, 60));
    }

    @Test
    public void newTowerInKnownAreaWhileStillIsOnlyNoted() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.NOTE, use("50213", 21167, 26723, 20 * MIN, WARM, 60));
    }

    @Test
    public void knownTowersNeverAlert() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.NONE, use("50212", 2189, 24871, 20 * MIN, WARM, 60));
        assertEquals(UnfamiliarRule.Event.NONE, use("50213", 21167, 26131, 20 * MIN, WARM, 60));
    }

    @Test
    public void newTowersWhileMovingAreJustLearned() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.NONE, use("50212", 2020, 1982, 1 * MIN, WARM, 60));
        assertEquals(UnfamiliarRule.Event.NONE, use("50212", 2018, 29203, -1, WARM, 60));
    }

    @Test
    public void nothingDuringWarmUp() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.NONE, use("50212", 9999, 1, 20 * MIN, WARM - 1, 60));
    }

    @Test
    public void briefTowerIsNotJudged() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.NONE, use("50212", 9999, 1, 20 * MIN, WARM, 10));
    }

    @Test
    public void alertsOnlyOncePerVisitButAgainWhenSuspectReturns() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.ALERT, use("50212", 9999, 1, 20 * MIN, WARM, 120));
        use("50213", 21167, 26131, 20 * MIN, WARM, 60);
        assertEquals(UnfamiliarRule.Event.ALERT, use("50212", 9999, 1, 20 * MIN, WARM, 60));
    }

    @Test
    public void trustedTowerStaysQuiet() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.ALERT, use("50212", 9999, 1, 20 * MIN, WARM, 60));
        book.setFlag(TowerBook.towerKey("50212", 2, 9999, 1), TowerBook.TRUSTED);
        use("50213", 21167, 26131, 20 * MIN, WARM, 60);
        assertEquals(UnfamiliarRule.Event.NONE, use("50212", 9999, 1, 20 * MIN, WARM, 60));
    }

    @Test
    public void flickerDoesNotHideANewTower() {
        learnHome();
        use("50212", 9999, 1, 20 * MIN, WARM, 10); // Seen briefly, too short to judge.
        use("50213", 21167, 26131, 20 * MIN, WARM, 10);
        // Back on it: still judged as new, from its first sighting.
        assertEquals(UnfamiliarRule.Event.ALERT, use("50212", 9999, 1, 20 * MIN, WARM, 60));
    }

    @Test
    public void new4gAreaWhileStillIsOnlyNoted() {
        learnHome();
        assertEquals(UnfamiliarRule.Event.NOTE, use(4, "502153", 15030, 28350763, 20 * MIN, WARM, 60));
    }

    @Test
    public void warmUpIsAFullDay() {
        assertEquals(24 * 60 * MIN, UnfamiliarRule.WARMUP_MS);
    }

    /**
     * Version 1.3's false alerts on the morning of 2026-12-10: the phone stayed on Maxis 2G area 2189
     * at home all night (about 10 hours of learning), then in the morning used the home Celcom 2G
     * tower and two 4G networks. Version 1.4 must stay quiet.
     */
    @Test
    public void replayOfFirstMorningGivesNoAlerts() {
        long night = 10 * 60 * MIN;
        use("50212", 2189, 24871, 0, 0, 60);
        use("50212", 2189, 56883, 0, 0, 60);
        use("50212", 2189, 56881, 0, 0, 60);
        use("50212", 2189, 24873, 0, 0, 60);
        long still = 586 * MIN;
        assertEquals(UnfamiliarRule.Event.NONE, use("50213", 21167, 26131, still, night, 60));
        assertEquals(UnfamiliarRule.Event.NONE, use(4, "502153", 15030, 28350763, still, night, 60));
        assertEquals(UnfamiliarRule.Event.NONE, use(4, "50212", 15101, 68359693, still, night, 60));
    }

    /** The same morning once a full day has been learned: the 4G towers are only noted. */
    @Test
    public void sameMorningAfterAFullDayOnlyNotes4g() {
        learnHome(); // Includes the home Celcom tower, seen during the day.
        long still = 586 * MIN;
        assertEquals(UnfamiliarRule.Event.NONE, use("50213", 21167, 26131, still, WARM, 60));
        assertEquals(UnfamiliarRule.Event.NOTE, use(4, "502153", 15030, 28350763, still, WARM, 60));
        assertEquals(UnfamiliarRule.Event.NOTE, use(4, "50212", 15101, 68359693, still, WARM, 60));
    }

    /** The towers from the user's walk on 2026-12-09 (S10e, no SIM): moving, so no alerts. */
    @Test
    public void replayOfRealWalkGivesNoAlerts() {
        long[][] walk = {
            {50213, 21167, 26131}, {50213, 21167, 26132}, {50213, 21167, 26723}, {50213, 21167, 25981},
            {50212, 2189, 24871}, {50212, 2189, 25712}, {50212, 2020, 1982}, {50212, 2189, 35411},
            {50212, 2020, 1733}, {50212, 2018, 29203}, {50212, 2020, 12231}, {50212, 2018, 45242},
            {50212, 2018, 3852}, {50212, 2018, 63823}, {50212, 2018, 21181}, {50212, 2018, 29401},
            {50212, 2018, 21182}, {50213, 22026, 12783}, {50213, 22026, 12781}, {50213, 21167, 2681},
            {50213, 21167, 23023}, {50213, 21167, 28721}, {50213, 21167, 16693}, {50213, 21167, 26131},
            {50212, 2189, 24871},
        };
        for (long[] t : walk) {
            assertEquals(UnfamiliarRule.Event.NONE, use(String.valueOf(t[0]), t[1], t[2], 2 * MIN, WARM, 120));
        }
        // Back home and settled: the same Maxis tower next door is known, so still no alert.
        assertEquals(UnfamiliarRule.Event.NONE, use("50212", 2189, 24871, 30 * MIN, WARM, 120));
    }
}
