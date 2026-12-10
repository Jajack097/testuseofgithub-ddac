package app.towerwatch;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Mobile network codes (MCC+MNC, "PLMN") and the Malaysian operators they belong to. */
final class Plmn {
    private Plmn() {}

    /** CelcomDigi broadcasts the old Celcom and Digi codes; a CelcomDigi SIM may sit on either. */
    static final Set<String> CELCOMDIGI = setOf("50213", "50216", "50219");
    static final Set<String> MAXIS = setOf("50212", "50217");

    private static final Map<String, String> NAMES = new HashMap<>();

    static {
        NAMES.put("50212", "Maxis");
        NAMES.put("50217", "Maxis");
        NAMES.put("50213", "CelcomDigi (Celcom)");
        NAMES.put("50219", "CelcomDigi (Celcom)");
        NAMES.put("50216", "CelcomDigi (Digi)");
        NAMES.put("50218", "U Mobile");
        NAMES.put("502152", "Yes");
        NAMES.put("502153", "unifi Mobile");
    }

    /** "50212" -> "502-12 Maxis". */
    static String pretty(String plmn) {
        if (plmn == null || plmn.length() < 5) return "unknown";
        String name = NAMES.get(plmn);
        String code = plmn.substring(0, 3) + "-" + plmn.substring(3);
        return name == null ? code : code + " " + name;
    }

    /** All codes that are "home" for a SIM with this code. */
    static Set<String> family(String simPlmn) {
        if (simPlmn == null || simPlmn.isEmpty()) return Collections.emptySet();
        if (CELCOMDIGI.contains(simPlmn)) return CELCOMDIGI;
        if (MAXIS.contains(simPlmn)) return MAXIS;
        return setOf(simPlmn);
    }

    /** Parses "502-13, 50216" into {"50213", "50216"}. */
    static Set<String> parse(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return out;
        for (String part : text.split("[,;\\s]+")) {
            String digits = part.replaceAll("[^0-9]", "");
            if (digits.length() == 5 || digits.length() == 6) out.add(digits);
        }
        return out;
    }

    static String join(Set<String> plmns) {
        StringBuilder sb = new StringBuilder();
        for (String p : plmns) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(p.substring(0, 3)).append('-').append(p.substring(3));
        }
        return sb.toString();
    }

    private static Set<String> setOf(String... values) {
        Set<String> s = new LinkedHashSet<>();
        Collections.addAll(s, values);
        return Collections.unmodifiableSet(s);
    }
}
