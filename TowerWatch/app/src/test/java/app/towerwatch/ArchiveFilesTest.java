package app.towerwatch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class ArchiveFilesTest {
    private static final String INFO = "2026-11-30 23:59:58  INFO  Still watching (battery 70%)";
    private static final String WARN = "2026-12-01 00:00:03  WARN  App updated: monitoring paused";
    private static final String ALERT = "2026-12-10 08:24:54  ALERT  Unfamiliar tower. ...";
    private static final String INFO2 = "2026-12-10 08:25:04  INFO  Now on: ...";

    @Test
    public void monthFileComesFromTheLinesDate() {
        assertEquals("towerwatch-2026-11.txt", ArchiveFiles.monthFile(INFO));
        assertEquals("towerwatch-2026-12.txt", ArchiveFiles.monthFile(ALERT));
    }

    @Test
    public void linesWithoutADateHaveNoMonth() {
        assertNull(ArchiveFiles.monthFile(null));
        assertNull(ArchiveFiles.monthFile(""));
        assertNull(ArchiveFiles.monthFile("Location at alert"));
        assertNull(ArchiveFiles.monthFile("2026/12/10 08:00:00  INFO  x"));
    }

    @Test
    public void onlyAlertAndWarnLinesAreAlerts() {
        assertTrue(ArchiveFiles.isAlert(ALERT));
        assertTrue(ArchiveFiles.isAlert(WARN));
        assertFalse(ArchiveFiles.isAlert(INFO));
        assertFalse(ArchiveFiles.isAlert("2026-12-12 01:05:45  NOTE  New tower while staying in one place: x"));
        assertFalse(ArchiveFiles.isAlert("2026-12-10 08:00:00  INFO  ALERT in the text"));
    }

    @Test
    public void groupSplitsByMonthAndCopiesAlerts() {
        Map<String, List<String>> g = ArchiveFiles.group(Arrays.asList(INFO, WARN, ALERT, INFO2));
        assertEquals(Arrays.asList("towerwatch-2026-11.txt", "towerwatch-2026-12.txt", "alerts.txt"),
                Arrays.asList(g.keySet().toArray()));
        assertEquals(Arrays.asList(INFO), g.get("towerwatch-2026-11.txt"));
        assertEquals(Arrays.asList(WARN, ALERT, INFO2), g.get("towerwatch-2026-12.txt"));
        assertEquals(Arrays.asList(WARN, ALERT), g.get("alerts.txt"));
    }

    @Test
    public void undatedLineFollowsThePreviousLineAndLeadingOneIsDropped() {
        Map<String, List<String>> g = ArchiveFiles.group(Arrays.asList("junk", INFO2, "continued"));
        assertEquals(Arrays.asList(INFO2, "continued"), g.get("towerwatch-2026-12.txt"));
        assertEquals(1, g.size());
    }
}
