package app.towerwatch;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.SystemClock;
import android.telephony.CellIdentityGsm;
import android.telephony.CellIdentityLte;
import android.telephony.CellIdentityNr;
import android.telephony.CellIdentityWcdma;
import android.telephony.CellInfo;
import android.telephony.CellInfoGsm;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.CellInfoWcdma;
import android.telephony.ServiceState;
import android.telephony.TelephonyManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads what the phone's modem reports about the network it is on. */
final class Radio {
    private Radio() {}

    /** A GSM cell louder than this that is not ours is worth a log line. */
    private static final int STRONG_2G_DBM = -65;
    /** Signal readings outside this range are modem placeholders, not measurements. */
    private static final int MIN_DBM = -150;
    private static final int MAX_DBM = -40;

    static final class Snapshot {
        boolean hasSim;
        String simPlmn = "";
        String simName = "";
        String regPlmn = "";
        String regName = "";
        int netType = TelephonyManager.NETWORK_TYPE_UNKNOWN;
        String servingRat = "";
        String servingPlmn = "";
        String servingId = "";
        int servingDbm = CellInfo.UNAVAILABLE;
        /** Serving tower identity for the known-towers check; valid only when servingKnown. */
        boolean servingKnown;
        int servingGen;
        long servingArea = -1;
        long servingCell = -1;
        final List<String> strong2g = new ArrayList<>();
        boolean phonePermission;
        boolean locationPermission;
        boolean locationOn;
        /** ServiceState.STATE_*, or -1 when it could not be read. */
        int serviceState = -1;

        /** True when the phone is registered on a network (a working SIM was accepted). */
        boolean inService() {
            return serviceState == ServiceState.STATE_IN_SERVICE || (serviceState < 0 && !regPlmn.isEmpty());
        }

        String serviceName() {
            switch (serviceState) {
                case ServiceState.STATE_IN_SERVICE: return "in service";
                case ServiceState.STATE_EMERGENCY_ONLY: return "emergency calls only";
                case ServiceState.STATE_OUT_OF_SERVICE: return "no service";
                case ServiceState.STATE_POWER_OFF: return "radio off";
                default: return regPlmn.isEmpty() ? "no service" : "in service";
            }
        }

        /** True when the phone is on a 2G (GSM/EDGE) network. */
        boolean is2g() {
            return servingRat.startsWith("2G") || is2gType(netType);
        }

        String signature() {
            return regPlmn + "|" + servingPlmn + "|" + servingRat + "|" + servingId + "|" + netType + "|" + serviceState;
        }

        String oneLine() {
            StringBuilder sb = new StringBuilder();
            sb.append(regPlmn.isEmpty() ? "no network" : Plmn.pretty(regPlmn));
            if (!regName.isEmpty()) sb.append(" \"").append(regName).append('"');
            sb.append(" [").append(serviceName()).append("], ").append(netTypeName(netType));
            if (!servingRat.isEmpty()) {
                sb.append(", cell ").append(servingRat);
                if (!servingPlmn.isEmpty() && !servingPlmn.equals(regPlmn)) {
                    sb.append(" ").append(Plmn.pretty(servingPlmn));
                }
                if (!servingId.isEmpty()) sb.append(" ").append(servingId);
                if (servingDbm != CellInfo.UNAVAILABLE) sb.append(" ").append(servingDbm).append(" dBm");
            }
            return sb.toString();
        }
    }

    static Snapshot read(Context c) {
        return read(c, null);
    }

    /** As {@link #read(Context)}, using a freshly scanned cell list when one is given. */
    @SuppressLint("MissingPermission") // Each call below is guarded by an explicit permission check.
    static Snapshot read(Context c, List<CellInfo> fresh) {
        Snapshot s = new Snapshot();
        TelephonyManager tm = c.getSystemService(TelephonyManager.class);
        LocationManager lm = c.getSystemService(LocationManager.class);
        s.phonePermission = granted(c, Manifest.permission.READ_PHONE_STATE);
        s.locationPermission = granted(c, Manifest.permission.ACCESS_FINE_LOCATION);
        s.locationOn = lm != null && lm.isLocationEnabled();
        if (tm == null) return s;

        s.hasSim = tm.getSimState() == TelephonyManager.SIM_STATE_READY;
        s.simPlmn = nz(tm.getSimOperator());
        s.simName = nz(tm.getSimOperatorName());
        s.regPlmn = nz(tm.getNetworkOperator());
        s.regName = nz(tm.getNetworkOperatorName());

        if (s.phonePermission) {
            try {
                int t = tm.getDataNetworkType();
                if (t == TelephonyManager.NETWORK_TYPE_UNKNOWN) t = tm.getVoiceNetworkType();
                s.netType = t;
                ServiceState ss = tm.getServiceState();
                if (ss != null) s.serviceState = ss.getState();
            } catch (SecurityException ignored) {
                // Permission revoked between the check and the call.
            }
        }

        if (s.locationPermission) {
            try {
                List<CellInfo> cells = fresh != null ? fresh : tm.getAllCellInfo();
                if (cells != null) {
                    for (CellInfo ci : cells) readCell(ci, s);
                }
            } catch (SecurityException ignored) {
                // Permission revoked between the check and the call.
            }
        }
        return s;
    }

    private static void readCell(CellInfo ci, Snapshot s) {
        String rat;
        String plmn;
        String id;
        int dbm;
        boolean known; // The modem gave a real cell identity, not a placeholder.
        int gen;
        long area;
        long cell;
        if (ci instanceof CellInfoGsm) {
            CellIdentityGsm g = ((CellInfoGsm) ci).getCellIdentity();
            rat = "2G GSM";
            plmn = plmn(g.getMccString(), g.getMncString());
            id = "LAC " + val(g.getLac()) + " CID " + val(g.getCid()) + " ARFCN " + val(g.getArfcn());
            dbm = ((CellInfoGsm) ci).getCellSignalStrength().getDbm();
            known = realId(g.getLac()) && realId(g.getCid());
            gen = 2;
            area = g.getLac();
            cell = g.getCid();
        } else if (ci instanceof CellInfoWcdma) {
            CellIdentityWcdma w = ((CellInfoWcdma) ci).getCellIdentity();
            rat = "3G WCDMA";
            plmn = plmn(w.getMccString(), w.getMncString());
            id = "LAC " + val(w.getLac()) + " CID " + val(w.getCid());
            dbm = ((CellInfoWcdma) ci).getCellSignalStrength().getDbm();
            known = realId(w.getLac()) && realId(w.getCid());
            gen = 3;
            area = w.getLac();
            cell = w.getCid();
        } else if (ci instanceof CellInfoLte) {
            CellIdentityLte l = ((CellInfoLte) ci).getCellIdentity();
            rat = "4G LTE";
            plmn = plmn(l.getMccString(), l.getMncString());
            id = "TAC " + val(l.getTac()) + " CI " + val(l.getCi()) + " PCI " + val(l.getPci())
                    + " EARFCN " + val(l.getEarfcn());
            dbm = ((CellInfoLte) ci).getCellSignalStrength().getDbm();
            known = realId(l.getCi()) && realId(l.getTac());
            gen = 4;
            area = l.getTac();
            cell = l.getCi();
        } else if (ci instanceof CellInfoNr) {
            CellIdentityNr n = (CellIdentityNr) ((CellInfoNr) ci).getCellIdentity();
            rat = "5G NR";
            plmn = plmn(n.getMccString(), n.getMncString());
            id = "TAC " + val(n.getTac()) + " NCI " + (n.getNci() == CellInfo.UNAVAILABLE_LONG ? "?" : n.getNci())
                    + " PCI " + val(n.getPci());
            dbm = ((CellInfoNr) ci).getCellSignalStrength().getDbm();
            known = n.getNci() != CellInfo.UNAVAILABLE_LONG && n.getNci() > 0 && realId(n.getTac());
            gen = 5;
            area = n.getTac();
            cell = n.getNci();
        } else {
            return;
        }

        // Some modems (seen on an Exynos Galaxy S10e without a SIM) report placeholder cells such as
        // "000-000 LAC 0 CID 0 -24 dBm". Ignore those entirely.
        if (plmn.startsWith("000")) return;
        boolean plausibleDbm = dbm != CellInfo.UNAVAILABLE && dbm >= MIN_DBM && dbm <= MAX_DBM;
        if (!plausibleDbm) dbm = CellInfo.UNAVAILABLE;

        if (ci.isRegistered()) {
            // The first registered cell is the one carrying this SIM.
            if (s.servingRat.isEmpty()) {
                s.servingRat = rat;
                s.servingPlmn = plmn;
                s.servingId = id;
                s.servingDbm = dbm;
                s.servingKnown = known && plmn.length() >= 5;
                s.servingGen = gen;
                s.servingArea = area;
                s.servingCell = cell;
            }
        } else if (ci instanceof CellInfoGsm && known && plausibleDbm && dbm > STRONG_2G_DBM) {
            s.strong2g.add((plmn.isEmpty() ? "unknown network" : Plmn.pretty(plmn)) + " " + id + " " + dbm + " dBm");
        }
    }

    /** Last known position, for the incident log. Empty if unknown. */
    static String lastLocation(Context c) {
        Location l = lastKnown(c);
        return l == null ? "" : formatLocation(l);
    }

    /** Newest last-known fix from any enabled provider, or null. */
    @SuppressLint("MissingPermission") // Guarded by the permission check.
    static Location lastKnown(Context c) {
        if (!granted(c, Manifest.permission.ACCESS_FINE_LOCATION)) return null;
        LocationManager lm = c.getSystemService(LocationManager.class);
        if (lm == null) return null;
        Location best = null;
        for (String provider : lm.getProviders(true)) {
            try {
                Location l = lm.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos())) {
                    best = l;
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
                // Try the next provider.
            }
        }
        return best;
    }

    static String formatLocation(Location l) {
        long ageMin = (SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 60_000_000_000L;
        return String.format(Locale.US, "%.5f,%.5f (±%dm, %d min old)",
                l.getLatitude(), l.getLongitude(), Math.round(l.getAccuracy()), ageMin);
    }

    static boolean is2gType(int t) {
        switch (t) {
            case TelephonyManager.NETWORK_TYPE_GPRS:
            case TelephonyManager.NETWORK_TYPE_EDGE:
            case TelephonyManager.NETWORK_TYPE_GSM:
            case TelephonyManager.NETWORK_TYPE_CDMA:
            case TelephonyManager.NETWORK_TYPE_1xRTT:
            case TelephonyManager.NETWORK_TYPE_IDEN:
                return true;
            default:
                return false;
        }
    }

    static String netTypeName(int t) {
        switch (t) {
            case TelephonyManager.NETWORK_TYPE_GPRS: return "2G GPRS";
            case TelephonyManager.NETWORK_TYPE_EDGE: return "2G EDGE";
            case TelephonyManager.NETWORK_TYPE_GSM: return "2G GSM";
            case TelephonyManager.NETWORK_TYPE_CDMA:
            case TelephonyManager.NETWORK_TYPE_1xRTT:
            case TelephonyManager.NETWORK_TYPE_IDEN: return "2G";
            case TelephonyManager.NETWORK_TYPE_UMTS:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA:
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_HSPAP:
            case TelephonyManager.NETWORK_TYPE_TD_SCDMA: return "3G";
            case TelephonyManager.NETWORK_TYPE_LTE: return "4G LTE";
            case TelephonyManager.NETWORK_TYPE_NR: return "5G NR";
            case TelephonyManager.NETWORK_TYPE_IWLAN: return "Wi-Fi calling";
            default: return "type unknown";
        }
    }

    static boolean granted(Context c, String permission) {
        return c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private static String plmn(String mcc, String mnc) {
        return mcc == null || mnc == null ? "" : mcc + mnc;
    }

    /** False for the "unknown" values modems use: unavailable, 0 and 65535. */
    private static boolean realId(int v) {
        return v != CellInfo.UNAVAILABLE && v > 0 && v != 65535;
    }

    private static String val(int v) {
        return v == CellInfo.UNAVAILABLE ? "?" : String.valueOf(v);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
