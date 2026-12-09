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
    static final String ACTION_RESET_NOSIM = "app.towerwatch.RESET_NOSIM";
    private static final String EXTRA_PLMN = "plmn";

    private static final String CH_STATUS = "status";
    private static final String CH_ALERT = "alerts";
    private static final String CH_NOSIM = "nosim";
    private static final int NOTIF_STATUS = 1;
    private static final int NOTIF_ALERT = 2;
    private static final int NOTIF_RESUME = 3;
    private static final int NOTIF_NOSIM = 4;

    private static final long POLL_MS = 5_000;
    private static final long SOUND_MS = 30_000;
    private static final long SMS_WINDOW_MS = 3 * 60_000;
    private static final int SMS_BURST = 3;
    private static final long NEIGHBOUR_REPEAT_MS = 60 * 60_000;
    private static final long HEARTBEAT_MS = 30 * 60_000;
    private static final long SAVE_LEARNED_MS = 60_000;
    private static final long LOCATION_INTERVAL_MS = 60_000;
    private static final float LOCATION_MIN_METRES = 25f;

    static volatile boolean running;

    private Handler handler;
    private TelephonyManager tm;
    private Object telephonyListener;
    private BroadcastReceiver smsReceiver;
    private PowerManager.WakeLock wakeLock;
    private Ringtone ringtone;

    private String lastSignature = "";
    private final NoSimWatch noSim = new NoSimWatch();
    private String lastLearned;
    private long lastLearnedSave;
    private long lastHeartbeat;
    private LocationListener locationListener;
    private final Set<String> activeAlerts = new HashSet<>();
    private final Map<String, Long> seenNeighbours = new HashMap<>();
    private final ArrayDeque<Long> smsTimes = new ArrayDeque<>();
    private final ArrayDeque<String> smsSenders = new ArrayDeque<>();
    private long lastSmsAlarm;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            check();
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
            String plmn = intent.getStringExtra(EXTRA_PLMN);
            if (plmn != null) {
                Prefs.addNoSimMarkedNormal(this, plmn);
                EventLog.add(this, "INFO", Plmn.pretty(plmn) + " marked as normal: no more no-SIM alerts for it.");
            }
            stopSound();
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(NOTIF_NOSIM);
            if (!running) {
                stopSelf();
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }
        if (ACTION_RESET_NOSIM.equals(action)) {
            noSim.reset();
            lastLearned = null;
            EventLog.add(this, "INFO", "No-SIM learning reset: learning the normal network again.");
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
        if (wasRunning) Prefs.setNoSimLearned(this, noSim.snapshot());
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
        noSim.load(Prefs.noSimLearned(this));
        lastLearned = noSim.learned();
        lastLearnedSave = SystemClock.elapsedRealtime();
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
                check();
            }

            @Override
            public void onCellInfoChanged(List<CellInfo> cellInfo) {
                check();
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
            check();
        }

        @Override
        public void onCellInfoChanged(List<CellInfo> cellInfo) {
            check();
        }
    }

    /** Reads the network and applies the rules. Runs on the main thread. */
    private void check() {
        if (!running) return;
        Radio.Snapshot s = Radio.read(this);
        Set<String> allowed = Prefs.allowedPlmns(this, s.simPlmn);
        String now = s.oneLine();

        String sig = s.signature();
        if (!sig.equals(lastSignature)) {
            lastSignature = sig;
            String where = Radio.lastLocation(this);
            EventLog.add(this, "INFO", "Now on: " + now + (where.isEmpty() ? "" : " @ " + where));
            updateStatus(now);
        }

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

        // Experimental: without a working SIM, watch for a switch to another operator's network.
        if (working) {
            noSim.clearTransient();
        } else {
            checkNoSim(s, now);
        }
        heartbeat(now);

        // Not an alarm: unusually strong 2G cells nearby are worth noting for a report. Only with a
        // working SIM, since without one this modem reports placeholder signal values.
        if (working) {
            long t = System.currentTimeMillis();
            List<String> fresh = new ArrayList<>();
            for (String n : s.strong2g) {
                Long seen = seenNeighbours.get(n);
                if (seen == null || t - seen > NEIGHBOUR_REPEAT_MS) {
                    seenNeighbours.put(n, t);
                    fresh.add(n);
                }
            }
            if (!fresh.isEmpty()) EventLog.add(this, "WARN", "Strong 2G cells nearby: " + String.join("; ", fresh));
        }
        MainActivity.notifyChanged();
    }

    private void checkNoSim(Radio.Snapshot s, String now) {
        String plmn = !s.servingPlmn.isEmpty() ? s.servingPlmn : s.regPlmn;
        long t = SystemClock.elapsedRealtime();
        Set<String> extra = Prefs.noSimExtraNormal(this);
        NoSimWatch.Event e = noSim.update(plmn, t, extra);

        String learned = noSim.learned();
        if (learned != null && !learned.equals(lastLearned)) {
            lastLearned = learned;
            EventLog.add(this, "INFO", "No SIM: learned the normal network: " + Plmn.pretty(learned) + ".");
        }
        if (t - lastLearnedSave >= SAVE_LEARNED_MS) {
            lastLearnedSave = t;
            Prefs.setNoSimLearned(this, noSim.snapshot());
        }

        if (e == NoSimWatch.Event.ALERT) {
            Set<String> normal = noSim.normal(extra);
            String detail = "Without a SIM this phone normally listens to " + Plmn.join(normal)
                    + ", but it switched to " + Plmn.pretty(plmn) + ". This can be a fake tower. Now on: " + now;
            if (Prefs.noSimAlert(this)) {
                raiseNoSim(plmn, "Network changed to " + Plmn.pretty(plmn), detail);
            } else {
                EventLog.add(this, "WARN", "No SIM: network changed to " + Plmn.pretty(plmn)
                        + " (experimental alert is off). " + detail);
            }
        } else if (e == NoSimWatch.Event.BACK_TO_NORMAL) {
            EventLog.add(this, "INFO", "No SIM: back on the normal network " + Plmn.pretty(plmn) + ".");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(NOTIF_NOSIM);
        }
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
        EventLog.add(this, "INFO", "Still watching" + battery + ". Now on: " + now);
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

    /** Experimental no-SIM alert: vibration and notification; sound only if the user turned it on. */
    private void raiseNoSim(String plmn, String title, String detail) {
        String where = Radio.lastLocation(this);
        EventLog.add(this, "ALERT", "No SIM: " + title + ". " + detail + (where.isEmpty() ? "" : " Location: " + where));
        logFreshLocation();

        Intent normal = new Intent(this, MonitorService.class).setAction(ACTION_MARK_NORMAL).putExtra(EXTRA_PLMN, plmn);
        PendingIntent normalPi = PendingIntent.getService(this, 100 + Math.abs(plmn.hashCode() % 1000), normal,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH_NOSIM)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("⚠ " + title + " (no SIM)")
                .setContentText(detail)
                .setStyle(new Notification.BigTextStyle().bigText(detail))
                .setContentIntent(openApp())
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .addAction(new Notification.Action.Builder(null, "This is normal", normalPi).build());
        boolean sound = Prefs.noSimSound(this);
        if (sound) b.addAction(new Notification.Action.Builder(null, "Silence", serviceIntent(ACTION_SILENCE, 1)).build());
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_NOSIM, b.build());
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
        // Only keeps the last known location fresh for the log; the fixes themselves are not used.
        locationListener = new LocationListener() {
            @Override
            public void onLocationChanged(Location location) {}

            @Override
            public void onProviderEnabled(String p) {}

            @Override
            public void onProviderDisabled(String p) {}

            @Override
            @SuppressWarnings("deprecation")
            public void onStatusChanged(String p, int status, Bundle extras) {}
        };
        try {
            lm.requestLocationUpdates(provider, LOCATION_INTERVAL_MS, LOCATION_MIN_METRES, locationListener,
                    Looper.getMainLooper());
        } catch (SecurityException | IllegalArgumentException e) {
            locationListener = null;
        }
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
                if (loc != null) EventLog.add(this, "INFO", "Location at alert: " + Radio.formatLocation(loc));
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
        NotificationChannel noSim = new NotificationChannel(CH_NOSIM, "Experimental no-SIM alerts",
                NotificationManager.IMPORTANCE_HIGH);
        noSim.setDescription("Without a working SIM: the phone switched to a different network operator.");
        noSim.enableVibration(false); // The service vibrates its own pattern.
        noSim.setSound(null, null);
        nm.createNotificationChannel(status);
        nm.createNotificationChannel(alerts);
        nm.createNotificationChannel(noSim);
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
