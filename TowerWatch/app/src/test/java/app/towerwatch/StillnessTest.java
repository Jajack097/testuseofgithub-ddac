package app.towerwatch;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StillnessTest {
    private static final double LAT = 3.06439;
    private static final double LON = 101.66502;
    /** About 0.001 degrees of latitude is 111 m. */
    private static final double STEP_111M = 0.001;

    @Test
    public void unknownWithoutFixes() {
        assertEquals(-1, new Stillness().stillForMs(1_000));
    }

    @Test
    public void staysStillWithinRadius() {
        Stillness s = new Stillness();
        for (int i = 0; i <= 10; i++) {
            s.onFix(LAT + (i % 2) * STEP_111M, LON, 30, i * 60_000L); // Jitter of 111 m.
        }
        assertEquals(10 * 60_000L, s.stillForMs(10 * 60_000L));
    }

    @Test
    public void movingResetsTheClock() {
        Stillness s = new Stillness();
        s.onFix(LAT, LON, 30, 0);
        s.onFix(LAT + 3 * STEP_111M, LON, 30, 60_000); // 333 m away.
        assertEquals(60_000L, s.stillForMs(120_000));
    }

    @Test
    public void staleFixMeansUnknown() {
        Stillness s = new Stillness();
        s.onFix(LAT, LON, 30, 0);
        assertEquals(-1, s.stillForMs(Stillness.STALE_MS + 1));
    }

    @Test
    public void inaccurateFixesAreIgnored() {
        Stillness s = new Stillness();
        s.onFix(LAT, LON, 30, 0);
        s.onFix(LAT + 50 * STEP_111M, LON, 2000, 60_000);
        assertEquals(60_000L, s.stillForMs(60_000)); // Anchor did not move, but the bad fix is not "recent".
    }

    @Test
    public void remembersNewestFixTime() {
        Stillness s = new Stillness();
        assertEquals(-1, s.lastFixAt());
        s.onFix(LAT, LON, 30, 5_000);
        s.onFix(LAT, LON, 30, 3_000); // An older fix arriving late does not move it back.
        assertEquals(5_000, s.lastFixAt());
    }

    @Test
    public void distanceIsRoughlyRight() {
        double d = Stillness.distanceM(LAT, LON, LAT + STEP_111M, LON);
        assertEquals(111, d, 2);
    }
}
