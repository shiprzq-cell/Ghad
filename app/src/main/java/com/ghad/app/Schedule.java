package com.ghad.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import java.util.Calendar;

/**
 * Daily protection schedule, e.g. 09:00 -> 23:00.
 *
 * While inside the window protection cannot be turned off manually; the
 * start alarm turns it on and the end alarm turns it off. Alarms are armed
 * for the next transition only, with exact alarms when permitted and a
 * reliable inexact fallback otherwise (no wake locks are held by the app).
 */
final class Schedule {

    private static final String TAG = "GhadSchedule";

    private Schedule() {
    }

    static boolean enabled(Context c) {
        return Prefs.isScheduleEnabled(c);
    }

    static int startMin(Context c) {
        return Prefs.getScheduleStart(c);
    }

    static int endMin(Context c) {
        return Prefs.getScheduleEnd(c);
    }

    static boolean inWindow(Context c) {
        if (!Prefs.isScheduleEnabled(c)) {
            return false;
        }
        return inWindowNow(Prefs.getScheduleStart(c), Prefs.getScheduleEnd(c));
    }

    static boolean inWindowNow(int startMin, int endMin) {
        if (startMin == endMin) {
            return false; // degenerate window: no constraint
        }
        Calendar now = Calendar.getInstance();
        int min = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        if (startMin < endMin) {
            return min >= startMin && min < endMin;
        }
        // window wraps midnight (e.g. 22:00 -> 06:00)
        return min >= startMin || min < endMin;
    }

    static String format(int minOfDay) {
        int h = minOfDay / 60;
        int m = minOfDay % 60;
        String ampm = h < 12 ? "AM" : "PM";
        int h12 = h % 12;
        if (h12 == 0) {
            h12 = 12;
        }
        return h12 + ":" + (m < 10 ? "0" : "") + m + " " + ampm;
    }

    /** Arms the next transition alarm (start if outside, end if inside). */
    static void armNext(Context context) {
        try {
            Context app = context.getApplicationContext();
            if (!Prefs.isScheduleEnabled(app)) {
                cancel(app, true);
                cancel(app, false);
                return;
            }
            int start = Prefs.getScheduleStart(app);
            int end = Prefs.getScheduleEnd(app);
            boolean inside = inWindowNow(start, end);
            // Inside the window the next event is the end; outside it is the start.
            arm(app, !inside, nextTransitionMillis(start, end, inside));
        } catch (Exception e) {
            Log.w(TAG, "armNext failed", e);
        }
    }

    /** Millis from now until the next window edge (start when outside, end when inside). */
    private static long nextTransitionMillis(int startMin, int endMin, boolean inside) {
        Calendar c = Calendar.getInstance();
        int nowMin = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        int target = inside ? endMin : startMin;
        int deltaMin;
        if (inside) {
            // minutes until end (may wrap midnight)
            deltaMin = target - nowMin;
            if (deltaMin <= 0) {
                deltaMin += 24 * 60;
            }
        } else {
            deltaMin = target - nowMin;
            if (deltaMin <= 0) {
                deltaMin += 24 * 60;
            }
        }
        // add remaining seconds so we land on the exact minute
        int sec = c.get(Calendar.SECOND);
        long millis = deltaMin * 60_000L - sec * 1000L;
        if (millis < 1000L) {
            millis += 24 * 3600_000L;
        }
        return System.currentTimeMillis() + millis;
    }

    /**
     * Arms the transition. Order matters: an *exact* alarm is what grants the
     * exemption to start the filter service from the background when it fires
     * (Android 12+), so we always try exact first — via SCHEDULE_EXACT_ALARM
     * when granted, else the permission-free user-visible setAlarmClock API —
     * and only then degrade to an inexact alarm.
     */
    private static void arm(Context context, boolean isStart, long triggerAt) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = pending(context, isStart);
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                    return;
                }
            } catch (SecurityException ignored) {
            }
            try {
                // User-visible alarm: exact, Doze-safe, needs no permission.
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(triggerAt, showPending(context)),
                        pi);
                return;
            } catch (Exception e) {
                Log.w(TAG, "setAlarmClock unavailable, using inexact", e);
            }
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } catch (Exception e2) {
                Log.w(TAG, "alarm fallback failed", e2);
            }
        } else {
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                }
            } catch (SecurityException e) {
                try {
                    if (Build.VERSION.SDK_INT >= 23) {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                    } else {
                        am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                    }
                } catch (Exception e2) {
                    Log.w(TAG, "alarm fallback failed", e2);
                }
            }
        }
    }

    /** Tap target for the status-bar alarm icon (setAlarmClock show intent). */
    private static PendingIntent showPending(Context context) {
        Intent i = new Intent(context, MainActivity.class);
        return PendingIntent.getActivity(context, 7003, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** True when exact alarms still need the user's one-time grant (Android 12+). */
    static boolean needsExactAlarmGrant(Context context) {
        if (Build.VERSION.SDK_INT < 31) {
            return false;
        }
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return false;
        }
        try {
            return !am.canScheduleExactAlarms();
        } catch (Exception e) {
            return false;
        }
    }

    static void cancel(Context context, boolean isStart) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        try {
            am.cancel(pending(context, isStart));
        } catch (Exception ignored) {
        }
    }

    private static PendingIntent pending(Context context, boolean isStart) {
        Intent i = new Intent(context, ScheduleReceiver.class)
                .setAction(isStart ? ScheduleReceiver.ACTION_START
                        : ScheduleReceiver.ACTION_END);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(context, isStart ? 7001 : 7002, i, flags);
    }

    /** Called after any schedule setting change, boot, or service start. */
    static void onSettingsChanged(Context context) {
        armNext(context);
    }
}
