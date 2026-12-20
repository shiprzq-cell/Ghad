package com.ghad.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shows the calm reminder when a blocked domain is requested.
 * Preference order: full-screen overlay (needs "display over other apps"),
 * otherwise the full-screen activity plus a tappable notification fallback.
 */
final class VerseGate {

    private static final String TAG = "GhadVerse";
    static final int BLOCK_NOTIF_ID = 1002;

    private static final AtomicBoolean overlayShowing = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean activityShowing;
    private static volatile long lastNotifAt;

    private static WindowManager windowManager;
    private static View overlayView;
    private static VerseController controller;
    private static volatile Context appRef;

    private VerseGate() {
    }

    static void onBlocked(Context context, String host) {
        Context app = context.getApplicationContext();
        Log.i(TAG, "blocked: " + host + " overlay=" + Settings.canDrawOverlays(app));
        MAIN.post(() -> showNow(app, host));
    }

    private static void showNow(Context app, String host) {
        if (Settings.canDrawOverlays(app)) {
            if (overlayShowing.compareAndSet(false, true)) {
                try {
                    showOverlay(app);
                    return;
                } catch (Exception e) {
                    Log.w(TAG, "overlay failed", e);
                    overlayShowing.set(false);
                }
            } else {
                return; // the overlay is already on screen
            }
        }

        // No overlay permission: always post a tappable notification, and try a
        // direct activity start as a best effort (may be blocked in background).
        postBlockNotification(app, host);
        try {
            Intent i = new Intent(app, VerseActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            i.putExtra(EXTRA_BLOCK, true);
            app.startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "direct start blocked", e);
        }
    }

    static final String EXTRA_BLOCK = "block";

    /**
     * The reminder for a real block just finished: send the user home (out of
     * the browser) and start the calm 15-minute penalty lock. The preview
     * button never sets EXTRA_BLOCK, so testing stays penalty-free.
     */
    static void finishBlockFlow(Context context) {
        Context app = context.getApplicationContext();
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(home);
        } catch (Exception ignored) {
        }
        PenaltyGate.trigger(app);
    }

    private static void showOverlay(Context app) {
        appRef = app;
        windowManager = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        overlayView = LayoutInflater.from(app).inflate(R.layout.activity_verse, null);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.CENTER;
        windowManager.addView(overlayView, lp);
        controller = VerseController.attach(app, overlayView, VerseGate::closeOverlay);
    }

    private static void closeOverlay() {
        try {
            if (overlayView != null && windowManager != null) {
                windowManager.removeView(overlayView);
            }
        } catch (Exception ignored) {
        }
        overlayView = null;
        windowManager = null;
        if (controller != null) {
            controller.release();
            controller = null;
        }
        overlayShowing.set(false);
        // This overlay only ever shows for real blocks: kick home + penalty.
        Context app = appRef;
        if (app != null) {
            finishBlockFlow(app);
        }
    }

    static boolean isOverlayShowing() {
        return overlayShowing.get();
    }

    static void setActivityShowing(boolean showing) {
        activityShowing = showing;
    }

    private static void postBlockNotification(Context app, String host) {
        try {
            if (activityShowing) {
                return; // the full-screen reminder is already up
            }
            long now = System.currentTimeMillis();
            if (now - lastNotifAt < 4000) {
                return; // one reminder notice is enough while a page loads
            }
            lastNotifAt = now;
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            NotificationChannel channel = new NotificationChannel(
                    "blocks",
                    app.getString(R.string.notif_channel_blocks),
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);

            Intent i = new Intent(app, VerseActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            i.putExtra(EXTRA_BLOCK, true);
            PendingIntent pi = PendingIntent.getActivity(app, 1, i, PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder nb = new Notification.Builder(app, "blocks")
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(app.getString(R.string.notif_blocked_title))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            if (host != null && !host.isEmpty()) {
                nb.setContentText(host);
            }
            nm.notify(BLOCK_NOTIF_ID, nb.build());
        } catch (Exception e) {
            Log.w(TAG, "notification failed", e);
        }
    }

    static void clearBlockNotification(Context app) {
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(BLOCK_NOTIF_ID);
            }
        } catch (Exception ignored) {
        }
    }
}
