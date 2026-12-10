package app.towerwatch;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Set;

final class Prefs {
    private Prefs() {}

    private static final String KEY_ALLOWED = "allowed_plmns";
    private static final String KEY_ALARM_2G = "alarm_2g";
    private static final String KEY_SMS = "sms_burst";
    private static final String KEY_WANT = "want_monitoring";
    private static final String KEY_UNFAMILIAR_ALERT = "unfamiliar_alert";
    private static final String KEY_UNFAMILIAR_SOUND = "unfamiliar_sound";
    private static final String KEY_CLEARED_13_SUSPECTS = "cleared_1_3_suspects";
    private static final String KEY_ARCHIVE = "archive_on";
    private static final String KEY_ARCHIVE_SEEDED = "archive_seeded";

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

    // ---- Unfamiliar tower alert (experimental) ----

    static boolean unfamiliarAlert(Context c) {
        return p(c).getBoolean(KEY_UNFAMILIAR_ALERT, true);
    }

    static void setUnfamiliarAlert(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_UNFAMILIAR_ALERT, v).apply();
    }

    /** Version 1.4 clears the suspicious marks left by 1.3's false alerts, once. */
    static boolean cleared13Suspects(Context c) {
        return p(c).getBoolean(KEY_CLEARED_13_SUSPECTS, false);
    }

    static void setCleared13Suspects(Context c) {
        p(c).edit().putBoolean(KEY_CLEARED_13_SUSPECTS, true).apply();
    }

    static boolean unfamiliarSound(Context c) {
        return p(c).getBoolean(KEY_UNFAMILIAR_SOUND, false);
    }

    static void setUnfamiliarSound(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_UNFAMILIAR_SOUND, v).apply();
    }

    // ---- Log archive (Documents/TowerWatch) ----

    static boolean archiveOn(Context c) {
        return p(c).getBoolean(KEY_ARCHIVE, true);
    }

    static void setArchiveOn(Context c, boolean v) {
        p(c).edit().putBoolean(KEY_ARCHIVE, v).apply();
    }

    /** Whether the log that existed before the archive was first used has been copied into it. */
    static boolean archiveSeeded(Context c) {
        return p(c).getBoolean(KEY_ARCHIVE_SEEDED, false);
    }

    static void setArchiveSeeded(Context c) {
        p(c).edit().putBoolean(KEY_ARCHIVE_SEEDED, true).apply();
    }

    /** The networks this phone is expected to be on. Empty when there is no SIM and nothing typed in. */
    static Set<String> allowedPlmns(Context c, String simPlmn) {
        Set<String> custom = Plmn.parse(customAllowed(c));
        return custom.isEmpty() ? Plmn.family(simPlmn) : custom;
    }
}
