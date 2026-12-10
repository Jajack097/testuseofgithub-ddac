package app.towerwatch;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.LinkedHashSet;

import org.junit.Test;

public class PlmnTest {
    @Test
    public void parsesDashedAndPlainCodes() {
        assertEquals(new LinkedHashSet<>(Arrays.asList("50213", "50216", "502153")),
                Plmn.parse("502-13, 50216; 502-153 junk 12"));
    }

    @Test
    public void prettyNamesMalaysianOperators() {
        assertEquals("502-12 Maxis", Plmn.pretty("50212"));
        assertEquals("502-16 CelcomDigi (Digi)", Plmn.pretty("50216"));
        assertEquals("502-153 unifi Mobile", Plmn.pretty("502153"));
        assertEquals("unknown", Plmn.pretty(null));
    }

    @Test
    public void celcomDigiSimAcceptsAllItsCodes() {
        assertEquals(Plmn.CELCOMDIGI, Plmn.family("50216"));
    }
}
