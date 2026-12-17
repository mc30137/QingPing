package com.qingping.clean;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 测试模式的日志页：列出每次拦截前的截图，点击可查看大图。 */
public class TestLogActivity extends Activity {
    private final SimpleDateFormat fmt =
            new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());

    private TextView tvInfo;
    private TextView tvEmpty;
    private ListView lv;
    private LogAdapter adapter;
    private ShotLoader images;
    private AlertDialog preview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_test_log);

        tvInfo = findViewById(R.id.tv_test_info);
        tvEmpty = findViewById(R.id.tv_test_empty);
        lv = findViewById(R.id.lv_test_log);
        images = new ShotLoader();
        lv.setRecyclerListener(images::cancel);
        adapter = new LogAdapter();
        lv.setAdapter(adapter);

        findViewById(R.id.btn_refresh).setOnClickListener(v -> refresh());
        findViewById(R.id.btn_clear_shots).setOnClickListener(v -> confirmClear());
        lv.setOnItemClickListener((parent, view, position, id) -> showShot(adapter.getItem(position)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (preview == null || !preview.isShowing()) {
            refresh();
        }
    }

    @Override
    protected void onStop() {
        if (preview != null) {
            preview.dismiss();
        }
        images.reset();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        images.close();
        super.onDestroy();
    }

    private void refresh() {
        // 清空完成前用户仍可点开旧列表，不能让预览继续显示已删除的截图。
        if (preview != null) {
            preview.dismiss();
        }
        images.reset();
        List<StatsDb.ShotLog> logs = StatsDb.get(this).shotLogs();
        adapter.setRows(logs);
        boolean on = Prefs.bool(this, Prefs.K_TEST_MODE, false);
        File dir = ShotCapture.dirOf(this);
        tvInfo.setText(getString(R.string.log_info,
                getString(on ? R.string.log_enabled : R.string.log_disabled), logs.size(),
                dir == null ? getString(R.string.storage_unavailable) : dir.getAbsolutePath()));
        boolean empty = logs.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        lv.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.log_clear)
                .setMessage(R.string.log_clear_message)
                .setPositiveButton("清空", (d, w) -> StatsRecorder.clearShots(this, n -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    refresh();
                    Toast.makeText(this, getString(R.string.shots_deleted, n), Toast.LENGTH_SHORT).show();
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showShot(StatsDb.ShotLog log) {
        if (preview != null || log == null || log.shot == null) {
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(12, 12, 12, 12);
        preview = new AlertDialog.Builder(this)
                .setTitle(fmt.format(new Date(log.atMs)) + " · "
                        + AppLabel.name(this, log.pkg))
                .setView(iv)
                .setPositiveButton("关闭", null)
                .setOnDismissListener(d -> {
                    images.cancel(iv);
                    iv.setImageDrawable(null);
                    preview = null;
                })
                .show();
        images.load(iv, log.shot, true, bmp -> {
            if (preview == null || !preview.isShowing()) {
                return;
            }
            if (bmp == null) {
                preview.dismiss();
                Toast.makeText(this, R.string.shot_unavailable, Toast.LENGTH_SHORT).show();
                return;
            }
            iv.setImageBitmap(bmp);
        });
    }

    private class LogAdapter extends BaseAdapter {
        private List<StatsDb.ShotLog> rows = new ArrayList<>();

        void setRows(List<StatsDb.ShotLog> r) {
            rows = r;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public StatsDb.ShotLog getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return rows.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(TestLogActivity.this)
                        .inflate(R.layout.item_test_log, parent, false);
            }
            StatsDb.ShotLog log = rows.get(position);
            ImageView thumb = v.findViewById(R.id.iv_thumb);
            thumb.setImageDrawable(null);
            ((TextView) v.findViewById(R.id.tv_log_title)).setText(getString(
                    log.type == StatsDb.TYPE_JUMP ? R.string.log_jump : R.string.log_skip,
                    AppLabel.name(TestLogActivity.this, log.pkg)));
            TextView detail = v.findViewById(R.id.tv_log_detail);
            String description = getString(R.string.log_detail, fmt.format(new Date(log.atMs)),
                    log.how == null ? "—" : log.how);
            detail.setText(description);
            images.load(v, log.shot, false, bmp -> {
                thumb.setImageBitmap(bmp);
                if (bmp == null) {
                    detail.setText(getString(R.string.log_missing, description));
                }
            });
            ((TextView) v.findViewById(R.id.tv_log_pkg)).setText(log.pkg);
            return v;
        }
    }
}
