package com.ghad.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.AppOpsManager;
import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.time.Duration;

/** Watches the 15-minute penalty lock: show, renew, survive restart, lift. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PenaltyTest {


    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        ReflectionHelpers.setStaticField(PenaltyGate.class, "shown", false);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "penaltyView", null);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "countdown", null);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "windowManager", null);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "appContext", null);
        Prefs.setPenaltyUntil(app, 0L);

        // Robolectric shadows Settings.canDrawOverlays() with a plain flag;
        // grant it here (the real device flow uses the app-ops grant).
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
    }

    @Test
    public void afterBlock_lockShowsWithCountdown() {
        PenaltyGate.trigger(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        assertTrue("penalty lock must be on screen", PenaltyGate.isShowing());
        assertTrue("end time persisted", Prefs.getPenaltyUntil(app)
                > System.currentTimeMillis());
    }

    @Test
    public void unlockAttempt_doesNotDismiss() {
        PenaltyGate.trigger(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        assertTrue(PenaltyGate.isShowing());
        // Simulate activity around the lock (window changes re-assert it).
        PenaltyGate.noteWindowChanged(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        assertTrue("any attempt must re-assert the lock",
                PenaltyGate.isShowing());
    }

    @Test
    public void afterFifteenMinutes_lockLiftsByItself() {
        PenaltyGate.trigger(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        assertTrue(PenaltyGate.isShowing());

        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(
                15 * 60_000L + 3_000L));
        assertFalse("must lift when the 15 minutes are up",
                PenaltyGate.isShowing());
        assertEquals("end time cleared", 0L, Prefs.getPenaltyUntil(app));
    }

    @Test
    public void processRestart_lockComesBack() {
        PenaltyGate.trigger(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        assertTrue(PenaltyGate.isShowing());

        // Simulate a process death: statics gone, prefs survive.
        ReflectionHelpers.setStaticField(PenaltyGate.class, "shown", false);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "penaltyView", null);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "countdown", null);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "windowManager", null);
        ReflectionHelpers.setStaticField(PenaltyGate.class, "appContext", null);
        assertFalse(PenaltyGate.isShowing());

        PenaltyGate.restore(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        assertTrue("must re-show after a restart", PenaltyGate.isShowing());
    }

    @Test
    public void newBlockInsideWindow_renewsFifteenMinutes() {
        PenaltyGate.trigger(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        long firstEnd = Prefs.getPenaltyUntil(app);

        // A bit later, another block renews the full window.
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(60_000));
        PenaltyGate.trigger(app);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(200));
        assertTrue(Prefs.getPenaltyUntil(app) >= firstEnd);
        assertTrue(PenaltyGate.isShowing());
    }
}
