package com.ghad.app;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Home screen: status, one toggle, settings and preview. Turning protection
 * off passes through the schedule guard and the pause cooldown so it can
 * never be disabled on a single impulsive tap.
 */
public final class MainActivity extends Activity implements GhadVpnService.StateListener {

    private static final int REQ_VPN = 100;
    private static final int REQ_NOTIF = 101;

    private Switch switchProtect;
    private View statusDot;
    private TextView statusText;
    private TextView setupHint;
    private boolean ignoreToggleEvent;

    private ObjectAnimator dotPulse;

    // Cooldown dialog state
    private final Handler cooldownHandler = new Handler(Looper.getMainLooper());
    private AlertDialog cooldownDialog;
    private TextView countdownView;
    private int cooldownRemaining;
    private boolean cooldownFinishing;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusDot = findViewById(R.id.status_dot);
        statusText = findViewById(R.id.status_text);
        setupHint = findViewById(R.id.setup_hint);
        switchProtect = findViewById(R.id.switch_protect);

        switchProtect.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (ignoreToggleEvent) {
                return;
            }
            if (isChecked) {
                // Schedule owns the window: manual ON outside it is refused
                // (otherwise the service would stop itself within a minute).
                if (Schedule.enabled(this) && !Schedule.inWindow(this)) {
                    setSwitchSilently(false);
                    String at = Schedule.format(Prefs.getScheduleStart(this));
                    new AlertDialog.Builder(this)
                            .setTitle("Schedule")
                            .setMessage("Your schedule turns protection on at " + at + ".")
                            .setPositiveButton("OK", null)
                            .show();
                    return;
                }
                startProtection();
            } else {
                // Revert immediately; the real stop happens only after the
                // schedule guard and cooldown (if any) allow it.
                setSwitchSilently(true);
                requestStopWithFriction();
            }
        });

        setupHint.setOnClickListener(v -> {
            if (Schedule.enabled(this) && !Schedule.inWindow(this)) {
                String at = Schedule.format(Prefs.getScheduleStart(this));
                new AlertDialog.Builder(this)
                        .setTitle("Schedule")
                        .setMessage("Your schedule turns protection on at " + at + ".")
                        .setPositiveButton("OK", null)
                        .show();
                return;
            }
            startProtection();
        });

        findViewById(R.id.btn_settings).setOnClickListener(v -> {
            startActivity(new Intent(this, SettingsActivity.class));
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        });

        findViewById(R.id.btn_preview).setOnClickListener(v -> {
            Intent i = new Intent(this, VerseActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        });

        if (Build.VERSION.SDK_INT >= 33 && !Prefs.isAskedNotif(this)) {
            Prefs.setAskedNotif(this);
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
                        REQ_NOTIF);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        GhadVpnService.setStateListener(this);
        // Re-arm the schedule: alarms are cleared by force-stop, so re-open
        // the app is a good moment to make sure the next transition is set.
        if (Schedule.enabled(this)) {
            Schedule.armNext(this);
        }
        // A penalty lock may have outlived a process restart: re-show it.
        PenaltyGate.restore(this);
        refresh();
    }

    @Override
    protected void onPause() {
        GhadVpnService.setStateListener(null);
        stopPulse();
        super.onPause();
    }

    @Override
    public void onVpnStateChanged() {
        runOnUiThread(this::refresh);
    }

    private void setSwitchSilently(boolean checked) {
        ignoreToggleEvent = true;
        switchProtect.setChecked(checked);
        ignoreToggleEvent = false;
    }

    private void refresh() {
        boolean active = GhadVpnService.isActive();

        setSwitchSilently(active);
        statusText.setText(active ? R.string.status_on : R.string.status_off);
        statusDot.getBackground().setTint(active ? 0xFFFFFFFF : 0xFF3A3A3A);

        if (active) {
            startPulse();
        } else {
            stopPulse();
        }

        boolean needsVpn = android.net.VpnService.prepare(this) != null;
        setupHint.setVisibility(needsVpn ? View.VISIBLE : View.GONE);

        // Self-heal: user wants protection and consent exists but service is
        // down — never outside a scheduled window though.
        boolean windowOk = !Schedule.enabled(this) || Schedule.inWindow(this);
        if (Prefs.isDesired(this) && !active && !needsVpn && windowOk) {
            actuallyStart();
        }
    }

    // ------------------------------------------------------------------
    // Stop friction: schedule guard, then pause cooldown
    // ------------------------------------------------------------------

    private void requestStopWithFriction() {
        if (Schedule.enabled(this) && Schedule.inWindow(this)) {
            String until = Schedule.format(Prefs.getScheduleEnd(this));
            new AlertDialog.Builder(this)
                    .setTitle("Schedule")
                    .setMessage("Your schedule keeps protection on until " + until + ".")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        int cooldown = Prefs.getCooldown(this);
        if (cooldown <= 0) {
            stopProtection();
            return;
        }
        showCooldownDialog(cooldown);
    }

    private void showCooldownDialog(int seconds) {
        cooldownRemaining = seconds;
        cooldownFinishing = false;

        int pad = (int) (28 * getResources().getDisplayMetrics().density);
        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        layout.setBackgroundColor(0xFF000000);
        layout.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Turning protection off in");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(14);
        title.setGravity(android.view.Gravity.CENTER);
        layout.addView(title);

        countdownView = new TextView(this);
        countdownView.setText(String.valueOf(cooldownRemaining));
        countdownView.setTextColor(0xFFFFFFFF);
        countdownView.setTextSize(44);
        countdownView.setGravity(android.view.Gravity.CENTER);
        countdownView.setPadding(0, pad / 2, 0, 0);
        layout.addView(countdownView);

        cooldownDialog = new AlertDialog.Builder(this)
                .setView(layout)
                .setPositiveButton("Keep protection on", (d, w) -> cancelCooldown())
                .setCancelable(true)
                .create();
        cooldownDialog.setOnDismissListener(d -> {
            if (!cooldownFinishing) {
                cooldownHandler.removeCallbacksAndMessages(null);
                refresh();
            }
        });
        cooldownDialog.show();
        cooldownHandler.postDelayed(cooldownTick, 1000);
    }

    private final Runnable cooldownTick = new Runnable() {
        @Override
        public void run() {
            if (cooldownDialog == null || !cooldownDialog.isShowing()) {
                return;
            }
            cooldownRemaining--;
            if (cooldownRemaining <= 0) {
                cooldownFinishing = true;
                try {
                    cooldownDialog.dismiss();
                } catch (Exception ignored) {
                }
                stopProtection();
            } else {
                countdownView.setText(String.valueOf(cooldownRemaining));
                cooldownHandler.postDelayed(this, 1000);
            }
        }
    };

    private void cancelCooldown() {
        cooldownHandler.removeCallbacksAndMessages(null);
        // Dismiss listener (cooldownFinishing == false) restores switch state.
    }

    // ------------------------------------------------------------------
    // Protection control
    // ------------------------------------------------------------------

    private void startProtection() {
        Intent prepare = android.net.VpnService.prepare(this);
        if (prepare == null) {
            actuallyStart();
        } else {
            try {
                startActivityForResult(prepare, REQ_VPN);
            } catch (Exception e) {
                Toast.makeText(this, "VPN permission could not be requested",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void actuallyStart() {
        Prefs.setDesired(this, true);
        Intent i = new Intent(this, GhadVpnService.class).setAction(GhadVpnService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception e) {
            Toast.makeText(this, "Could not start protection", Toast.LENGTH_LONG).show();
        }
    }

    private void stopProtection() {
        Prefs.setDesired(this, false);
        Intent i = new Intent(this, GhadVpnService.class).setAction(GhadVpnService.ACTION_STOP);
        try {
            startService(i);
        } catch (Exception e) {
            Toast.makeText(this, "Could not stop protection", Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                actuallyStart();
            } else {
                Toast.makeText(this, "VPN permission is required for filtering",
                        Toast.LENGTH_LONG).show();
            }
            refresh();
        }
    }

    // ------------------------------------------------------------------
    // Status dot: a slow, quiet pulse only while the screen is visible
    // ------------------------------------------------------------------

    private void startPulse() {
        if (dotPulse != null && dotPulse.isRunning()) {
            return;
        }
        stopPulse();
        dotPulse = ObjectAnimator.ofFloat(statusDot, "alpha", 1f, 0.3f);
        dotPulse.setDuration(1500);
        dotPulse.setRepeatMode(ValueAnimator.REVERSE);
        dotPulse.setRepeatCount(ValueAnimator.INFINITE);
        dotPulse.start();
    }

    private void stopPulse() {
        if (dotPulse != null) {
            dotPulse.cancel();
            dotPulse = null;
        }
        statusDot.setAlpha(1f);
    }
}
