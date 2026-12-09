package app.towerwatch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.TreeSet;

import org.junit.Test;

public class TowerBookTest {
    private static TowerBook.Sighting see(TowerBook b, String plmn, long area, long cell) {
        return b.observe(plmn, 2, area, cell, 1000L, 3.06, 101.66);
    }

    @Test
    public void reportsWhatWasNewBeforeTheSighting() {
        TowerBook b = new TowerBook();
        TowerBook.Sighting first = see(b, "50213", 21167, 26131);
        assertTrue(first.newTower);
        assertTrue(first.newArea);
        assertTrue(first.newOperator);

        TowerBook.Sighting again = see(b, "50213", 21167, 26131);
        assertFalse(again.newTower);
        assertEquals(1, again.timesBefore);

        TowerBook.Sighting sibling = see(b, "50213", 21167, 26132);
        assertTrue(sibling.newTower);
        assertFalse(sibling.newArea);
        assertFalse(sibling.newOperator);

        TowerBook.Sighting otherArea = see(b, "50213", 22026, 12783);
        assertTrue(otherArea.newArea);
        assertFalse(otherArea.newOperator);
    }

    @Test
    public void areaCodesAreSeparatePerGeneration() {
        TowerBook b = new TowerBook();
        b.observe("50213", 2, 100, 1, 0, Double.NaN, Double.NaN);
        assertTrue(b.observe("50213", 4, 100, 1, 0, Double.NaN, Double.NaN).newArea);
    }

    @Test
    public void savesAndLoads() {
        TowerBook b = new TowerBook();
        see(b, "50212", 2189, 24871);
        see(b, "50213", 21167, 26131);
        b.observe("50213", 4, 500, 99, 5, Double.NaN, Double.NaN);
        b.setFlag(TowerBook.towerKey("50212", 2, 2189, 24871), TowerBook.SUSPECT);
        b.addLearned(123_456);

        TowerBook back = TowerBook.fromLines(b.toLines());
        assertEquals(3, back.size());
        assertEquals(123_456, back.learnedMs());
        assertEquals(TowerBook.SUSPECT, back.get(TowerBook.towerKey("50212", 2, 2189, 24871)).flag);
        assertFalse(see(back, "50213", 21167, 26131).newTower);
        assertFalse(see(back, "50213", 21167, 1).newArea);
        assertEquals(new TreeSet<>(Arrays.asList(2189L)), back.areasByOperator().get("50212"));
    }

    @Test
    public void ignoresDamagedLines() {
        TowerBook b = TowerBook.fromLines(Arrays.asList("garbage", "50213|2|1|2\tx\t1\t1\t\t\t0", "#learned\tnope"));
        assertEquals(0, b.size());
        assertEquals(0, b.learnedMs());
    }

    @Test
    public void prunesOldestWhenFull() {
        TowerBook b = new TowerBook();
        for (int i = 0; i <= TowerBook.MAX_TOWERS; i++) {
            b.observe("50213", 2, 1, i + 1, i, Double.NaN, Double.NaN);
        }
        assertEquals(TowerBook.MAX_TOWERS, b.size());
        assertTrue(b.observe("50213", 2, 1, 1, 99_999, Double.NaN, Double.NaN).newTower); // The oldest went.
    }
}
