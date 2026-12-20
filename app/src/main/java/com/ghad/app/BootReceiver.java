package com.ghad.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

/** Restores protection after a reboot: schedule-aware, honouring auto-start. */
public final class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        Context app = context.getApplicationContext();
        boolean scheduled = Schedule.enabled(app);
        if (scheduled) {
            Schedule.armNext(app);
        }
        if (!Prefs.isAutostart(app)) {
            return;
        }
        boolean shouldStart = scheduled ? Schedule.inWindow(app) : Prefs.isDesired(app);
        if (!shouldStart) {
            return;
        }
        if (VpnService.prepare(app) != null) {
            if (!scheduled) {
                Prefs.setDesired(app, false);
            }
            return;
        }
        try {
            Intent i = new Intent(app, GhadVpnService.class)
                    .setAction(GhadVpnService.ACTION_START);
            app.startForegroundService(i);
        } catch (Exception ignored) {
            // Best effort; the user can re-enable from the app.
        }
    }
}
