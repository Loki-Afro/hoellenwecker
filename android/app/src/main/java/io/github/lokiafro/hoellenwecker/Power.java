package io.github.lokiafro.hoellenwecker;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.DateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class Power {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    private Power() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("power", Context.MODE_PRIVATE);
    }

    static boolean configured(Context context) {
        SharedPreferences prefs = prefs(context);
        return prefs.contains("origin") && prefs.contains("alias");
    }

    static JSONObject status(Context context) {
        try {
            return new JSONObject(prefs(context).getString("status", "{}"));
        } catch (JSONException error) {
            return new JSONObject();
        }
    }

    static synchronized void configure(Context context, String origin, String alias) {
        SharedPreferences prefs = prefs(context);
        var edit = prefs.edit().putString("origin", origin).putString("alias", alias)
                .putString("connection", UUID.randomUUID().toString());
        if (!configured(context)) {
            edit.putBoolean("monitor", true);
        }
        edit.remove("status").remove("error").remove("notified").apply();
        Reminder.update(context);
        PowerWidget.refresh(context);
    }

    static void request(Context context, String action, JSONObject payload, Runnable done) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = prefs(app);
        String origin = prefs.getString("origin", "");
        String alias = prefs.getString("alias", "");
        String connection = prefs.getString("connection", "");
        WORK.execute(() -> {
            try {
                if (origin.isEmpty() || !sameConnection(prefs, connection)) {
                    return;
                }
                JSONObject result = Api.request(app, origin, alias, action, payload);
                synchronized (Power.class) {
                    if (sameConnection(prefs, connection)) {
                        prefs.edit().putString("status", result.toString()).remove("error").apply();
                        Reminder.update(app);
                    }
                }
            } catch (Exception error) {
                synchronized (Power.class) {
                    if (sameConnection(prefs, connection)) {
                        String detail = error.getMessage();
                        prefs.edit().putString("error", detail == null ? "Cannot reach the server." : detail).apply();
                    }
                }
            } finally {
                PowerWidget.refresh(app);
                if (done != null) {
                    done.run();
                }
            }
        });
    }

    private static boolean sameConnection(SharedPreferences prefs, String connection) {
        return connection.equals(prefs.getString("connection", ""));
    }

    static JSONObject body(String key, long value) {
        JSONObject body = new JSONObject();
        try {
            return body.put(key, value);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static long now() {
        return System.currentTimeMillis() / 1000;
    }

    static String time(long seconds) {
        var zone = ZoneId.systemDefault();
        boolean today = Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate().equals(LocalDate.now(zone));
        DateFormat format = today ? DateFormat.getTimeInstance(DateFormat.SHORT)
                : DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        return format.format(new Date(seconds * 1000));
    }

    static String deadlineLabel(JSONObject status) {
        long deadline = status.optLong("run_until");
        switch (status.optString("state")) {
            case "run":
            case "expired":
                if (deadline <= now()) {
                    return "Run expired at " + time(deadline);
                }
                return "Runs until " + time(deadline);
            case "stop":
                return "Stop requested";
            case "idle":
                return "No scheduled run";
            default:
                return "Waiting for server status";
        }
    }

    static String checkInLabel(JSONObject status) {
        long seen = status.optLong("last_check_in");
        if (status.optBoolean("checked_in") && seen > 0 && now() - seen <= 150) {
            return "PC checked in at " + time(seen);
        }
        if ("sent".equals(status.optString("wake")) && "run".equals(status.optString("state"))
                && status.optLong("run_until") > now() && !status.optBoolean("run_checked_in")) {
            return "Wake sent · waiting for PC check-in";
        }
        if ("failed".equals(status.optString("wake")) && !status.optBoolean("run_checked_in")) {
            return "Wake packet failed · tap Start to retry";
        }
        if (seen > 0) {
            return "Last check-in at " + time(seen);
        }
        return "No PC check-in yet";
    }
}
