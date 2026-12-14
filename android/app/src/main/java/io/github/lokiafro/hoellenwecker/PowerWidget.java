package io.github.lokiafro.hoellenwecker;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import org.json.JSONObject;

public final class PowerWidget extends AppWidgetProvider {
    private static final String START = "io.github.lokiafro.hoellenwecker.WIDGET_START";
    private static final String STOP = "io.github.lokiafro.hoellenwecker.WIDGET_STOP";

    static void refresh(Context context) {
        var manager = AppWidgetManager.getInstance(context);
        var widget = new ComponentName(context, PowerWidget.class);
        if (manager.getAppWidgetIds(widget).length == 0) {
            return;
        }
        var view = new RemoteViews(context.getPackageName(), R.layout.power_widget);
        var status = Power.status(context);
        var open = Reminder.open(context, 7, null, -1);
        String label = "Open hoellenwecker to connect";
        if (Power.configured(context)) {
            label = Power.deadlineLabel(status) + "\n" + Power.checkInLabel(status);
            if (Power.prefs(context).contains("error")) {
                label = "Server connection failed\nTap to open hoellenwecker";
            }
        }
        view.setTextViewText(R.id.widget_status, label);
        view.setOnClickPendingIntent(R.id.widget_status, open);
        view.setOnClickPendingIntent(R.id.widget_start, command(context, START, 8, open));
        view.setOnClickPendingIntent(R.id.widget_stop, command(context, STOP, 9, open));
        manager.updateAppWidget(widget, view);
    }

    private static PendingIntent command(Context context, String action, int id, PendingIntent open) {
        if (!Power.configured(context)) {
            return open;
        }
        return PendingIntent.getBroadcast(context, id, new Intent(context, PowerWidget.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        refresh(context);
    }

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (START.equals(action) || STOP.equals(action)) {
            var pending = goAsync();
            Power.request(context, START.equals(action) ? "start" : "stop", new JSONObject(), pending::finish);
        } else {
            super.onReceive(context, intent);
        }
    }
}
