package com.ghad.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full-screen notice shown over Settings / app info while protection is on.
 * Fades in gently; the only control sends the user to the home screen.
 * All mutations happen on the main thread; `showing` is self-healing if the
 * system ever detaches the window behind our back.
 */
final class LockGate {

    private static final AtomicBoolean showing = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WindowManager windowManager;
    private static View lockView;

    private LockGate() {
    }

    static void show(Context context) {
        Context app = context.getApplicationContext();
        MAIN.post(() -> showNow(app));
    }

    /** Safe from any thread; clears a stale or active notice. */
    static void hide() {
        MAIN.post(LockGate::hideNow);
    }

    private static void showNow(Context app) {
        if (!Settings.canDrawOverlays(app)) {
            return;
        }
        if (showing.get()) {
            View v = lockView;
            if (v != null && v.isAttachedToWindow()) {
                return; // genuinely on screen
            }
            // Stale state (window removed externally): heal and re-add.
            showing.set(false);
            lockView = null;
            windowManager = null;
        }
        if (!showing.compareAndSet(false, true)) {
            return;
        }
        try {
            windowManager = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            lockView = LayoutInflater.from(app).inflate(R.layout.activity_lock, null);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.OPAQUE);
            lp.gravity = Gravity.CENTER;
            windowManager.addView(lockView, lp);
            android.util.Log.i("GhadLock", "notice window added");
            lockView.setAlpha(0f);
            lockView.animate().alpha(1f).setDuration(180).start();

            View home = lockView.findViewById(R.id.lock_home);
            if (home != null) {
                home.setOnClickListener(v -> {
                    hide();
                    goHome(app);
                });
            }
        } catch (Exception e) {
            android.util.Log.w("GhadLock", "addView failed", e);
            showing.set(false);
            lockView = null;
            windowManager = null;
        }
    }

    private static void hideNow() {
        try {
            if (lockView != null && windowManager != null) {
                windowManager.removeView(lockView);
            }
        } catch (Exception ignored) {
        }
        lockView = null;
        windowManager = null;
        showing.set(false);
    }

    private static void goHome(Context app) {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    static boolean isShowing() {
        return showing.get();
    }
}
