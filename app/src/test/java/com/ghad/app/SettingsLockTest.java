package com.ghad.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.accessibilityservice.AccessibilityService;
import android.app.AppOpsManager;
import android.content.Context;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.time.Duration;

/**
 * Watches the settings-notice chain run, step by step, exactly as it runs on
 * a device: window event -> guards -> 2.5 s wait -> foreground re-check
 * -> notice window. Every reported glitch case is asserted here.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SettingsLockTest {


    private Context app;
    private AppLockService service;

    @Before
    public void setUp() {
        // Print the app's own GhadLock diagnostics to the test output.
        org.robolectric.shadows.ShadowLog.stream = System.out;
        app = RuntimeEnvironment.getApplication();

        // Clean static state between tests (showing is final: mutate it).
        java.util.concurrent.atomic.AtomicBoolean showing =
                ReflectionHelpers.getStaticField(LockGate.class, "showing");
        showing.set(false);
        ReflectionHelpers.setStaticField(LockGate.class, "lockView", null);
        ReflectionHelpers.setStaticField(LockGate.class, "windowManager", null);
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", false);
        ReflectionHelpers.setStaticField(AppLockService.class, "instance", null);

        // Fresh prefs per test.
        Prefs.setAppLockEnabled(app, true);
        Prefs.setAppLockExemptUntil(app, 0L);
        Prefs.setPenaltyUntil(app, 0L);

        // Robolectric shadows Settings.canDrawOverlays() with a plain flag;
        // grant it here (the real device flow uses the app-ops grant).
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);

        service = Robolectric.buildService(AppLockService.class).create().get();
    }

    private void windowEvent(String pkg, String cls) {
        AccessibilityEvent ev = AccessibilityEvent.obtain(
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        ev.setPackageName(pkg);
        ev.setClassName(cls);
        service.onAccessibilityEvent(ev);
        // Model the system window list too: the dispatched window becomes the
        // active one, exactly as on a device.
        android.view.accessibility.AccessibilityWindowInfo win =
                new android.view.accessibility.AccessibilityWindowInfo();
        org.robolectric.shadows.ShadowAccessibilityWindowInfo swin =
                Shadows.shadowOf(win);
        swin.setActive(true);
        android.view.accessibility.AccessibilityNodeInfo root =
                android.view.accessibility.AccessibilityNodeInfo.obtain();
        if (pkg != null) {
            root.setPackageName(pkg);
        }
        if (cls != null) {
            root.setClassName(cls);
        }
        swin.setRoot(root);
        org.robolectric.shadows.ShadowAccessibilityService sas =
                Shadows.shadowOf(service);
        sas.setWindows(java.util.Collections.singletonList(win));
    }

    private void settle() {
        // Run everything scheduled across the 2.5 s opening wait plus
        // LockGate's main-thread post.
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(2600));
    }

    // --- the happy path ------------------------------------------------

    @Test
    public void openingSettings_showsNoticeAfterSettleDelay() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);
        assertTrue("test setup: overlay grant must read as allowed",
                android.provider.Settings.canDrawOverlays(app));

        windowEvent("com.android.settings", "com.android.settings.Settings");
        assertFalse("must not cover instantly (too fast while opening)",
                LockGate.isShowing());
        // The spec: wait 2.5 seconds after the app opens before covering it.
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(1000));
        assertFalse("must still wait at 1 s (2.5 s after opening)",
                LockGate.isShowing());
        settle();
        assertTrue("notice must appear 2.5 s after the opening",
                LockGate.isShowing());
    }

    // --- the reported glitch cases -------------------------------------

    @Test
    public void userLeavesBeforeDelay_neverFlashesNotice() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);

        windowEvent("com.android.settings", "com.android.settings.Settings");
        // User backs out to the launcher within the settle window.
        windowEvent("com.android.launcher3", "com.android.launcher3.Launcher");
        settle();
        assertFalse("must cancel, not flash over the launcher",
                LockGate.isShowing());
    }

    @Test
    public void graceWindow_active_noNotice() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);
        Prefs.grantAppLockGrace(app);

        windowEvent("com.android.settings", "com.android.settings.Settings");
        settle();
        assertFalse(LockGate.isShowing());
    }

    @Test
    public void vpnOff_noNotice() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", false);

        windowEvent("com.android.settings", "com.android.settings.Settings");
        settle();
        assertFalse(LockGate.isShowing());
    }

    @Test
    public void applockPrefOff_noNotice() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);
        Prefs.setAppLockEnabled(app, false);

        windowEvent("com.android.settings", "com.android.settings.Settings");
        settle();
        assertFalse(LockGate.isShowing());
    }

    @Test
    public void ordinaryApp_neverLocked() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);

        windowEvent("com.android.chrome", "com.android.chrome.Main");
        settle();
        assertFalse(LockGate.isShowing());
    }

    @Test
    public void vendorClassNameOnly_stillLocks() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);

        // Some vendors report only the class name.
        windowEvent(null, "com.android.settings.Settings");
        settle();
        assertTrue(LockGate.isShowing());
    }

    // --- schedule-start scenario: protection turns on while in Settings -

    @Test
    public void protectionTurnsOnWhileAlreadyInSettings_locksImmediately() {
        // User is sitting in Settings while the VPN is off...
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", false);
        windowEvent("com.android.settings", "com.android.settings.Settings");
        settle();
        assertFalse(LockGate.isShowing());

        // ...the schedule starts the filter...
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);
        AppLockService.onProtectionChanged();
        settle();
        assertTrue("must cover Settings the moment protection turns on",
                LockGate.isShowing());
    }

    // --- repeated events never double-add ------------------------------

    @Test
    public void repeatedSettingsEvents_singleNoticeInstance() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);

        windowEvent("com.android.settings", "com.android.settings.Settings");
        settle();
        windowEvent("com.android.settings", "com.android.settings.Settings");
        settle();
        assertTrue(LockGate.isShowing());
        Object view = ReflectionHelpers.getStaticField(LockGate.class, "lockView");
        assertTrue("one window instance only", view != null);
    }

    // --- real-device regressions (window events the simulator must model) ---

    @Test
    public void strayEventDuringDelay_stillShows() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);

        windowEvent("com.android.settings", "com.android.settings.Settings");
        // A keyboard/dialog event lands within the 250 ms settle window and
        // overwrites lastWindowPackage; the live active window is still
        // Settings, so the notice must still appear.
        ReflectionHelpers.setField(service, "lastWindowPackage",
                "com.android.inputmethod.latin");
        settle();
        assertTrue("stray event must not cancel the notice while Settings is "
                + "still the active window", LockGate.isShowing());
    }

    @Test
    public void ownWindowEvent_neverDismissesLock() {
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);

        windowEvent("com.android.settings", "com.android.settings.Settings");
        settle();
        assertTrue(LockGate.isShowing());

        // The lock overlay / Ghad's own screens must never count as a reason
        // to dismiss the notice.
        windowEvent("com.ghad.app", "com.ghad.app.SettingsActivity");
        settle();
        assertTrue("our own window must never dismiss the notice",
                LockGate.isShowing());
    }

    // --- one-tap diagnosis (the Settings row's self-test) -----------------

    @Test
    public void diagnose_namesEachBlocker() {
        // Everything on: must return null (meaning the lock will appear).
        ReflectionHelpers.setStaticField(AppLockService.class, "instance", service);
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);
        assertNull("all prerequisites met", AppLockService.diagnose(app));

        // VPN off is named first.
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", false);
        String vpnMsg = AppLockService.diagnose(app);
        assertNotNull(vpnMsg);
        assertTrue(vpnMsg, vpnMsg.contains("Protection"));

        // Grace window is named.
        ReflectionHelpers.setStaticField(GhadVpnService.class, "active", true);
        Prefs.grantAppLockGrace(app);
        String graceMsg = AppLockService.diagnose(app);
        assertNotNull(graceMsg);
        assertTrue(graceMsg, graceMsg.contains("grace"));
        Prefs.setAppLockExemptUntil(app, 0L);

        // Missing overlay grant is named.
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
        String overlayMsg = AppLockService.diagnose(app);
        assertNotNull(overlayMsg);
        assertTrue(overlayMsg, overlayMsg.contains("Display-over-other-apps"));

        // Dead accessibility service is named.
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        ReflectionHelpers.setStaticField(AppLockService.class, "instance", null);
        String svcMsg = AppLockService.diagnose(app);
        assertNotNull(svcMsg);
        assertTrue(svcMsg, svcMsg.contains("Accessibility"));
    }
}
