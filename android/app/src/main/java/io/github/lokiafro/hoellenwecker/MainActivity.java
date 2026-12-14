package io.github.lokiafro.hoellenwecker;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.security.KeyChain;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.time.ZonedDateTime;

public final class MainActivity extends Activity {
    private static final int PAPER = 0xfff5f4fb;
    private static final int INK = 0xff221c35;
    private static final int MUTED = 0xff514960;
    private static final int ACCENT = 0xff3f37a3;
    private static final int SOFT = 0xffe9e5fa;

    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> render();
    private TextView deadline;
    private TextView checkIn;
    private TextView error;
    private Button start;
    private Button stop;
    private Button extend;
    private Button until;
    private Button refresh;
    private Button notifications;
    private Button exactAlarms;
    private Switch monitor;
    private boolean busy;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        Reminder.channels(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout page = column();
        page.setPadding(dp(22), dp(25), dp(22), dp(22));
        scroll.addView(page);
        setContentView(scroll);

        page.addView(label("hoellenwecker", 31, INK, true));

        LinearLayout card = column();
        card.setBackground(shape(Color.WHITE, 20));
        card.setPadding(dp(18), dp(15), dp(18), dp(17));
        add(page, card, 16);
        deadline = label("", 22, INK, true);
        card.addView(deadline);
        checkIn = label("", 15, MUTED, false);
        add(card, checkIn, 4);
        error = label("", 14, 0xff9f2429, false);
        add(card, error, 6);

        start = button("Start · 30 min", true);
        stop = button("Stop", false);
        add(page, row(start, stop), 14);
        extend = button("Extend", false);
        until = button("Run until…", false);
        add(page, row(extend, until), 9);

        refresh = button("Refresh", false);
        Button setup = button("Connection", false);
        add(page, row(refresh, setup), 15);

        monitor = new Switch(this);
        monitor.setText("Monitor PC in the background");
        monitor.setTextColor(INK);
        monitor.setMinHeight(dp(48));
        add(page, monitor, 12);
        notifications = button("Enable reminder notifications", false);
        exactAlarms = button("Allow exact reminders", false);
        add(page, notifications, 8);
        add(page, exactAlarms, 8);

        start.setOnClickListener(v -> request("start", new JSONObject()));
        stop.setOnClickListener(v -> request("stop", new JSONObject()));
        extend.setOnClickListener(v -> chooseDuration(currentRevision()));
        until.setOnClickListener(v -> chooseTime(currentRevision()));
        refresh.setOnClickListener(v -> request("status", null));
        setup.setOnClickListener(v -> connection());
        notifications.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            } else {
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            }
        });
        exactAlarms.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 31) {
                startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + getPackageName())));
            }
        });
        monitor.setOnCheckedChangeListener((control, enabled) -> {
            var prefs = Power.prefs(this);
            if (enabled == prefs.getBoolean("monitor", false)) {
                return;
            }
            prefs.edit().putBoolean("monitor", enabled).apply();
            if (enabled) {
                MonitorService.start(this);
            } else {
                stopService(new Intent(this, MonitorService.class));
            }
        });
        render();
        if (saved == null) {
            handleAction(getIntent());
        }
    }

    @Override protected void onStart() {
        super.onStart();
        Power.prefs(this).registerOnSharedPreferenceChangeListener(listener);
        if (Power.configured(this) && Power.prefs(this).getBoolean("monitor", false)) {
            MonitorService.start(this);
        }
        if (Power.configured(this)) {
            Power.request(this, "status", null, null);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        Reminder.update(this);
        render();
    }

    @Override protected void onStop() {
        Power.prefs(this).unregisterOnSharedPreferenceChangeListener(listener);
        super.onStop();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAction(intent);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        Reminder.update(this);
        render();
    }

    private void handleAction(Intent intent) {
        String action = intent.getAction();
        if (!Power.prefs(this).getString("connection", "").equals(intent.getStringExtra("connection"))) {
            return;
        }
        long revision = intent.getLongExtra("revision", -1);
        if (Reminder.EXTEND.equals(action)) {
            chooseDuration(revision);
        } else if (Reminder.UNTIL.equals(action)) {
            chooseTime(revision);
        }
    }

    private void connection() {
        var input = new EditText(this);
        input.setSingleLine(true);
        input.setText(Power.prefs(this).getString("origin", ""));
        input.setHint("https://your-host.example:16666");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout content = column();
        content.setPadding(dp(20), dp(4), dp(20), 0);
        content.addView(label("Enter the HTTPS address and select the installed phone certificate.",
                15, MUTED, false));
        add(content, input, 10);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Connection")
                .setView(content).setNegativeButton("Cancel", null)
                .setPositiveButton("Select certificate", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            URI origin;
            try {
                origin = Api.origin(input.getText().toString());
            } catch (Exception invalid) {
                input.setError("Enter a valid HTTPS address.");
                return;
            }
            dialog.dismiss();
            KeyChain.choosePrivateKeyAlias(this, alias -> runOnUiThread(() -> {
                if (alias == null || isDestroyed()) {
                    return;
                }
                Power.configure(this, origin.toString(), alias);
                if (Power.prefs(this).getBoolean("monitor", false)) {
                    MonitorService.start(this);
                }
                request("status", null);
            }), null, null, origin.getHost(), origin.getPort(),
                    Power.prefs(this).getString("alias", null));
        });
    }

    private void request(String action, JSONObject payload) {
        busy = true;
        render();
        Power.request(this, action, payload, () -> runOnUiThread(() -> {
            busy = false;
            if (!isDestroyed()) {
                render();
            }
        }));
    }

    private long currentRevision() {
        return Power.status(this).optLong("revision", -1);
    }

    private boolean active(long revision) {
        JSONObject state = Power.status(this);
        return state.optLong("run_until") > Power.now()
                && "run".equals(state.optString("state")) && revision == currentRevision();
    }

    private void chooseDuration(long revision) {
        if (!active(revision)) {
            runChanged();
            return;
        }
        String[] durations = {"+15 minutes", "+30 minutes", "+1 hour", "+2 hours"};
        int[] seconds = {900, 1800, 3600, 7200};
        new AlertDialog.Builder(this).setTitle("Extend the run")
                .setItems(durations, (dialog, index) -> renew("seconds", seconds[index], revision))
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseTime(long revision) {
        if (!active(revision)) {
            runChanged();
            return;
        }
        ZonedDateTime initial = ZonedDateTime.now().plusHours(1);
        new TimePickerDialog(this, (view, hour, minute) -> {
            ZonedDateTime now = ZonedDateTime.now();
            ZonedDateTime chosen = now.toLocalDate().atTime(hour, minute).atZone(now.getZone());
            if (!chosen.isAfter(now)) {
                chosen = now.toLocalDate().plusDays(1).atTime(hour, minute).atZone(now.getZone());
            }
            renew("until", chosen.toEpochSecond(), revision);
        }, initial.getHour(), initial.getMinute(), android.text.format.DateFormat.is24HourFormat(this)).show();
    }

    private void renew(String key, long value, long revision) {
        JSONObject payload = Power.body(key, value);
        try {
            payload.put("revision", revision);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        request("extend", payload);
    }

    private void runChanged() {
        Toast.makeText(this, "The run changed. Refresh for the latest status.", Toast.LENGTH_SHORT).show();
    }

    private void render() {
        var prefs = Power.prefs(this);
        boolean configured = Power.configured(this);
        JSONObject status = Power.status(this);
        deadline.setText(configured ? Power.deadlineLabel(status) : "Connect your PC");
        checkIn.setText(configured ? Power.checkInLabel(status)
                : "Open Connection to enter the server address and select a phone certificate.");
        String message = prefs.getString("error", "");
        error.setText(message);
        error.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        start.setEnabled(configured && !busy);
        stop.setEnabled(configured && !busy);
        refresh.setEnabled(configured && !busy);
        boolean adjustable = configured && !busy && active(currentRevision());
        extend.setEnabled(adjustable);
        until.setEnabled(adjustable);
        monitor.setEnabled(configured);
        monitor.setChecked(prefs.getBoolean("monitor", false));
        notifications.setVisibility(configured && !Reminder.notificationsAllowed(this) ? View.VISIBLE : View.GONE);
        exactAlarms.setVisibility(configured && !Reminder.exactAllowed(this) ? View.VISIBLE : View.GONE);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row(Button first, Button second) {
        LinearLayout row = new LinearLayout(this);
        var left = new LinearLayout.LayoutParams(0, -2, 1);
        left.setMarginEnd(dp(8));
        row.addView(first, left);
        row.addView(second, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    private void add(LinearLayout parent, View child, int margin) {
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(child, params);
    }

    private Button button(String text, boolean primary) {
        Button view = new Button(this);
        view.setText(text);
        view.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{primary ? 0xffd0cbe2 : 0xff756d85, primary ? Color.WHITE : ACCENT}));
        view.setAllCaps(false);
        view.setTextSize(15);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        if (Build.VERSION.SDK_INT >= 26) {
            view.setDefaultFocusHighlightEnabled(true);
        }
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x443f37a3),
                shape(primary ? ACCENT : SOFT, 12), null));
        return view;
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
