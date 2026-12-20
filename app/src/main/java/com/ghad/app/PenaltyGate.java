package com.ghad.app;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * Calm 15-minute screen lock shown after a blocked NSFW attempt: the verse
 * plays, the user is sent home, and this notice covers the screen. Any
 * unlock attempt just re-asserts it; it lifts by itself when the 15 minutes
 * are up. The end time is persisted, so the lock survives a process restart.
 * One expiry post + one 1 Hz countdown tick while visible — no polling.
 */
final class PenaltyGate {

    private static final long PENALTY_MS = 15 * 60_000L;
    private static final long TICK_MS = 1000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WindowManager windowManager;
    private static View penaltyView;
    private static TextView countdown;
    private static Context appContext;
    private static volatile boolean shown;

    private static final Runnable expiry = PenaltyGate::hideNow;

    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!isActive()) {
                hideNow();
                return;
            }
            updateCountdown();
            MAIN.postDelayed(this, TICK_MS);
        }
    };

    private PenaltyGate() {
    }

    /** Called when a real block's reminder finishes: renew and show. */
    static void trigger(Context context) {
        Context app = context.getApplicationContext();
        Prefs.setPenaltyUntil(app, System.currentTimeMillis() + PENALTY_MS);
        MAIN.post(() -> {
            appContext = app;
            showNow();
            rescheduleExpiry();
            MAIN.removeCallbacks(tick);
            MAIN.postDelayed(tick, TICK_MS);
        });
    }

    /** Called after process restarts (service start / app open): re-show. */
    static void restore(Context context) {
        Context app = context.getApplicationContext();
        // Read the persisted end time directly: appContext may be null in a
        // fresh process, which is exactly when restore matters.
        if (Prefs.getPenaltyUntil(app) <= System.currentTimeMillis()) {
            return;
        }
        MAIN.post(() -> {
            appContext = app;
            showNow();
            rescheduleExpiry();
            MAIN.removeCallbacks(tick);
            MAIN.postDelayed(tick, TICK_MS);
        });
    }

    /** Any window change: guarantee the notice is really attached. */
    static void noteWindowChanged(Context context) {
        restore(context);
    }

    static boolean isActive() {
        Context app = appContext;
        if (app == null) {
            return false;
        }
        return Prefs.getPenaltyUntil(app) > System.currentTimeMillis();
    }

    private static void showNow() {
        Context app = appContext;
        if (app == null || !isActive()) {
            return;
        }
        if (penaltyView != null && penaltyView.isAttachedToWindow()) {
            updateCountdown();
            return;
        }
        if (!Settings.canDrawOverlays(app)) {
            return; // cannot cover the screen without the overlay grant
        }
        try {
            windowManager = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            penaltyView = LayoutInflater.from(app).inflate(R.layout.activity_penalty, null);
            android.util.Log.i("GhadPenalty", "showing penalty lock");
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.OPAQUE);
            lp.gravity = Gravity.CENTER;
            windowManager.addView(penaltyView, lp);
            shown = true;
            penaltyView.setAlpha(0f);
            penaltyView.animate().alpha(1f).setDuration(200).start();

            countdown = penaltyView.findViewById(R.id.penalty_countdown);
            updateCountdown();

            View unlock = penaltyView.findViewById(R.id.penalty_unlock);
            if (unlock != null) {
                unlock.setOnClickListener(v -> {
                    // Unlock attempt: gently re-assert the lock.
                    if (penaltyView == null) {
                        return;
                    }
                    penaltyView.animate().alpha(0.55f).setDuration(120)
                            .withEndAction(() -> {
                                if (penaltyView != null) {
                                    penaltyView.animate().alpha(1f).setDuration(220).start();
                                }
                            })
                            .start();
                    updateCountdown();
                });
            }
        } catch (Exception e) {
            android.util.Log.w("GhadPenalty", "show failed", e);
            penaltyView = null;
            countdown = null;
            windowManager = null;
            shown = false;
        }
    }

    /** True while the penalty window is (or should be) on screen. */
    static boolean isShowing() {
        return shown;
    }

    private static void updateCountdown() {
        if (countdown == null || appContext == null) {
            return;
        }
        long remain = Math.max(0L,
                Prefs.getPenaltyUntil(appContext) - System.currentTimeMillis());
        long m = remain / 60_000L;
        long s = (remain % 60_000L) / 1000L;
        countdown.setText(m + ":" + (s < 10 ? "0" : "") + s);
    }

    private static void rescheduleExpiry() {
        MAIN.removeCallbacks(expiry);
        if (appContext == null) {
            return;
        }
        long remain = Math.max(0L,
                Prefs.getPenaltyUntil(appContext) - System.currentTimeMillis());
        MAIN.postDelayed(expiry, remain);
    }

    private static void hideNow() {
        MAIN.removeCallbacks(expiry);
        MAIN.removeCallbacks(tick);
        try {
            if (penaltyView != null && windowManager != null) {
                windowManager.removeView(penaltyView);
            }
        } catch (Exception ignored) {
        }
        if (shown) {
            android.util.Log.i("GhadPenalty", "penalty lifted");
        }
        shown = false;
        penaltyView = null;
        countdown = null;
        windowManager = null;
        if (appContext != null) {
            Prefs.setPenaltyUntil(appContext, 0L);
        }
    }
}
