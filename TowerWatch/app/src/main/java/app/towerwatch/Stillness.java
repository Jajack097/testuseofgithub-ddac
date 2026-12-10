package app.towerwatch;

/**
 * Tells whether the phone has stayed in one place, from location fixes.
 *
 * <p>An anchor point moves only when a fix lands more than {@link #RADIUS_M} away from it, so the
 * time since the anchor last moved is how long the phone has been still. Without a recent fix the
 * answer is "unknown", which callers treat as "not still".
 *
 * <p>Pure Java with injected times (monotonic milliseconds) so it can be unit tested.
 */
final class Stillness {
    static final double RADIUS_M = 250;
    /** No fix for this long means we no longer know. */
    static final long STALE_MS = 5 * 60_000L;
    /** Fixes less accurate than this are ignored. */
    static final float MAX_ACCURACY_M = 500;

    private double anchorLat;
    private double anchorLon;
    private long anchorSince = -1;
    private long lastFix = -1;

    void onFix(double lat, double lon, float accuracyM, long time) {
        if (accuracyM > MAX_ACCURACY_M) return;
        if (anchorSince < 0 || distanceM(anchorLat, anchorLon, lat, lon) > RADIUS_M) {
            anchorLat = lat;
            anchorLon = lon;
            anchorSince = time;
        }
        lastFix = Math.max(lastFix, time);
    }

    /** Time of the newest usable fix, or -1 if none yet. */
    long lastFixAt() {
        return lastFix;
    }

    /** How long the phone has been within {@link #RADIUS_M} of one spot, or -1 if unknown. */
    long stillForMs(long now) {
        if (lastFix < 0 || now - lastFix > STALE_MS) return -1;
        return Math.max(0, now - anchorSince);
    }

    static double distanceM(double lat1, double lon1, double lat2, double lon2) {
        double r = 6_371_000;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }
}
