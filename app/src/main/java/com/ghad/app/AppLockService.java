package com.ghad.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;

/**
 * Watches for the Settings app (and vendor settings/security panels) coming
 * to the foreground. While Ghad protection is on, a calm full-screen notice
 * covers them: settings, app info and device-admin changes must wait until
 * protection is turned off. Event-driven, so battery cost stays negligible.
 *
 * It also remembers the last window that came to the foreground, so when
 * protection turns on while the user is *already* sitting in Settings (e.g.
 * the schedule started), the notice appears without waiting for a new event.
 */
public final class AppLockService extends AccessibilityService {

    private static final String[] PROTECTED_PACKAGES = {
            // Settings, app info, device admin — AOSP name used by every OEM
            "com.android.settings",
            // Xiaomi / Redmi / Poco
            "com.miui.securitycenter",
            "com.miui.packageinstaller",
            // Samsung
            "com.samsung.android.safecenter",
            "com.samsung.android.sm",
            "com.samsung.android.packageinstaller",
            // OPPO / Realme / OnePlus (Oplus)
            "com.coloros.safecenter",
            "com.oppo.safecenter",
            "com.heytap.safecenter",
            "com.oplus.safecenter",
            "com.oppo.appmanager",
            "com.heytap.appmanager",
            "com.oplus.appmanager",
            "com.oneplus.security",
            // Huawei / Honor
            "com.huawei.systemmanager",
            "com.honor.systemmanager",
            // vivo
            "com.vivo.permissionmanager",
            // Transsion (Tecno / Infinix / itel)
            "com.transsion.safecenter",
            "com.transsion.phonemanager",
            // Permission & uninstall screens (all modern Android)
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile AppLockService instance;

    /** Wait this long after a protected app opens before covering it. */
    private static final long SHOW_DELAY_MS = 2500;
    private Runnable pendingShow;
    private volatile String lastWindowPackage;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        // Keep the penalty lock honest: any window change re-asserts it.
        PenaltyGate.noteWindowChanged(getApplicationContext());
        // Remember the foreground window (any app) for the protection-on recheck.
        CharSequence pkgCs = event.getPackageName();
        CharSequence clsCs = event.getClassName();
        String pkg = pkgCs != null ? pkgCs.toString() : null;
        if (pkg == null && clsCs != null) {
            pkg = clsCs.toString(); // some vendors only report the class
        }
        if (pkg != null) {
            lastWindowPackage = pkg;
        }
        if (pkg == null || !isProtected(pkg, clsCs)) {
            return;
        }
        android.util.Log.d("GhadLock", "protected window foreground: " + pkg
                + " vpn=" + GhadVpnService.isActive());
        maybeLock(getApplicationContext());
    }

    /**
     * Called by the VPN service whenever protection state changes: if the
     * user is in Settings when the filter turns on, cover it right away.
     */
    static void onProtectionChanged() {
        final AppLockService s = instance;
        if (s == null) {
            return;
        }
        MAIN.post(() -> {
            String last = s.lastWindowPackage;
            if (last != null && GhadVpnService.isActive()) {
                Context app = s.getApplicationContext();
                if (isProtected(last, null)) {
                    s.maybeLock(app);
                }
            }
        });
    }

    private void maybeLock(Context app) {
        if (!GhadVpnService.isActive()) {
            android.util.Log.d("GhadLock", "skip: vpn inactive");
            return;
        }
        if (!Prefs.isAppLockEnabled(app)) {
            android.util.Log.d("GhadLock", "skip: applock pref off");
            return;
        }
        if (System.currentTimeMillis() < Prefs.getAppLockExemptUntil(app)) {
            android.util.Log.d("GhadLock", "skip: grace window active");
            return; // grace window (e.g. enabling this service itself)
        }
        if (!Settings.canDrawOverlays(app)) {
            android.util.Log.d("GhadLock", "skip: no overlay permission");
            return; // no overlay permission: cannot cover Settings
        }
        // Give the app 2.5 seconds to open and be usable, then confirm we are
        // still in a protected window before covering it. Repeated events
        // restart a single timer (no stacked shows); the re-check cancels
        // cleanly if the user has already moved somewhere else.
        if (pendingShow != null) {
            MAIN.removeCallbacks(pendingShow);
        }
        pendingShow = () -> {
            try {
                if (!GhadVpnService.isActive()) {
                    return;
                }
                if (!Prefs.isAppLockEnabled(app)) {
                    return;
                }
                if (System.currentTimeMillis() < Prefs.getAppLockExemptUntil(app)) {
                    return;
                }
                if (!Settings.canDrawOverlays(app)) {
                    return;
                }
                String last = lastWindowPackage;
                boolean stillProtected = isProtected(last, null);
                if (!stillProtected) {
                    // Vendors fire extra window events (keyboard, dialogs) right
                    // after Settings opens and overwrite lastWindowPackage.
                    // Trust the live active window before cancelling.
                    try {
                        AccessibilityWindowInfo active = null;
                        for (AccessibilityWindowInfo w : getWindows()) {
                            if (w != null && w.isActive()) {
                                active = w;
                                break;
                            }
                        }
                        if (active != null) {
                            android.view.accessibility.AccessibilityNodeInfo r =
                                    active.getRoot();
                            if (r != null) {
                                String ap = r.getPackageName() != null
                                        ? r.getPackageName().toString() : null;
                                stillProtected = isProtected(ap, r.getClassName());
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (!stillProtected) {
                    android.util.Log.d("GhadLock", "cancel: foreground moved to " + last);
                    return; // no longer in Settings: do not flash the notice
                }
                android.util.Log.d("GhadLock", "showing settings notice");
                LockGate.show(app);
            } catch (Exception e) {
                android.util.Log.w("GhadLock", "delayed show failed", e);
            }
        };
        MAIN.postDelayed(pendingShow, SHOW_DELAY_MS);
    }

    /**
     * One-tap diagnosis used by the Settings row: returns null when the lock
     * will actually appear, otherwise the exact blocker in plain words.
     */
    static String diagnose(Context app) {
        if (!GhadVpnService.isActive()) {
            return "Protection is not running - turn Protection on first";
        }
        if (!Prefs.isAppLockEnabled(app)) {
            return "The lock switch is off";
        }
        if (System.currentTimeMillis() < Prefs.getAppLockExemptUntil(app)) {
            return "Setup grace window still active - wait a minute and try again";
        }
        if (!Settings.canDrawOverlays(app)) {
            return "Display-over-other-apps permission is missing";
        }
        if (instance == null) {
            return "Accessibility service is not running - enable Ghad in Accessibility";
        }
        return null;
    }

    /**
     * Runs the real lock chain right now, pretending Settings is in front.
     * Used by the Settings-row test tap; callers must pass {@link #diagnose}
     * first so a failure is reported instead of silently skipped.
     */
    static void testNow(Context app) {
        final AppLockService s = instance;
        if (s == null) {
            return;
        }
        final Context c = app.getApplicationContext();
        MAIN.post(() -> {
            s.lastWindowPackage = "com.android.settings";
            android.util.Log.d("GhadLock", "manual test: running lock chain");
            s.maybeLock(c);
        });
    }

    private static boolean isProtected(String pkg, CharSequence className) {
        for (String p : PROTECTED_PACKAGES) {
            // Exact package, or a sub-package (vendors nest activities), or a
            // reported class name such as com.android.settings.Settings.
            if (pkg != null && (p.equals(pkg) || pkg.startsWith(p + "."))) {
                return true;
            }
            if (className != null && className.length() > 0
                    && className.toString().startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onInterrupt() {
        // nothing to interrupt: the service only listens for window changes
    }
}
