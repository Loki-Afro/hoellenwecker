package io.github.lokiafro.hoellenwecker;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class Events extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Reminder.STOP.equals(action)) {
            String connection = Power.prefs(context).getString("connection", "");
            if (!connection.equals(intent.getStringExtra("connection"))) {
                return;
            }
            var pending = goAsync();
            Power.request(context, "stop", Power.body("revision", intent.getLongExtra("revision", -1)),
                    pending::finish);
            return;
        }
        Reminder.update(context);
        PowerWidget.refresh(context);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) && Power.configured(context)
                && Power.prefs(context).getBoolean("monitor", false)) {
            MonitorService.start(context);
        }
    }
}
