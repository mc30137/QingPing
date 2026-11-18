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
import android.widget.CompoundButton;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private TextView tvService;
    private TextView tvHint;
    private TextView tvTotal;
    private TextView tvToday;
    private TextView tvJump;
    private Switch swSkip;
    private Switch swJump;
    private Switch swStrict;
    private Switch swShake;
    private Switch swHint;
    private Switch swTest;
    private boolean binding = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        RuleStore.ensureDefaultImageAdRule(this);
        RuleStore.ensureDefaultSpecialRule(this);

        tvService = findViewById(R.id.tv_service);
        tvHint = findViewById(R.id.tv_service_hint);
        tvTotal = findViewById(R.id.tv_total);
        tvToday = findViewById(R.id.tv_today);
        tvJump = findViewById(R.id.tv_jump);
        swSkip = findViewById(R.id.sw_skip);
        swJump = findViewById(R.id.sw_jump);
        swStrict = findViewById(R.id.sw_strict);
        swShake = findViewById(R.id.sw_shake);
        swHint = findViewById(R.id.sw_hint);
        swTest = findViewById(R.id.sw_test);

        bindSwitch(swSkip, Prefs.K_SKIP, true);
        bindSwitch(swJump, Prefs.K_JUMP, true);
        bindSwitch(swStrict, Prefs.K_STRICT, false);
        bindSwitch(swShake, Prefs.K_SHAKE, true);
        bindSwitch(swHint, Prefs.K_HINT, false);
        bindSwitch(swTest, Prefs.K_TEST_MODE, false);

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
        refresh();
    }

    private void bindSwitch(Switch s, final String key, final boolean def) {
        s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (binding) {
                    return;
                }
                Prefs.setBool(MainActivity.this, key, isChecked);
                if (Prefs.K_SHAKE.equals(key)) {
                    // 让守护服务立刻重新注册 / 注销加速度传感器
                    try {
                        Intent i = new Intent(MainActivity.this, KeepAliveService.class)
                                .setAction("refresh");
                        startForegroundService(i);
                    } catch (Throwable ignored) {
                    }
                }
                if (Prefs.K_STRICT.equals(key) && isChecked) {
                    toast("严格模式可能误伤你主动打开的应用，建议只在广告多的场景临时开启");
                }
                if (Prefs.K_TEST_MODE.equals(key) && isChecked) {
                    toast("测试模式已开启：拦截发生前会自动截屏。若截图失败，请把无障碍开关关闭再打开一次让截屏能力生效");
                }
            }
        });
    }

    private void refresh() {
        binding = true;
        boolean enabled = AccessibilityUtil.isEnabled(this);
        if (enabled) {
            tvService.setText(ClearScreenService.sConnected ? "运行中" : "已授权 · 等待服务连接");
            tvService.setTextColor(getColor(R.color.ok));
            tvHint.setText("无障碍服务已开启。" + (ClearScreenService.sConnected
                    ? "若拦截无效，请到设置里把服务关闭再打开一次。"
                    : "若长时间未连接，请到无障碍设置里关闭再重新开启一次。"));
        } else {
            tvService.setText("未开启");
            tvService.setTextColor(getColor(R.color.warn));
            tvHint.setText("需要手动开启无障碍服务。Android 13 及以上如果提示「受限设置」，请先在 应用详情 → 右上角 ⋮ → 允许受限设置。");
        }

        int[] t = StatsDb.get(this).totals();
        tvTotal.setText(String.valueOf(t[0]));
        tvJump.setText(String.valueOf(t[1]));
        tvToday.setText(String.valueOf(StatsDb.get(this).todayTotal()));

        swSkip.setChecked(Prefs.bool(this, Prefs.K_SKIP, true));
        swJump.setChecked(Prefs.bool(this, Prefs.K_JUMP, true));
        swStrict.setChecked(Prefs.bool(this, Prefs.K_STRICT, false));
        swShake.setChecked(Prefs.bool(this, Prefs.K_SHAKE, true));
        swHint.setChecked(Prefs.bool(this, Prefs.K_HINT, false));
        swTest.setChecked(Prefs.bool(this, Prefs.K_TEST_MODE, false));
        binding = false;
    }

    private void showAccessibilityGuide() {
        new AlertDialog.Builder(this)
                .setTitle("开启无障碍服务")
                .setMessage("1. 在「无障碍 → 已下载的服务 / 已安装的应用」里找到「清屏」并开启。\n\n"
                        + "2. Android 13 及以上，手动安装的 APK 可能提示「受限设置」：先到 系统设置 → 应用 → 清屏 → 右上角 ⋮ → 允许受限设置，再回来开启。\n\n"
                        + "3. 开启后若仍显示未连接，把开关关掉再打开一次，让系统重新绑定服务。\n\n"
                        + "清屏不申请联网权限，屏幕内容只在本机用于匹配「跳过」按钮。")
                .setPositiveButton("前往无障碍设置", (d, w) -> AccessibilityUtil.openSettings(this))
                .setNeutralButton("应用详情", (d, w) -> AccessibilityUtil.openAppDetails(this))
                .setNegativeButton("取消", null)
                .show();
    }

    private void requestBatteryWhitelist() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast("已经在电池优化白名单中");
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
                toast("请手动在设置里把清屏设为「不优化 / 无限制」");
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

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
