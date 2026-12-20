package com.ghad.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.util.Log;

/** Fires at the scheduled start / end of the protection window. */
public final class ScheduleReceiver extends BroadcastReceiver {

    public static final String ACTION_START = "com.ghad.app.action.SCHED_START";
    public static final String ACTION_END = "com.ghad.app.action.SCHED_END";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        Context app = context.getApplicationContext();
        String action = intent.getAction();
        if (ACTION_START.equals(action)) {
            if (!Prefs.isScheduleEnabled(app)) {
                return;
            }
            if (VpnService.prepare(app) == null) {
                try {
                    Intent i = new Intent(app, GhadVpnService.class)
                            .setAction(GhadVpnService.ACTION_START);
                    app.startForegroundService(i);
                } catch (Exception e) {
                    Log.w("GhadSchedule", "schedule start could not launch the filter", e);
                }
            }
            // Arm the end of this window next.
            Schedule.armNext(app);
        } else if (ACTION_END.equals(action)) {
            try {
                Intent i = new Intent(app, GhadVpnService.class)
                        .setAction(GhadVpnService.ACTION_STOP);
                app.startService(i);
            } catch (Exception ignored) {
            }
            // Arm tomorrow's start next.
            Schedule.armNext(app);
        }
    }
}
