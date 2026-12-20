package com.ghad.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Central preference store (device-local only, no sync). */
public final class Prefs {

    private static final String NAME = "ghad_prefs";

    private static final String K_DESIRED = "vpn_desired";
    private static final String K_ASKED_NOTIF = "asked_notifications";
    private static final String K_SAFESEARCH = "safesearch";
    private static final String K_AUTOSTART = "autostart";
    private static final String K_COOLDOWN = "cooldown_seconds";
    private static final String K_AUDIO_ON = "audio_on";
    private static final String K_RECITER = "reciter";
    private static final String K_BLOCKLIST_UPDATED = "blocklist_updated";
    private static final String K_AUTO_WEEKLY = "auto_weekly";
    private static final String K_SCHED_ENABLED = "sched_enabled";
    private static final String K_SCHED_START = "sched_start_min";
    private static final String K_SCHED_END = "sched_end_min";
    private static final String K_APPLOCK = "applock_enabled";
    private static final String K_EXEMPT_UNTIL = "applock_exempt_until";
    private static final String K_PENALTY_UNTIL = "penalty_until";

    private Prefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // --- protection -----------------------------------------------------

    public static boolean isDesired(Context c) {
        return sp(c).getBoolean(K_DESIRED, false);
    }

    public static void setDesired(Context c, boolean value) {
        sp(c).edit().putBoolean(K_DESIRED, value).apply();
    }

    public static boolean isAskedNotif(Context c) {
        return sp(c).getBoolean(K_ASKED_NOTIF, false);
    }

    public static void setAskedNotif(Context c) {
        sp(c).edit().putBoolean(K_ASKED_NOTIF, true).apply();
    }

    public static boolean isSafeSearch(Context c) {
        return sp(c).getBoolean(K_SAFESEARCH, true);
    }

    public static void setSafeSearch(Context c, boolean v) {
        sp(c).edit().putBoolean(K_SAFESEARCH, v).apply();
    }

    public static boolean isAutostart(Context c) {
        return sp(c).getBoolean(K_AUTOSTART, true);
    }

    public static void setAutostart(Context c, boolean v) {
        sp(c).edit().putBoolean(K_AUTOSTART, v).apply();
    }

    /** Pause friction: seconds the user must wait before protection turns off. 0/30/60. */
    public static int getCooldown(Context c) {
        return sp(c).getInt(K_COOLDOWN, 30);
    }

    public static void setCooldown(Context c, int seconds) {
        sp(c).edit().putInt(K_COOLDOWN, seconds).apply();
    }

    // --- verse reminder -------------------------------------------------

    public static boolean isAudioOn(Context c) {
        return sp(c).getBoolean(K_AUDIO_ON, true);
    }

    public static void setAudioOn(Context c, boolean v) {
        sp(c).edit().putBoolean(K_AUDIO_ON, v).apply();
    }

    /** "default" (reference video), "alafasy" or "husary". */
    public static String getReciter(Context c) {
        return sp(c).getString(K_RECITER, "default");
    }

    public static void setReciter(Context c, String v) {
        sp(c).edit().putString(K_RECITER, v == null ? "default" : v).apply();
    }

    // --- blocklist ------------------------------------------------------

    public static long getBlocklistUpdated(Context c) {
        return sp(c).getLong(K_BLOCKLIST_UPDATED, 0L);
    }

    public static void setBlocklistUpdated(Context c, long time) {
        sp(c).edit().putLong(K_BLOCKLIST_UPDATED, time).apply();
    }

    public static boolean isAutoWeekly(Context c) {
        return sp(c).getBoolean(K_AUTO_WEEKLY, true);
    }

    public static void setAutoWeekly(Context c, boolean v) {
        sp(c).edit().putBoolean(K_AUTO_WEEKLY, v).apply();
    }

    // --- schedule -------------------------------------------------------

    public static boolean isScheduleEnabled(Context c) {
        return sp(c).getBoolean(K_SCHED_ENABLED, false);
    }

    public static void setScheduleEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean(K_SCHED_ENABLED, v).apply();
    }

    public static int getScheduleStart(Context c) {
        return sp(c).getInt(K_SCHED_START, 9 * 60);
    }

    public static int getScheduleEnd(Context c) {
        return sp(c).getInt(K_SCHED_END, 23 * 60);
    }

    public static void setScheduleTimes(Context c, int startMin, int endMin) {
        sp(c).edit().putInt(K_SCHED_START, startMin).putInt(K_SCHED_END, endMin).apply();
    }

    // --- app lock -------------------------------------------------------

    public static boolean isAppLockEnabled(Context c) {
        return sp(c).getBoolean(K_APPLOCK, true);
    }

    public static void setAppLockEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean(K_APPLOCK, v).apply();
    }

    /** Grace window (epoch ms) during which Settings is not blocked, used
     *  so the user can enable the accessibility service itself. */
    public static long getAppLockExemptUntil(Context c) {
        return sp(c).getLong(K_EXEMPT_UNTIL, 0L);
    }

    public static void setAppLockExemptUntil(Context c, long time) {
        sp(c).edit().putLong(K_EXEMPT_UNTIL, time).apply();
    }

    public static void grantAppLockGrace(Context c) {
        setAppLockExemptUntil(c, System.currentTimeMillis() + 120_000L);
    }

    // --- block penalty (15-minute screen lock after an NSFW attempt) ----

    /** Epoch ms until which the penalty lock must stay up; 0 = none. */
    public static long getPenaltyUntil(Context c) {
        return sp(c).getLong(K_PENALTY_UNTIL, 0L);
    }

    public static void setPenaltyUntil(Context c, long time) {
        sp(c).edit().putLong(K_PENALTY_UNTIL, time).apply();
    }
}
