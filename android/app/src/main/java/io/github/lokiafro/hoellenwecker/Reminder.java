package io.github.lokiafro.hoellenwecker;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONObject;

final class Reminder {
    static final String ALARM = "io.github.lokiafro.hoellenwecker.ALARM";
    static final String STOP = "io.github.lokiafro.hoellenwecker.STOP";
    static final String EXTEND = "io.github.lokiafro.hoellenwecker.EXTEND";
    static final String UNTIL = "io.github.lokiafro.hoellenwecker.UNTIL";
    static final String MONITOR_CHANNEL = "monitor";
    private static final String CHANNEL = "expiry";
    private static final int NOTICE = 10;
    private static final int FLAGS = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;

    private Reminder() {}

    static void channels(Context context) {
        var manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Shutdown reminders", NotificationManager.IMPORTANCE_HIGH));
        manager.createNotificationChannel(new NotificationChannel(
                MONITOR_CHANNEL, "Background monitoring", NotificationManager.IMPORTANCE_LOW));
    }

    static PendingIntent open(Context context, int id, String action, long revision) {
        Intent intent = new Intent(context, MainActivity.class).setAction(action)
                .putExtra("revision", revision)
                .putExtra("connection", Power.prefs(context).getString("connection", ""))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, id, intent, FLAGS);
    }

    static boolean notificationsAllowed(Context context) {
        var manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED)
                && manager.areNotificationsEnabled()
                && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    static boolean exactAllowed(Context context) {
        var alarms = context.getSystemService(AlarmManager.class);
        return Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms();
    }

    static synchronized void update(Context context) {
        JSONObject state = Power.status(context);
        long deadline = state.optLong("run_until");
        long revision = state.optLong("revision");
        long now = Power.now();
        var prefs = Power.prefs(context);
        var alarms = context.getSystemService(AlarmManager.class);
        var notifications = context.getSystemService(NotificationManager.class);
        PendingIntent alarm = PendingIntent.getBroadcast(context, 1,
                new Intent(context, Events.class).setAction(ALARM), FLAGS);

        if (!"run".equals(state.optString("state")) || deadline <= now) {
            alarms.cancel(alarm);
            notifications.cancel(NOTICE);
            return;
        }

        String key = revision + ":" + deadline;
        if (now < deadline - 600) {
            notifications.cancel(NOTICE);
            long fireAt = (deadline - 600) * 1000;
            if (exactAllowed(context)) {
                try {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, alarm);
                    return;
                } catch (SecurityException ignored) {
                    // The permission can be revoked while the alarm is being scheduled.
                }
            }
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, alarm);
            return;
        }

        alarms.cancel(alarm);
        if (key.equals(prefs.getString("notified", "")) || !notificationsAllowed(context)) {
            return;
        }
        channels(context);
        Intent stop = new Intent(context, Events.class).setAction(STOP)
                .putExtra("revision", revision).putExtra("connection", prefs.getString("connection", ""));
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_power)
                .setContentTitle("PC shutdown at " + Power.time(deadline))
                .setContentText("Stop now or give the PC more time.")
                .setContentIntent(open(context, 2, null, revision))
                .setTimeoutAfter((deadline - now) * 1000)
                .addAction(new Notification.Action.Builder(null, "Stop",
                        PendingIntent.getBroadcast(context, 3, stop, FLAGS)).build())
                .addAction(new Notification.Action.Builder(null, "Extend",
                        open(context, 4, EXTEND, revision)).build())
                .addAction(new Notification.Action.Builder(null, "Until…",
                        open(context, 5, UNTIL, revision)).build())
                .build();
        notifications.notify(NOTICE, notification);
        prefs.edit().putString("notified", key).apply();
    }
}
