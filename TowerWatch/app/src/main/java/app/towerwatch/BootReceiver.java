package app.towerwatch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * After the phone restarts or the app is updated, reminds the user to resume monitoring.
 * Android does not let a location service start by itself in the background, so it cannot
 * simply restart; tapping the notification reopens the app, which resumes it.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (!Prefs.wantMonitoring(c)) return;
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action);
        EventLog.add(c, "WARN", (boot ? "Phone restarted" : "App updated")
                + ": monitoring paused until Tower Watch is opened again.");
        MonitorService.showResumeNotice(c, (boot ? "The phone restarted" : "Tower Watch was updated")
                + ". Tap to resume watching the network.");
    }
}
