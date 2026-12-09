package app.towerwatch;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;
import java.util.Set;

final class Prefs {
    private Prefs() {}

    private static final String KEY_ALLOWED = "allowed_plmns";
    private static final String KEY_ALARM_2G = "alarm_2g";
    private static final String KEY_SMS = "sms_burst";
    private static final String KEY_WANT = "want_monitoring";
    private static final String KEY_NOSIM_ALERT = "nosim_alert";
    private static final String KEY_NOSIM_SOUND = "nosim_sound";
    private static final String KEY_NOSIM_NORMAL = "nosim_normal";
    private static final String KEY_NOSIM_LEARNED = "nosim_learned";

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("towerwatch", Context.MODE_PRIVATE);
    }

    /** Networks the user typed in; empty means "work it out from the SIM". */
    static String customAllowed(Context c) {
        return p(c).getString(KEY_ALLOWED, "");
    }

    static void setCustomAllowed(Context c, String value) {
        p(c).edit().putString(KEY_ALLOWED, value == null ? "" : value.trim()).apply();
    }

    static boolean alarmOn2g(Context c) {
        return p(c).getBoolean(KEY_ALARM_2G, true);
    }

    static void setAlarmOn2g(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_ALARM_2G, v).apply();
    }

    static boolean smsBurst(Context c) {
        return p(c).getBoolean(KEY_SMS, true);
    }

    static void setSmsBurst(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_SMS, v).apply();
    }

    /** Whether the user left monitoring on, so it can be resumed after a restart or update. */
    static boolean wantMonitoring(Context c) {
        return p(c).getBoolean(KEY_WANT, false);
    }

    static void setWantMonitoring(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_WANT, v).apply();
    }

    // ---- Experimental no-SIM alert ----

    static boolean noSimAlert(Context c) {
        return p(c).getBoolean(KEY_NOSIM_ALERT, false);
    }

    static void setNoSimAlert(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_NOSIM_ALERT, v).apply();
    }

    static boolean noSimSound(Context c) {
        return p(c).getBoolean(KEY_NOSIM_SOUND, false);
    }

    static void setNoSimSound(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_NOSIM_SOUND, v).apply();
    }

    /** Networks the user tapped "This is normal" on. */
    static Set<String> noSimMarkedNormal(Context c) {
        return Plmn.parse(p(c).getString(KEY_NOSIM_NORMAL, ""));
    }

    static void addNoSimMarkedNormal(Context c, String plmn) {
        Set<String> s = noSimMarkedNormal(c);
        s.add(plmn);
        p(c).edit().putString(KEY_NOSIM_NORMAL, String.join(",", s)).apply();
    }

    /** Marked-normal networks plus any typed into "Expected networks". */
    static Set<String> noSimExtraNormal(Context c) {
        Set<String> s = noSimMarkedNormal(c);
        s.addAll(Plmn.parse(customAllowed(c)));
        return s;
    }

    static Map<String, Long> noSimLearned(Context c) {
        return NoSimWatch.parse(p(c).getString(KEY_NOSIM_LEARNED, ""));
    }

    static void setNoSimLearned(Context c, Map<String, Long> m) {
        p(c).edit().putString(KEY_NOSIM_LEARNED, NoSimWatch.format(m)).apply();
    }

    static void resetNoSim(Context c) {
        p(c).edit().remove(KEY_NOSIM_LEARNED).remove(KEY_NOSIM_NORMAL).apply();
    }

    /** The networks this phone is expected to be on. Empty when there is no SIM and nothing typed in. */
    static Set<String> allowedPlmns(Context c, String simPlmn) {
        Set<String> custom = Plmn.parse(customAllowed(c));
        return custom.isEmpty() ? Plmn.family(simPlmn) : custom;
    }
}
