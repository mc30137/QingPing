package com.qingping.clean;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private final Runnable connectionObserver = this::refreshService;
    private final PageQuery<StatsDb.Summary> overview = StatsRecorder.query();
    private TextView tvService;
    private TextView tvHint;
    private TextView tvTotal;
    private TextView tvToday;
    private TextView tvJump;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        RuleStore.ensureDefaults(this);

        tvService = findViewById(R.id.tv_service);
        tvHint = findViewById(R.id.tv_service_hint);
        tvTotal = findViewById(R.id.tv_total);
        tvToday = findViewById(R.id.tv_today);
        tvJump = findViewById(R.id.tv_jump);

        findViewById(R.id.btn_access).setOnClickListener(v -> showAccessibilityGuide());
        findViewById(R.id.btn_battery).setOnClickListener(v -> requestBatteryWhitelist());
        findViewById(R.id.btn_autostart).setOnClickListener(v -> VendorSettings.openAutoStart(this));
        findViewById(R.id.btn_stats).setOnClickListener(v ->
                startActivity(new Intent(this, StatsActivity.class)));
        findViewById(R.id.btn_rules).setOnClickListener(v ->
                startActivity(new Intent(this, RulesActivity.class)));
        findViewById(R.id.btn_test_log).setOnClickListener(v ->
                startActivity(new Intent(this, TestLogActivity.class)));

        requestNotificationPermissionIfNeeded();
        BootReceiver.startGuard(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ClearScreenService.observeConnection(connectionObserver);
        refresh();
    }

    @Override
    protected void onPause() {
        ClearScreenService.removeConnectionObserver(connectionObserver);
        super.onPause();
    }

    @Override
    protected void onStop() {
        overview.cancel();
        super.onStop();
    }

    private void bindSwitch(int id, String key, boolean defaultValue) {
        Switch button = findViewById(id);
        button.setOnCheckedChangeListener(null);
        button.setChecked(Prefs.bool(this, key, defaultValue));
        button.setOnCheckedChangeListener((view, checked) -> {
            Prefs.setBool(this, key, checked);
            if (Prefs.K_SHAKE.equals(key)) {
                // onStartCommand 会按开关与屏幕状态重新同步传感器。
                BootReceiver.startGuard(this);
            } else if (checked && Prefs.K_STRICT.equals(key)) {
                toast(R.string.strict_warning);
            } else if (checked && Prefs.K_TEST_MODE.equals(key)) {
                toast(R.string.test_warning);
            }
        });
    }

    private void refreshService() {
        boolean enabled = AccessibilityUtil.isEnabled(this);
        if (enabled) {
            boolean connected = ClearScreenService.isConnected();
            tvService.setText(connected ? R.string.service_running : R.string.service_waiting);
            tvService.setTextColor(getColor(R.color.ok));
            tvHint.setText(connected ? R.string.service_running_hint : R.string.service_waiting_hint);
        } else {
            tvService.setText(R.string.service_disabled);
            tvService.setTextColor(getColor(R.color.warn));
            tvHint.setText(R.string.service_disabled_hint);
        }
    }

    private void refresh() {
        Context app = getApplicationContext();
        overview.load(() -> StatsDb.get(app).summary(), summary -> {
            if (isFinishing() || isDestroyed()) return;
            String unavailable = getString(R.string.stats_placeholder);
            tvTotal.setText(summary == null ? unavailable : String.valueOf(summary.skips));
            tvJump.setText(summary == null ? unavailable : String.valueOf(summary.jumps));
            tvToday.setText(summary == null ? unavailable : String.valueOf(summary.today));
        });

        bindSwitch(R.id.sw_skip, Prefs.K_SKIP, true);
        bindSwitch(R.id.sw_jump, Prefs.K_JUMP, true);
        bindSwitch(R.id.sw_strict, Prefs.K_STRICT, false);
        bindSwitch(R.id.sw_shake, Prefs.K_SHAKE, true);
        bindSwitch(R.id.sw_hint, Prefs.K_HINT, false);
        bindSwitch(R.id.sw_test, Prefs.K_TEST_MODE, false);
    }

    private void showAccessibilityGuide() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.guide_title)
                .setMessage(R.string.guide_message)
                .setPositiveButton(R.string.guide_settings, (d, w) -> AccessibilityUtil.openSettings(this))
                .setNeutralButton(R.string.guide_details, (d, w) -> AccessibilityUtil.openAppDetails(this))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void requestBatteryWhitelist() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast(R.string.battery_already_allowed);
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                toast(R.string.battery_manual);
            }
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private void toast(int msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
