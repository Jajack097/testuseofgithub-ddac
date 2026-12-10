package app.towerwatch;

import android.Manifest;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Telephony;
import android.telephony.CellInfo;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.SmsMessage;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Watches the network in the background and sounds an alarm on the signs of an SMS blaster:
 * dropping to 2G, landing on a network that is not the SIM's, or a burst of incoming SMS.
 */
public class MonitorService extends Service {
    static final String ACTION_STOP = "app.towerwatch.STOP";
    static final String ACTION_SILENCE = "app.towerwatch.SILENCE";
    static final String ACTION_TEST = "app.towerwatch.TEST";
    static final String ACTION_MARK_NORMAL = "app.towerwatch.MARK_NORMAL";
    static final String ACTION_FORGET_TOWERS = "app.towerwatch.FORGET_TOWERS";
    private static final String EXTRA_TOWER = "tower";
    private static final String TOWER_FILE = "towers.tsv";

    private static final String CH_STATUS = "status";
    private static final String CH_ALERT = "alerts";
    private static final String CH_UNFAMILIAR = "unfamiliar";
    private static final int NOTIF_STATUS = 1;
    private static final int NOTIF_ALERT = 2;
    private static final int NOTIF_RESUME = 3;
    private static final int NOTIF_UNFAMILIAR = 4;

    /** How often a fresh tower scan is requested, screen on or off. */
    private static final long POLL_MS = 10_000;
    private static final long SOUND_MS = 30_000;
    private static final long SMS_WINDOW_MS = 3 * 60_000;
    private static final int SMS_BURST = 3;
    private static final long NEIGHBOUR_REPEAT_MS = 60 * 60_000;
    private static final long HEARTBEAT_MS = 30 * 60_000;
    private static final long SAVE_BOOK_MS = 2 * 60_000;
    private static final long MAX_LEARN_STEP_MS = 60_000;
    private static final long LOCATION_INTERVAL_MS = 60_000;
    /** With no fix for this long, actively ask for one (GPS as a fallback). */
    private static final long FIX_STALE_MS = 2 * 60_000;

    static volatile boolean running;
    /** Summary of the known-towers check for the main screen. */
    static volatile String towerStatus = "";

    private Handler handler;
    private TelephonyManager tm;
    private Object telephonyListener;
    private BroadcastReceiver smsReceiver;
    private PowerManager.WakeLock wakeLock;
    private Ringtone ringtone;

    private String lastSignature = "";
    private TowerBook book;
    private final Stillness stillness = new Stillness();
    private final UnfamiliarRule rule = new UnfamiliarRule();
    private String towerKey;
    private TowerBook.Sighting sighting;
    private long lastLearnTick = -1;
    private long lastBookSave;
    private long lastHeartbeat;
    private long lastFixRequest = -FIX_STALE_MS;
    private LocationListener locationListener;
    private final Set<String> activeAlerts = new HashSet<>();
    private final Map<String, Long> seenNeighbours = new HashMap<>();
    private final ArrayDeque<Long> smsTimes = new ArrayDeque<>();
    private final ArrayDeque<String> smsSenders = new ArrayDeque<>();
    private long lastSmsAlarm;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refreshCells();
            handler.postDelayed(this, POLL_MS);
        }
    };
    private final Runnable silence = this::stopSound;

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        tm = getSystemService(TelephonyManager.class);
        createChannels(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            Prefs.setWantMonitoring(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        // Handled before going to the foreground: these only change settings.
        if (ACTION_MARK_NORMAL.equals(action)) {
            String key = intent.getStringExtra(EXTRA_TOWER);
            if (key != null) {
                book().setFlag(key, TowerBook.TRUSTED);
                saveBook();
                EventLog.add(this, "INFO", "Tower " + describeKey(key) + " marked as normal: no more alerts for it.");
            }
            stopSound();
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(NOTIF_UNFAMILIAR);
            if (!running) {
                stopSelf();
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }
        if (ACTION_FORGET_TOWERS.equals(action)) {
            book().clear();
            saveBook();
            towerKey = null;
            EventLog.add(this, "INFO", "Known towers forgotten: learning again from scratch.");
            if (!running) {
                stopSelf();
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }
        if (!goForeground(running ? "Watching the network" : "Starting…")) {
            // Android refused to run in the background (e.g. after the app was closed). Ask the user to resume.
            EventLog.add(this, "WARN", "Android did not allow monitoring to restart in the background.");
            showResumeNotice(this, "Tower Watch was stopped by Android. Tap to resume watching the network.");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_SILENCE.equals(action)) {
            stopSound();
            return START_STICKY;
        }
        // A null intent means Android re-created the service after killing the app in the background.
        if (!running) startMonitoring(intent == null);
        if (ACTION_TEST.equals(action)) {
            raise("Test alarm", "This is what an alert looks like. Nothing is wrong.");
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        boolean wasRunning = running;
        running = false;
        handler.removeCallbacksAndMessages(null);
        if (book != null && book.isDirty()) saveBook();
        unregisterTelephony();
        if (smsReceiver != null) {
            unregisterReceiver(smsReceiver);
            smsReceiver = null;
        }
        stopSound();
        stopLocationUpdates();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wasRunning) EventLog.add(this, "INFO", "Monitoring stopped.");
        MainActivity.notifyChanged();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---- Monitoring ---------------------------------------------------------------------------

    @SuppressLint("WakelockTimeout") // Held for as long as the user keeps monitoring on.
    private void startMonitoring(boolean restartedBySystem) {
        running = true;
        Prefs.setWantMonitoring(this, true);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_RESUME);
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TowerWatch:monitor");
            wakeLock.acquire();
        }
        registerTelephony();
        registerSms();
        startLocationUpdates();
        if (!Prefs.cleared13Suspects(this)) {
            int n = book().clearSuspects();
            Prefs.setCleared13Suspects(this);
            if (n > 0) {
                saveBook();
                EventLog.add(this, "INFO", "Cleared " + n + " suspicious mark(s) left by version 1.3's false alerts.");
            }
        }
        lastBookSave = SystemClock.elapsedRealtime();
        lastHeartbeat = SystemClock.elapsedRealtime();

        Radio.Snapshot s = Radio.read(this);
        Set<String> allowed = Prefs.allowedPlmns(this, s.simPlmn);
        if (restartedBySystem) {
            EventLog.add(this, "WARN", "Android closed Tower Watch in the background and restarted it. "
                    + "Set Battery to Unrestricted for this app if this keeps happening.");
        }
        EventLog.add(this, "INFO", "Monitoring started. SIM: "
                + (s.hasSim ? Plmn.pretty(s.simPlmn) : "none (reduced checks)")
                + ", " + s.serviceName()
                + ". Expected networks: " + (allowed.isEmpty() ? "any" : Plmn.join(allowed)) + ".");
        handler.post(poll);
        MainActivity.notifyChanged();
    }

    private void registerTelephony() {
        if (tm == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Callback cb = new Callback();
                tm.registerTelephonyCallback(getMainExecutor(), cb);
                telephonyListener = cb;
            } else {
                registerLegacyListener();
            }
        } catch (SecurityException e) {
            // Missing permission: the 5-second poll still runs.
            EventLog.add(this, "WARN", "Live network updates unavailable (" + e.getMessage() + "); polling instead.");
        }
    }

    @SuppressWarnings("deprecation") // PhoneStateListener is the only option before Android 12.
    private void registerLegacyListener() {
        PhoneStateListener l = new PhoneStateListener() {
            @Override
            public void onServiceStateChanged(ServiceState serviceState) {
                check(null);
            }

            @Override
            public void onCellInfoChanged(List<CellInfo> cellInfo) {
                check(cellInfo);
            }
        };
        tm.listen(l, PhoneStateListener.LISTEN_SERVICE_STATE | PhoneStateListener.LISTEN_CELL_INFO);
        telephonyListener = l;
    }

    @SuppressWarnings("deprecation")
    private void unregisterTelephony() {
        if (tm == null || telephonyListener == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && telephonyListener instanceof TelephonyCallback) {
            tm.unregisterTelephonyCallback((TelephonyCallback) telephonyListener);
        } else if (telephonyListener instanceof PhoneStateListener) {
            tm.listen((PhoneStateListener) telephonyListener, PhoneStateListener.LISTEN_NONE);
        }
        telephonyListener = null;
    }

    @TargetApi(Build.VERSION_CODES.S)
    private final class Callback extends TelephonyCallback
            implements TelephonyCallback.ServiceStateListener, TelephonyCallback.CellInfoListener {
        @Override
        public void onServiceStateChanged(ServiceState serviceState) {
            check(null);
        }

        @Override
        public void onCellInfoChanged(List<CellInfo> cellInfo) {
            check(cellInfo);
        }
    }

    /**
     * Asks the modem for a fresh scan. Without this, Android hands out cached tower details that,
     * with the screen off, were seen to change only every couple of minutes.
     */
    @SuppressLint("MissingPermission") // Guarded by the permission check.
    private void refreshCells() {
        if (tm != null && Radio.granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            try {
                tm.requestCellInfoUpdate(getMainExecutor(), new TelephonyManager.CellInfoCallback() {
                    @Override
                    public void onCellInfo(List<CellInfo> cells) {
                        check(cells);
                    }

                    @Override
                    public void onError(int errorCode, Throwable detail) {
                        check(null);
                    }
                });
                return;
            } catch (SecurityException | IllegalStateException ignored) {
                // Fall back to the cached details.
            }
        }
        check(null);
    }

    /** Reads the network and applies the rules. Runs on the main thread. */
    private void check(List<CellInfo> fresh) {
        if (!running) return;
        Radio.Snapshot s = Radio.read(this, fresh);
        Set<String> allowed = Prefs.allowedPlmns(this, s.simPlmn);
        String now = s.oneLine();

        // Known towers: record a new visit when the serving tower changes.
        String tag = "";
        long t = SystemClock.elapsedRealtime();
        String key = s.servingKnown ? TowerBook.towerKey(s.servingPlmn, s.servingGen, s.servingArea, s.servingCell) : null;
        if (key != null && !key.equals(towerKey)) {
            double[] ll = lastLatLon();
            sighting = book().observe(s.servingPlmn, s.servingGen, s.servingArea, s.servingCell,
                    System.currentTimeMillis(), ll[0], ll[1]);
            if (sighting.newArea || sighting.newOperator) {
                tag = " [new tower, new area code]";
            } else if (sighting.newTower) {
                tag = " [new tower]";
            }
        }
        towerKey = key;
        if (key != null && lastLearnTick >= 0) book().addLearned(Math.min(t - lastLearnTick, MAX_LEARN_STEP_MS));
        lastLearnTick = t;

        String sig = s.signature();
        if (!sig.equals(lastSignature)) {
            lastSignature = sig;
            String where = Radio.lastLocation(this);
            EventLog.add(this, "INFO", "Now on: " + now + tag + (where.isEmpty() ? "" : " @ " + where));
            updateStatus(now);
        }
        requestFixIfStale(t);
        checkUnfamiliar(key, now, t);

        // Without a SIM, or with a SIM the network rejects (expired, deactivated), the phone only
        // "camps" on whatever tower it can hear for emergency calls, often a real 2G one. That is
        // normal, so the alarms below only apply when a working SIM is registered. A fake tower
        // accepts the phone, so the phone still counts as registered when one catches it.
        boolean working = s.hasSim && s.inService();

        // Rule 1: the phone fell back to 2G, which is what SMS blasters force.
        setAlert("2g", working && Prefs.alarmOn2g(this) && s.is2g(),
                "Phone dropped to 2G",
                "SMS blasters force phones onto 2G. Now on: " + now, now);

        // Rule 2: the network is not one the SIM belongs to (e.g. CelcomDigi SIM showing Maxis).
        String foreign = null;
        if (!allowed.isEmpty()) {
            for (String p : new String[] {s.regPlmn, s.servingPlmn}) {
                if (!p.isEmpty() && !allowed.contains(p)) foreign = p;
            }
        }
        if (working) {
            setAlert("plmn", foreign != null,
                    "Network changed to " + Plmn.pretty(foreign),
                    "Your SIM is " + Plmn.pretty(s.simPlmn) + " but the phone is on "
                            + Plmn.pretty(foreign) + ". Now on: " + now, now);
        } else {
            setAlert("plmn", false, "", "", now);
        }

        heartbeat(now);

        // Not an alarm: unusually strong 2G cells nearby are worth noting for a report. Only with a
        // working SIM, since without one this modem reports placeholder signal values.
        if (working) {
            long wall = System.currentTimeMillis();
            List<String> loud = new ArrayList<>();
            for (String n : s.strong2g) {
                Long seen = seenNeighbours.get(n);
                if (seen == null || wall - seen > NEIGHBOUR_REPEAT_MS) {
                    seenNeighbours.put(n, wall);
                    loud.add(n);
                }
            }
            if (!loud.isEmpty()) EventLog.add(this, "WARN", "Strong 2G cells nearby: " + String.join("; ", loud));
        }
        MainActivity.notifyChanged();
    }

    /** Applies the unfamiliar-tower rule and keeps the known-tower book saved. */
    private void checkUnfamiliar(String key, String now, long t) {
        long still = stillness.stillForMs(t);
        UnfamiliarRule.Event ev = rule.update(key, sighting, still, book().learnedMs(), t);
        if (ev == UnfamiliarRule.Event.ALERT) {
            boolean again = sighting.flag == TowerBook.SUSPECT;
            book().setFlag(key, TowerBook.SUSPECT);
            String title = again ? "Suspicious tower is back" : "Unfamiliar tower";
            String detail = again
                    ? "The phone is using tower " + describeKey(key) + " again, which raised an alert before."
                    : "After " + (still / 60_000) + " min in one place, the phone switched to 2G tower "
                            + describeKey(key) + ": never seen before, in an area code " + operatorOf(key)
                            + " has not used around you. SMS blasters look like this.";
            detail += " Now on: " + now;
            if (Prefs.unfamiliarAlert(this)) {
                raiseUnfamiliar(key, title, detail);
            } else {
                EventLog.add(this, "WARN", title + " (alert is off). " + detail);
            }
        } else if (ev == UnfamiliarRule.Event.NOTE) {
            EventLog.add(this, "WARN", "New tower while staying in one place: " + describeKey(key)
                    + (sighting.newArea || sighting.newOperator ? " (new area code, but not 2G)" : " (known area code)") + ".");
        }

        if (t - lastBookSave >= SAVE_BOOK_MS && book().isDirty()) {
            lastBookSave = t;
            saveBook();
        }
        towerStatus = towerSummary(key, still);
    }

    private String towerSummary(String key, long still) {
        TowerBook b = book();
        StringBuilder sb = new StringBuilder();
        long learnedMin = b.learnedMs() / 60_000;
        long warmMin = UnfamiliarRule.WARMUP_MS / 60_000;
        sb.append("Known towers: ").append(b.size());
        sb.append(learnedMin < warmMin ? " (learning " + learnedMin / 60 + "h " + learnedMin % 60 + "m of "
                + warmMin / 60 + "h; no alerts yet)" : "");
        for (Map.Entry<String, Set<Long>> e : b.areasByOperator().entrySet()) {
            sb.append("\n  ").append(Plmn.pretty(e.getKey())).append(" areas: ");
            List<String> codes = new ArrayList<>();
            for (Long a : e.getValue()) codes.add(String.valueOf(a));
            sb.append(codes.size() > 8 ? String.join(", ", codes.subList(0, 8)) + " +" + (codes.size() - 8) : String.join(", ", codes));
        }
        sb.append("\nMovement:   ").append(still < 0 ? "unknown (no recent location)"
                : still >= UnfamiliarRule.STILL_MS ? "still for " + still / 60_000 + " min" : "moving / just arrived");
        if (key != null) {
            TowerBook.Tower tw = b.get(key);
            sb.append("\nThis tower: ").append(describeKey(key));
            if (tw != null) {
                sb.append(tw.flag == TowerBook.SUSPECT ? " — SUSPICIOUS" : tw.flag == TowerBook.TRUSTED ? " — marked normal" : "");
                sb.append(", used ").append(tw.times).append(tw.times == 1 ? " time" : " times");
            }
        } else {
            sb.append("\nThis tower: unknown");
        }
        return sb.toString();
    }

    /** "50212|2|2189|24871" -> "502-12 Maxis, 2G area 2189, cell 24871". */
    static String describeKey(String key) {
        String[] p = key.split("\\|");
        if (p.length != 4) return key;
        return Plmn.pretty(p[0]) + ", " + p[1] + "G area " + p[2] + ", cell " + p[3];
    }

    private static String operatorOf(String key) {
        return Plmn.pretty(key.split("\\|")[0]);
    }

    private TowerBook book() {
        if (book == null) book = loadBook(this);
        return book;
    }

    static TowerBook loadBook(Context c) {
        File f = new File(c.getFilesDir(), TOWER_FILE);
        List<String> lines = new ArrayList<>();
        if (f.exists()) {
            try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                String l;
                while ((l = r.readLine()) != null) lines.add(l);
            } catch (IOException ignored) {
                // Start with what was read.
            }
        }
        return TowerBook.fromLines(lines);
    }

    private void saveBook() {
        File tmp = new File(getFilesDir(), TOWER_FILE + ".tmp");
        try (FileWriter w = new FileWriter(tmp, false)) {
            for (String l : book().toLines()) {
                w.write(l);
                w.write('\n');
            }
        } catch (IOException e) {
            return;
        }
        if (tmp.renameTo(new File(getFilesDir(), TOWER_FILE))) book().markSaved();
    }

    /** Deletes the saved towers while monitoring is off. */
    static void forgetSavedTowers(Context c) {
        //noinspection ResultOfMethodCallIgnored
        new File(c.getFilesDir(), TOWER_FILE).delete();
        towerStatus = "";
    }

    private double[] lastLatLon() {
        Location l = Radio.lastKnown(this);
        return l == null ? new double[] {Double.NaN, Double.NaN} : new double[] {l.getLatitude(), l.getLongitude()};
    }

    /** Writes a "still watching" line every 30 minutes, so the log proves monitoring kept running. */
    private void heartbeat(String now) {
        long t = SystemClock.elapsedRealtime();
        if (t - lastHeartbeat < HEARTBEAT_MS) return;
        lastHeartbeat = t;
        String battery = "";
        BatteryManager bm = getSystemService(BatteryManager.class);
        if (bm != null) {
            int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            battery = " (battery " + pct + "%" + (bm.isCharging() ? ", charging" : "") + ")";
        }
        long still = stillness.stillForMs(t);
        EventLog.add(this, "INFO", "Still watching" + battery + ", " + book().size() + " known towers, "
                + (still < 0 ? "movement unknown" : "still for " + still / 60_000 + " min") + ". Now on: " + now);
    }

    /** Raises an alert when a condition starts, and logs when it clears. */
    private void setAlert(String key, boolean active, String title, String detail, String now) {
        if (active) {
            if (activeAlerts.add(key)) raise(title, detail);
        } else if (activeAlerts.remove(key)) {
            EventLog.add(this, "INFO", "Cleared (" + key + "). Now on: " + now);
        }
    }

    // ---- SMS burst ----------------------------------------------------------------------------

    private void registerSms() {
        if (!Prefs.smsBurst(this) || !Radio.granted(this, Manifest.permission.RECEIVE_SMS)) return;
        smsReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
                if (parts == null || parts.length == 0) return;
                StringBuilder body = new StringBuilder();
                for (SmsMessage m : parts) body.append(m.getMessageBody());
                onSms(parts[0].getOriginatingAddress(), body.toString());
            }
        };
        IntentFilter f = new IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION);
        // SMS_RECEIVED is a protected broadcast: only the system can send it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(smsReceiver, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(smsReceiver, f);
        }
    }

    private void onSms(String from, String body) {
        String sender = from == null ? "unknown" : from;
        String snippet = body.length() > 80 ? body.substring(0, 80) + "…" : body;
        Radio.Snapshot s = Radio.read(this);
        EventLog.add(this, "INFO", "SMS from " + sender + ": " + snippet + " | Network: " + s.oneLine());

        long t = System.currentTimeMillis();
        smsTimes.addLast(t);
        smsSenders.addLast(sender);
        while (!smsTimes.isEmpty() && t - smsTimes.peekFirst() > SMS_WINDOW_MS) {
            smsTimes.removeFirst();
            smsSenders.removeFirst();
        }
        if (smsTimes.size() >= SMS_BURST && t - lastSmsAlarm > SMS_WINDOW_MS) {
            lastSmsAlarm = t;
            Set<String> senders = new LinkedHashSet<>(smsSenders);
            raise("Burst of SMS", smsTimes.size() + " messages in 3 minutes from " + String.join(", ", senders)
                    + ". Network: " + s.oneLine());
        }
    }

    // ---- Alerts -------------------------------------------------------------------------------

    private void raise(String title, String detail) {
        String where = Radio.lastLocation(this);
        EventLog.add(this, "ALERT", title + ". " + detail + (where.isEmpty() ? "" : " Location: " + where));
        logFreshLocation();

        Notification n = new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("⚠ " + title)
                .setContentText(detail)
                .setStyle(new Notification.BigTextStyle().bigText(detail))
                .setContentIntent(openApp())
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .addAction(new Notification.Action.Builder(null, "Silence", serviceIntent(ACTION_SILENCE, 1)).build())
                .build();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_ALERT, n);
        playSound();
    }

    /** Experimental unfamiliar-tower alert: vibration and notification; sound only if turned on. */
    private void raiseUnfamiliar(String key, String title, String detail) {
        String where = Radio.lastLocation(this);
        EventLog.add(this, "ALERT", title + ". " + detail + (where.isEmpty() ? "" : " Location: " + where));
        logFreshLocation();

        Intent normal = new Intent(this, MonitorService.class).setAction(ACTION_MARK_NORMAL).putExtra(EXTRA_TOWER, key);
        PendingIntent normalPi = PendingIntent.getService(this, 100, normal,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH_UNFAMILIAR)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("⚠ " + title)
                .setContentText(detail)
                .setStyle(new Notification.BigTextStyle().bigText(detail))
                .setContentIntent(openApp())
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .addAction(new Notification.Action.Builder(null, "This is normal", normalPi).build());
        boolean sound = Prefs.unfamiliarSound(this);
        if (sound) b.addAction(new Notification.Action.Builder(null, "Silence", serviceIntent(ACTION_SILENCE, 1)).build());
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_UNFAMILIAR, b.build());
        if (sound) {
            playSound();
        } else {
            vibrate(new long[] {0, 400, 250, 400, 250, 400});
        }
    }

    @SuppressLint("MissingPermission") // Guarded by the permission check.
    private void startLocationUpdates() {
        if (!Radio.granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) return;
        LocationManager lm = getSystemService(LocationManager.class);
        if (lm == null) return;
        String provider = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(LocationManager.FUSED_PROVIDER)
                && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
            provider = LocationManager.FUSED_PROVIDER;
        } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            provider = LocationManager.NETWORK_PROVIDER;
        } else if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            provider = LocationManager.GPS_PROVIDER;
        }
        if (provider == null) return;
        Location seed = Radio.lastKnown(this);
        if (seed != null) feedStillness(seed);
        // Fixes keep the log's location fresh and tell whether the phone is staying in one place.
        locationListener = new LocationListener() {
            @Override
            public void onLocationChanged(Location location) {
                feedStillness(location);
            }

            @Override
            public void onProviderEnabled(String p) {}

            @Override
            public void onProviderDisabled(String p) {}

            @Override
            @SuppressWarnings("deprecation")
            public void onStatusChanged(String p, int status, Bundle extras) {}
        };
        try {
            // Minimum distance 0: fixes keep coming while still, so "still" and "no location" differ.
            lm.requestLocationUpdates(provider, LOCATION_INTERVAL_MS, 0f, locationListener, Looper.getMainLooper());
        } catch (SecurityException | IllegalArgumentException e) {
            locationListener = null;
        }
    }

    /**
     * Field logs showed location updates pausing for 20 to 30 minutes while out, which left
     * "staying still" unknown. When the newest fix is stale, ask for one now: the usual provider
     * first, then GPS if that gives nothing.
     */
    @SuppressLint("MissingPermission") // Guarded by the permission check.
    private void requestFixIfStale(long t) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                || !Radio.granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) return;
        long last = stillness.lastFixAt();
        if ((last >= 0 && t - last < FIX_STALE_MS) || t - lastFixRequest < FIX_STALE_MS) return;
        lastFixRequest = t;
        LocationManager lm = getSystemService(LocationManager.class);
        if (lm == null || !lm.isLocationEnabled()) return;
        String first = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(LocationManager.FUSED_PROVIDER)
                && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
            first = LocationManager.FUSED_PROVIDER;
        } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            first = LocationManager.NETWORK_PROVIDER;
        }
        boolean gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        try {
            if (first != null) {
                lm.getCurrentLocation(first, null, getMainExecutor(), loc -> {
                    if (loc != null) {
                        feedStillness(loc);
                    } else if (gps) {
                        requestGpsFix(lm);
                    }
                });
            } else if (gps) {
                requestGpsFix(lm);
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
            // Movement stays unknown; no unfamiliar-tower alerts until a fix arrives.
        }
    }

    @SuppressLint("MissingPermission") // Only called after the permission check.
    private void requestGpsFix(LocationManager lm) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            lm.getCurrentLocation(LocationManager.GPS_PROVIDER, null, getMainExecutor(), loc -> {
                if (loc != null) feedStillness(loc);
            });
        } catch (SecurityException | IllegalArgumentException ignored) {
            // No fix this time.
        }
    }

    private void feedStillness(Location l) {
        stillness.onFix(l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : Stillness.MAX_ACCURACY_M,
                l.getElapsedRealtimeNanos() / 1_000_000L);
    }

    private void stopLocationUpdates() {
        if (locationListener == null) return;
        LocationManager lm = getSystemService(LocationManager.class);
        if (lm != null) lm.removeUpdates(locationListener);
        locationListener = null;
    }

    /** Asks for a current fix so the log has a precise place for the report. */
    @SuppressLint("MissingPermission") // Guarded by the permission check.
    private void logFreshLocation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                || !Radio.granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) return;
        LocationManager lm = getSystemService(LocationManager.class);
        if (lm == null || !lm.isLocationEnabled()) return;
        String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;
        try {
            lm.getCurrentLocation(provider, null, getMainExecutor(), loc -> {
                if (loc != null) {
                    feedStillness(loc);
                    EventLog.add(this, "INFO", "Location at alert: " + Radio.formatLocation(loc));
                }
            });
        } catch (SecurityException | IllegalArgumentException ignored) {
            // The last known location was already logged.
        }
    }

    private void playSound() {
        stopSound();
        Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        ringtone = RingtoneManager.getRingtone(this, uri);
        if (ringtone != null) {
            ringtone.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            ringtone.setLooping(true);
            ringtone.play();
        }
        vibrate(new long[] {0, 800, 400, 800, 400, 800, 400, 800});
        handler.removeCallbacks(silence);
        handler.postDelayed(silence, SOUND_MS);
    }

    private void vibrate(long[] pattern) {
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(pattern, -1));
    }

    private void stopSound() {
        handler.removeCallbacks(silence);
        if (ringtone != null) {
            ringtone.stop();
            ringtone = null;
        }
    }

    // ---- Notifications ------------------------------------------------------------------------

    static void createChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel status = new NotificationChannel(CH_STATUS, "Monitoring status",
                NotificationManager.IMPORTANCE_LOW);
        status.setDescription("Shown while Tower Watch is watching the network.");
        NotificationChannel alerts = new NotificationChannel(CH_ALERT, "Fake tower alerts",
                NotificationManager.IMPORTANCE_HIGH);
        alerts.setDescription("Signs of a fake cell tower or SMS blaster.");
        alerts.enableVibration(true);
        NotificationChannel unfamiliar = new NotificationChannel(CH_UNFAMILIAR, "Unfamiliar tower alerts (experimental)",
                NotificationManager.IMPORTANCE_HIGH);
        unfamiliar.setDescription("The phone switched to a tower it has never seen, while staying in one place.");
        unfamiliar.enableVibration(false); // The service vibrates its own pattern.
        unfamiliar.setSound(null, null);
        nm.deleteNotificationChannel("nosim"); // Replaced in version 1.3.
        nm.createNotificationChannel(status);
        nm.createNotificationChannel(alerts);
        nm.createNotificationChannel(unfamiliar);
    }

    private Notification statusNotification(String text) {
        return new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Tower Watch is on")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp())
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", serviceIntent(ACTION_STOP, 2)).build())
                .build();
    }

    /** Returns false if Android refuses to run the service in the foreground right now. */
    private boolean goForeground(String text) {
        Notification n = statusNotification(text);
        try {
            startForeground(NOTIF_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Asks the user to reopen the app. Android only lets a location service start while the app
     * is on screen, so after a restart or an update monitoring resumes when this is tapped.
     */
    static void showResumeNotice(Context c, String text) {
        createChannels(c);
        Intent i = new Intent(c, MainActivity.class)
                .putExtra(MainActivity.EXTRA_RESUME, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 3, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CH_ALERT)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Tower Watch is paused")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_RESUME, n);
    }

    private void updateStatus(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_STATUS, statusNotification(text));
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent serviceIntent(String action, int requestCode) {
        Intent i = new Intent(this, MonitorService.class).setAction(action);
        return PendingIntent.getService(this, requestCode, i, PendingIntent.FLAG_IMMUTABLE);
    }
}
