package com.ghad.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import android.app.admin.DevicePolicyManager;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Single calm, scrollable settings page: Protection, Verse Reminder, System.
 * Nothing decorative — only rows that change behaviour.
 */
public final class SettingsActivity extends Activity {

    private static final int REQ_VPN = 201;

    private Switch swSafesearch;
    private Switch swAutostart;
    private Switch swAudio;
    private Switch swAutoweekly;
    private Switch swApplock;
    private Switch swSchedule;
    private TextView valCooldown;
    private TextView valBlocklist;
    private TextView valSchedStart;
    private TextView valSchedEnd;
    private TextView valReciter;
    private TextView valVpn;
    private TextView valOverlay;
    private TextView valNotif;
    private TextView valBattery;
    private TextView valApplock;
    private TextView valAdmin;
    private View rowSchedStart;
    private View rowSchedEnd;
    private boolean ignore;
    private boolean askedExactAlarm;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        swSafesearch = findViewById(R.id.sw_safesearch);
        swAutostart = findViewById(R.id.sw_autostart);
        swAudio = findViewById(R.id.sw_audio);
        swAutoweekly = findViewById(R.id.sw_autoweekly);
        swApplock = findViewById(R.id.sw_applock);
        swSchedule = findViewById(R.id.sw_schedule);
        valCooldown = findViewById(R.id.val_cooldown);
        valBlocklist = findViewById(R.id.val_blocklist);
        valSchedStart = findViewById(R.id.val_sched_start);
        valSchedEnd = findViewById(R.id.val_sched_end);
        valReciter = findViewById(R.id.val_reciter);
        valVpn = findViewById(R.id.val_p_vpn);
        valOverlay = findViewById(R.id.val_p_overlay);
        valNotif = findViewById(R.id.val_p_notif);
        valBattery = findViewById(R.id.val_p_battery);
        valApplock = findViewById(R.id.val_p_applock);
        valAdmin = findViewById(R.id.val_p_admin);
        rowSchedStart = findViewById(R.id.row_sched_start);
        rowSchedEnd = findViewById(R.id.row_sched_end);

        findViewById(R.id.btn_back).setOnClickListener(v -> finishWithFade());

        // --- Protection -------------------------------------------------
        swSafesearch.setOnCheckedChangeListener((b, v) -> Prefs.setSafeSearch(this, v));
        swAutostart.setOnCheckedChangeListener((b, v) -> Prefs.setAutostart(this, v));

        findViewById(R.id.row_cooldown).setOnClickListener(v -> showCooldownDialog());

        findViewById(R.id.row_customlist).setOnClickListener(v ->
                startActivity(new Intent(this, CustomListActivity.class)));

        findViewById(R.id.row_update).setOnClickListener(v -> doUpdate());

        swAutoweekly.setOnCheckedChangeListener((b, v) -> Prefs.setAutoWeekly(this, v));

        swApplock.setOnCheckedChangeListener((b, v) -> {
            if (ignore) {
                return; // refresh() is only syncing state, not a user action
            }
            Prefs.setAppLockEnabled(this, v);
            if (v && !isAppLockServiceEnabled()) {
                Prefs.grantAppLockGrace(this);
                Toast.makeText(this, "Now enable Ghad in the Accessibility list",
                        Toast.LENGTH_LONG).show();
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception ignored) {
                }
            }
        });

        swSchedule.setOnCheckedChangeListener((b, v) -> {
            if (ignore) {
                return;
            }
            Prefs.setScheduleEnabled(this, v);
            Schedule.onSettingsChanged(this);
            if (v) {
                maybePromptExactAlarm();
            }
            refresh();
        });
        rowSchedStart.setOnClickListener(v -> showTimePicker(true));
        rowSchedEnd.setOnClickListener(v -> showTimePicker(false));

        // --- Verse reminder ---------------------------------------------
        swAudio.setOnCheckedChangeListener((b, v) -> Prefs.setAudioOn(this, v));
        findViewById(R.id.row_reciter).setOnClickListener(v -> showReciterDialog());
        findViewById(R.id.btn_preview).setOnClickListener(v -> {
            Intent i = new Intent(this, VerseActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        });

        // --- System ------------------------------------------------------
        findViewById(R.id.row_p_vpn).setOnClickListener(v -> {
            Intent prepare = android.net.VpnService.prepare(this);
            if (prepare != null) {
                try {
                    startActivityForResult(prepare, REQ_VPN);
                } catch (Exception ignored) {
                }
            } else {
                Toast.makeText(this, R.string.state_granted, Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.row_p_overlay).setOnClickListener(v -> {
            Prefs.grantAppLockGrace(this);
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        });
        findViewById(R.id.row_p_notif).setOnClickListener(v -> {
            Prefs.grantAppLockGrace(this);
            try {
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(i);
            } catch (Exception ignored) {
            }
        });
        findViewById(R.id.row_p_battery).setOnClickListener(v -> {
            Prefs.grantAppLockGrace(this);
            requestBatteryUnrestricted();
        });
        findViewById(R.id.row_p_applock).setOnClickListener(v -> {
            // Diagnose first: if everything is really on, run the actual lock
            // chain so the tap proves it works. Otherwise name the blocker and
            // open the screen that fixes it.
            String problem = AppLockService.diagnose(this);
            if (problem == null) {
                Toast.makeText(this, "All set - locking in 2.5 s", Toast.LENGTH_SHORT).show();
                AppLockService.testNow(this);
                return;
            }
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show();
            if (!isAppLockServiceEnabled()) {
                // Grace so the user can enable the service without being blocked.
                Prefs.grantAppLockGrace(this);
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception ignored) {
                }
            } else if (!Settings.canDrawOverlays(this)) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (Exception ignored) {
                }
            }
        });
        findViewById(R.id.row_p_admin).setOnClickListener(v -> toggleDeviceAdmin());
        findViewById(R.id.row_about).setOnClickListener(v -> showAboutDialog());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        ignore = true;
        swSafesearch.setChecked(Prefs.isSafeSearch(this));
        swAutostart.setChecked(Prefs.isAutostart(this));
        swAudio.setChecked(Prefs.isAudioOn(this));
        swAutoweekly.setChecked(Prefs.isAutoWeekly(this));
        swApplock.setChecked(Prefs.isAppLockEnabled(this));
        swSchedule.setChecked(Prefs.isScheduleEnabled(this));
        ignore = false;

        int cd = Prefs.getCooldown(this);
        valCooldown.setText(cd == 0 ? "Off" : cd + " seconds");

        long updated = Prefs.getBlocklistUpdated(this);
        if (BlocklistUpdater.isRunning()) {
            valBlocklist.setText("Updating…");
        } else if (updated > 0) {
            valBlocklist.setText("Updated "
                    + new SimpleDateFormat("d MMM yyyy", Locale.US).format(new Date(updated)));
        } else {
            valBlocklist.setText("Built-in · tap to refresh");
        }

        boolean schedOn = Prefs.isScheduleEnabled(this);
        rowSchedStart.setAlpha(schedOn ? 1f : 0.4f);
        rowSchedEnd.setAlpha(schedOn ? 1f : 0.4f);
        valSchedStart.setText(Schedule.format(Prefs.getScheduleStart(this)));
        valSchedEnd.setText(Schedule.format(Prefs.getScheduleEnd(this)));
        if (schedOn) {
            maybePromptExactAlarm();
        }

        valReciter.setText(reciterLabel());

        // Permission statuses
        boolean active = GhadVpnService.isActive();
        boolean vpnReady = android.net.VpnService.prepare(this) == null;
        setVal(valVpn, active ? "Active" : (vpnReady ? "Granted" : "Required"),
                active || vpnReady);
        boolean overlay = Settings.canDrawOverlays(this);
        setVal(valOverlay, overlay ? "On" : "Off", overlay);
        android.app.NotificationManager nm =
                (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        boolean notif = nm != null && nm.areNotificationsEnabled()
                && (Build.VERSION.SDK_INT < 33 || checkSelfPermission(
                        android.Manifest.permission.POST_NOTIFICATIONS)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED);
        setVal(valNotif, notif ? "On" : "Off", notif);
        boolean battery = isBatteryUnrestricted();
        setVal(valBattery, battery ? "On" : "Off", battery);
        // Two switches must both be on: the Protection-section toggle AND the
        // accessibility service itself. Show which one is missing.
        boolean applockService = isAppLockServiceEnabled();
        boolean applockPref = Prefs.isAppLockEnabled(this);
        String applockText;
        boolean applockGood;
        if (!applockService) {
            applockText = "Not enabled";
            applockGood = false;
        } else if (!applockPref) {
            applockText = "Turned off in Protection";
            applockGood = false;
        } else if (!overlay) {
            // Without the overlay grant the lock can never appear, even though
            // everything else is on — say so instead of claiming "On".
            applockText = "Needs display-over-other-apps";
            applockGood = false;
        } else {
            applockText = "On";
            applockGood = true;
        }
        setVal(valApplock, applockText, applockGood);
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        boolean admin = dpm != null && dpm.isAdminActive(
                new ComponentName(this, GhadAdminReceiver.class));
        setVal(valAdmin, admin ? "Enabled" : "Off", admin);
    }

    private void setVal(TextView tv, String text, boolean good) {
        tv.setText(text);
        tv.setTextColor(good ? 0xFFFFFFFF : 0xFF9E9E9E);
    }

    private String reciterLabel() {
        String key = Prefs.getReciter(this);
        String name;
        if ("alafasy".equals(key)) {
            name = "Mishary Alafasy";
        } else if ("husary".equals(key)) {
            name = "Mahmoud Al-Husary";
        } else {
            name = "Default (reference video)";
        }
        if (!"default".equals(key) && !ReciterAudio.isDownloaded(this, key)) {
            name += " · downloading…";
        }
        return name;
    }

    // ------------------------------------------------------------------
    // Dialogs
    // ------------------------------------------------------------------

    private void showCooldownDialog() {
        String[] options = {"Off", "30 seconds", "60 seconds"};
        int current = Prefs.getCooldown(this);
        int checked = current == 30 ? 1 : (current == 60 ? 2 : 0);
        new AlertDialog.Builder(this)
                .setTitle("Pause cooldown")
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    int seconds = which == 1 ? 30 : (which == 2 ? 60 : 0);
                    Prefs.setCooldown(this, seconds);
                    refresh();
                    dialog.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showReciterDialog() {
        String[] options = {"Default (reference video)", "Mishary Alafasy", "Mahmoud Al-Husary"};
        String[] keys = {"default", "alafasy", "husary"};
        String current = Prefs.getReciter(this);
        int checked = 0;
        for (int i = 0; i < keys.length; i++) {
            if (keys[i].equals(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Reciter")
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    String key = keys[which];
                    Prefs.setReciter(this, key);
                    if (!"default".equals(key) && !ReciterAudio.isDownloaded(this, key)) {
                        ReciterAudio.download(this, key, () ->
                                runOnUiThread(this::refresh));
                    }
                    refresh();
                    dialog.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showTimePicker(final boolean isStart) {
        int min = isStart ? Prefs.getScheduleStart(this) : Prefs.getScheduleEnd(this);
        boolean use24h = android.text.format.DateFormat.is24HourFormat(this);
        new TimePickerDialog(this, (view, hourOfDay, minute) -> {
            int value = hourOfDay * 60 + minute;
            if (isStart) {
                Prefs.setScheduleTimes(this, value, Prefs.getScheduleEnd(this));
            } else {
                Prefs.setScheduleTimes(this, Prefs.getScheduleStart(this), value);
            }
            Schedule.onSettingsChanged(this);
            refresh();
        }, min / 60, min % 60, use24h).show();
    }

    private void showAboutDialog() {
        String message = "Ghad 1.0\n\n"
                + "Filtering runs entirely on this device. Ghad never collects or "
                + "transmits your browsing history — the only network traffic it "
                + "initiates is the optional weekly refresh of its blocklist.\n\n"
                + "Blocklists: HaGeZi (github.com/hagezi/dns-blocklists) and "
                + "StevenBlack hosts (github.com/StevenBlack/hosts), selected after "
                + "reviewing fmhy.net. Recitation audio is extracted from the "
                + "provided reference video; optional reciters come from everyayah.com.\n\n"
                + "For educational purposes. Use responsibly.";
        new AlertDialog.Builder(this)
                .setTitle("About & privacy")
                .setMessage(message)
                .setPositiveButton("Close", null)
                .show();
    }

    /**
     * Exact alarms are what let the schedule start the filter precisely on
     * time from the background (Android 12+). Ask for the one-time grant.
     */
    private void maybePromptExactAlarm() {
        if (askedExactAlarm || !Schedule.needsExactAlarmGrant(this)) {
            return;
        }
        askedExactAlarm = true;
        new AlertDialog.Builder(this)
                .setTitle("Precise timing")
                .setMessage("Allow exact alarms so protection starts and stops exactly "
                        + "at your schedule times. Without it the schedule still runs, "
                        + "but may fire a little late.")
                .setPositiveButton("Open", (d, w) -> {
                    try {
                        Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                        i.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception ignored) {
                    }
                })
                .setNegativeButton("Not now", null)
                .show();
    }

    private void doUpdate() {
        valBlocklist.setText("Updating…");
        BlocklistUpdater.updateAsync(this, (ok, message) -> runOnUiThread(() -> {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            refresh();
        }));
    }

    // ------------------------------------------------------------------
    // Permission helpers
    // ------------------------------------------------------------------

    private boolean isAppLockServiceEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    "enabled_accessibility_services");
            return enabled != null
                    && enabled.contains("com.ghad.app")
                    && enabled.contains("AppLockService");
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isBatteryUnrestricted() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private void requestBatteryUnrestricted() {
        if (isBatteryUnrestricted()) {
            Toast.makeText(this, R.string.state_on, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent("android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"));
            } catch (Exception e2) {
                Toast.makeText(this,
                        "Allow unrestricted battery for Ghad in system settings",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void toggleDeviceAdmin() {
        // The device-admin confirmation lives inside Settings: allow it through.
        Prefs.grantAppLockGrace(this);
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = new ComponentName(this, GhadAdminReceiver.class);
        if (dpm == null) {
            return;
        }
        if (dpm.isAdminActive(admin)) {
            Toast.makeText(this, R.string.admin_hint, Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent i = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
            i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin);
            i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Ghad uses device admin only so protection cannot be removed by accident. "
                            + "It enforces no device policies.");
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open device admin settings", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode != RESULT_OK) {
                Toast.makeText(this, "VPN permission is required for filtering",
                        Toast.LENGTH_LONG).show();
            }
            refresh();
        }
    }

    private void finishWithFade() {
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    @Override
    public void onBackPressed() {
        finishWithFade();
    }
}
