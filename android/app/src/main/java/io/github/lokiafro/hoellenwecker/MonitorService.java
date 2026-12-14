package io.github.lokiafro.hoellenwecker;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

public final class MonitorService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean running;
    private final Runnable poll = () -> Power.request(this, "status", null, this::scheduleNext);

    static void start(Context context) {
        try {
            context.startForegroundService(new Intent(context, MonitorService.class));
        } catch (IllegalStateException error) {
            Log.w("hoellenwecker", "Background monitoring could not start", error);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Reminder.channels(this);
        startForeground(20, new Notification.Builder(this, Reminder.MONITOR_CHANNEL)
                .setSmallIcon(R.drawable.ic_power)
                .setContentTitle("Monitoring PC check-ins")
                .setContentText("Tap for hoellenwecker controls.")
                .setContentIntent(Reminder.open(this, 6, null, -1))
                .setOngoing(true)
                .build());
        if (!Power.configured(this) || !Power.prefs(this).getBoolean("monitor", false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            handler.post(poll);
        }
        return START_STICKY;
    }

    private void scheduleNext() {
        handler.post(() -> {
            if (running) {
                handler.postDelayed(poll, 60_000);
            }
        });
    }

    @Override public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
