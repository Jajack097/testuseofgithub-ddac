package app.towerwatch;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
    static final String EXTRA_RESUME = "app.towerwatch.RESUME";
    private static final int REQ_PERMS = 1;
    private static final int LOG_LINES_SHOWN = 300;
    private static final int LOG_LINES_SHARED = 1000;

    private static volatile WeakReference<MainActivity> current = new WeakReference<>(null);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView warnings;
    private TextView log;
    private Button startStop;
    private EditText allowedInput;
    private TextView noSimInfo;
    private String pendingAction;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 3000);
        }
    };

    /** Called by the service and the log so the screen stays current. */
    static void notifyChanged() {
        MainActivity a = current.get();
        if (a != null) a.runOnUiThread(a::refresh);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        handleResume(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleResume(intent);
    }

    /** Opened from the "tap to resume" notification after a restart or update. */
    private void handleResume(Intent intent) {
        if (intent != null && intent.getBooleanExtra(EXTRA_RESUME, false) && !MonitorService.running) {
            intent.removeExtra(EXTRA_RESUME);
            withPermissions(null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        current = new WeakReference<>(this);
        allowedInput.setText(Prefs.customAllowed(this));
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        current = new WeakReference<>(null);
        handler.removeCallbacks(tick);
        super.onPause();
    }

    // ---- UI -----------------------------------------------------------------------------------

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView intro = text("Alarms when this phone shows the signs of a fake cell tower / SMS blaster: "
                + "dropping to 2G, switching to a network that is not your SIM's, or a burst of SMS.", 14);
        root.addView(intro);

        status = text("", 15);
        status.setTypeface(Typeface.MONOSPACE);
        status.setPadding(0, dp(12), 0, dp(4));
        root.addView(status);

        warnings = text("", 14);
        warnings.setTextColor(Color.rgb(0xB0, 0x30, 0x00));
        root.addView(warnings);

        startStop = button("Start monitoring", v -> {
            if (MonitorService.running) {
                Prefs.setWantMonitoring(this, false);
                stopService(new Intent(this, MonitorService.class));
                handler.postDelayed(this::refresh, 300);
            } else {
                withPermissions(null);
            }
        });
        root.addView(startStop);

        LinearLayout row = new LinearLayout(this);
        row.addView(button("Test alarm", v -> withPermissions(MonitorService.ACTION_TEST)), weight());
        row.addView(button("Silence", v -> {
            if (MonitorService.running) {
                startService(new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_SILENCE));
            }
        }), weight());
        root.addView(row);

        root.addView(header("Settings"));
        CheckBox cb2g = new CheckBox(this);
        cb2g.setText("Alarm when the phone drops to 2G");
        cb2g.setChecked(Prefs.alarmOn2g(this));
        cb2g.setOnCheckedChangeListener((b, on) -> Prefs.setAlarmOn2g(this, on));
        root.addView(cb2g);

        CheckBox cbSms = new CheckBox(this);
        cbSms.setText("Alarm on a burst of 3+ SMS within 3 minutes (needs SMS permission; applies on next start)");
        cbSms.setChecked(Prefs.smsBurst(this));
        cbSms.setOnCheckedChangeListener((b, on) -> Prefs.setSmsBurst(this, on));
        root.addView(cbSms);

        root.addView(header("Without a working SIM (experimental)"));
        root.addView(text("The phone learns which operator it normally listens to without a SIM (about 10 minutes "
                + "in one network), then alerts if it switches to a different operator for 15 seconds or more. "
                + "Changing towers within the same operator is ignored.", 13));
        CheckBox cbNoSim = new CheckBox(this);
        cbNoSim.setText("Vibrate when the phone switches to a different network operator");
        cbNoSim.setChecked(Prefs.noSimAlert(this));
        cbNoSim.setOnCheckedChangeListener((b, on) -> Prefs.setNoSimAlert(this, on));
        root.addView(cbNoSim);
        CheckBox cbNoSimSound = new CheckBox(this);
        cbNoSimSound.setText("Also play the alarm sound");
        cbNoSimSound.setChecked(Prefs.noSimSound(this));
        cbNoSimSound.setOnCheckedChangeListener((b, on) -> Prefs.setNoSimSound(this, on));
        root.addView(cbNoSimSound);
        noSimInfo = text("", 13);
        noSimInfo.setTypeface(Typeface.MONOSPACE);
        root.addView(noSimInfo);
        root.addView(button("Reset learned networks", v -> {
            Prefs.resetNoSim(this);
            if (MonitorService.running) {
                startService(new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_RESET_NOSIM));
            }
            toast("Learning the normal network again.");
            refresh();
        }));

        root.addView(header("Expected networks"));
        root.addView(text("Expected networks (leave empty to use your SIM's operator). Example: 502-13, 502-16, 502-19", 13));
        allowedInput = new EditText(this);
        allowedInput.setInputType(InputType.TYPE_CLASS_TEXT);
        allowedInput.setSingleLine(true);
        root.addView(allowedInput);
        root.addView(button("Save expected networks", v -> {
            Prefs.setCustomAllowed(this, allowedInput.getText().toString());
            toast("Saved");
            refresh();
        }));
        root.addView(button("Allow running in background (battery settings)", v -> openBatterySettings()));

        root.addView(header("Event log (newest first)"));
        LinearLayout logRow = new LinearLayout(this);
        logRow.addView(button("Share log", v -> shareLog()), weight());
        logRow.addView(button("Clear log", v -> EventLog.clear(this)), weight());
        root.addView(logRow);

        log = text("", 12);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        root.addView(log);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        return scroll;
    }

    private void refresh() {
        Radio.Snapshot s = Radio.read(this);
        Set<String> allowed = Prefs.allowedPlmns(this, s.simPlmn);

        StringBuilder sb = new StringBuilder();
        sb.append("Monitoring: ").append(MonitorService.running ? "ON" : "OFF").append('\n');
        sb.append("SIM:       ").append(s.hasSim ? Plmn.pretty(s.simPlmn) + " " + s.simName : "none").append('\n');
        sb.append("Service:   ").append(s.serviceName()).append('\n');
        sb.append("Network:   ").append(s.regPlmn.isEmpty() ? "none" : Plmn.pretty(s.regPlmn))
                .append(s.regName.isEmpty() ? "" : " \"" + s.regName + "\"").append('\n');
        sb.append("Type:      ").append(Radio.netTypeName(s.netType)).append(s.is2g() ? "  ⚠ 2G" : "").append('\n');
        sb.append("Cell:      ").append(s.servingRat.isEmpty() ? "unknown" : s.servingRat + " " + s.servingId);
        sb.append('\n').append("Expected:  ").append(allowed.isEmpty() ? "any (no SIM)" : Plmn.join(allowed));
        status.setText(sb.toString());

        List<String> w = new ArrayList<>();
        if (!s.locationPermission || !s.phonePermission) w.add("• Permissions missing: tap Start monitoring to grant them.");
        if (!s.locationOn) w.add("• Location is off. Android hides cell tower details unless Location is on.");
        if (!s.hasSim) {
            w.add("• No SIM: the main alarms are paused. Without a SIM the phone only listens to towers for "
                    + "emergency calls (often on 2G), which is normal. Insert a working SIM for full checks, or "
                    + "turn on the experimental no-SIM alert below.");
        } else if (!s.inService()) {
            w.add("• The network has not accepted this SIM (expired, deactivated or no signal), so the phone "
                    + "has emergency service only. Alarms are paused until it registers.");
        }
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
            w.add("• Battery optimisation is on; Samsung may stop the app in the background.");
        }
        warnings.setText(String.join("\n", w));
        warnings.setVisibility(w.isEmpty() ? View.GONE : View.VISIBLE);

        Map<String, Long> learnedMap = Prefs.noSimLearned(this);
        String learned = NoSimWatch.learned(learnedMap);
        Set<String> marked = Prefs.noSimMarkedNormal(this);
        StringBuilder ns = new StringBuilder();
        if (learned != null) {
            ns.append("Normal network: ").append(Plmn.pretty(learned)).append(" (learned)");
        } else {
            long min = NoSimWatch.progressMs(learnedMap) / 60_000;
            ns.append("Learning the normal network: ").append(min).append(" of ")
                    .append(NoSimWatch.LEARN_MS / 60_000).append(" minutes");
        }
        if (!marked.isEmpty()) ns.append("\nMarked normal: ").append(Plmn.join(marked));
        noSimInfo.setText(ns.toString());

        startStop.setText(MonitorService.running ? "Stop monitoring" : "Start monitoring");

        List<String> lines = EventLog.read(this);
        StringBuilder lb = new StringBuilder();
        for (int i = lines.size() - 1, n = 0; i >= 0 && n < LOG_LINES_SHOWN; i--, n++) {
            lb.append(lines.get(i)).append('\n');
        }
        log.setText(lb.length() == 0 ? "(empty)" : lb.toString());
    }

    // ---- Actions ------------------------------------------------------------------------------

    /** Asks for what the service needs, then starts it (optionally with an action). */
    private void withPermissions(String action) {
        List<String> need = new ArrayList<>();
        for (String p : requiredPermissions()) {
            if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        if (need.isEmpty()) {
            startMonitor(action);
        } else {
            pendingAction = action;
            requestPermissions(need.toArray(new String[0]), REQ_PERMS);
        }
    }

    private List<String> requiredPermissions() {
        List<String> p = new ArrayList<>();
        p.add(Manifest.permission.ACCESS_FINE_LOCATION);
        p.add(Manifest.permission.READ_PHONE_STATE);
        if (Prefs.smsBurst(this)) p.add(Manifest.permission.RECEIVE_SMS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) p.add(Manifest.permission.POST_NOTIFICATIONS);
        return p;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        if (Radio.granted(this, Manifest.permission.ACCESS_FINE_LOCATION)
                && Radio.granted(this, Manifest.permission.READ_PHONE_STATE)) {
            startMonitor(pendingAction);
        } else {
            toast("Location and Phone permissions are required to read cell tower details.");
        }
        pendingAction = null;
    }

    private void startMonitor(String action) {
        Intent i = new Intent(this, MonitorService.class);
        if (action != null) i.setAction(action);
        startForegroundService(i);
        handler.postDelayed(this::refresh, 500);
    }

    @SuppressLint("BatteryLife") // A personal safety tool that must keep running; the user confirms.
    private void openBatterySettings() {
        PowerManager pm = getSystemService(PowerManager.class);
        Intent i;
        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
            i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
        } else {
            i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
        }
        try {
            startActivity(i);
        } catch (RuntimeException e) {
            toast("Open Settings › Apps › Tower Watch › Battery and choose Unrestricted.");
        }
    }

    private void shareLog() {
        List<String> lines = EventLog.read(this);
        if (lines.isEmpty()) {
            toast("The log is empty.");
            return;
        }
        List<String> tail = lines.subList(Math.max(0, lines.size() - LOG_LINES_SHARED), lines.size());
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Tower Watch log")
                .putExtra(Intent.EXTRA_TEXT, String.join("\n", tail));
        startActivity(Intent.createChooser(send, "Share log"));
    }

    // ---- Helpers ------------------------------------------------------------------------------

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private TextView header(String s) {
        TextView t = text(s, 18);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(4));
        return t;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
