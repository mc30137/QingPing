package com.qingping.clean;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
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

    private final PageQuery<LogPage> query = StatsRecorder.query();
    private boolean stopped;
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
        Context app = getApplicationContext();
        images = new ShotLoader(() -> ShotCapture.dirOf(app));
        lv.setRecyclerListener(row -> {
            images.cancel(row);
            images.cancel(row.findViewById(R.id.tv_log_title));
        });
        adapter = new LogAdapter();
        lv.setAdapter(adapter);

        findViewById(R.id.btn_refresh).setOnClickListener(v -> refresh());
        findViewById(R.id.btn_clear_shots).setOnClickListener(v -> confirmClear());
        lv.setOnItemClickListener((parent, view, position, id) -> showShot(adapter.getItem(position)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        stopped = false;
        if (preview == null || !preview.isShowing()) {
            refresh();
        }
    }

    @Override
    protected void onStop() {
        stopped = true;
        query.cancel();
        resetImages();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        images.close();
        super.onDestroy();
    }

    private static final class LogPage {
        final List<StatsDb.ShotLog> logs;
        final File dir;

        LogPage(Context app) {
            logs = StatsDb.get(app).shotLogs();
            dir = ShotCapture.dirOf(app);
        }
    }

    private void resetImages() {
        if (preview != null) {
            preview.dismiss();
        }
        images.reset();
    }

    private void refresh() {
        Context app = getApplicationContext();
        query.load(() -> new LogPage(app), this::showLogs);
    }

    private void showLogs(LogPage page) {
        if (isFinishing() || isDestroyed()) return;
        resetImages();
        if (page == null) {
            adapter.setRows(new ArrayList<>());
            tvInfo.setText(R.string.log_load_failed);
            lv.setVisibility(View.GONE);
            tvEmpty.setVisibility(View.GONE);
            return;
        }
        adapter.setRows(page.logs);
        boolean on = Prefs.bool(this, Prefs.K_TEST_MODE, false);
        tvInfo.setText(getString(R.string.log_info,
                getString(on ? R.string.log_enabled : R.string.log_disabled), page.logs.size(),
                page.dir == null ? getString(R.string.storage_unavailable) : page.dir.getAbsolutePath()));
        boolean empty = page.logs.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        lv.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.log_clear)
                .setMessage(R.string.log_clear_message)
                .setPositiveButton(R.string.action_clear, (d, w) -> {
                    query.cancel();
                    resetImages();
                    adapter.setRows(new ArrayList<>());
                    lv.setVisibility(View.GONE);
                    StatsRecorder.clearShots(this, n -> {
                        if (stopped || isFinishing() || isDestroyed()) return;
                        refresh();
                        String result = n < 0 ? getString(R.string.shots_clear_failed)
                                : getString(R.string.shots_deleted, n);
                        Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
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
        String label = AppLabel.cachedName(log.pkg);
        preview = new AlertDialog.Builder(this)
                .setTitle(fmt.format(new Date(log.atMs)) + " · "
                        + (label == null ? AppLabel.shortPkg(log.pkg) : label))
                .setView(iv)
                .setPositiveButton(R.string.action_close, null)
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
                v.findViewById(R.id.iv_thumb).setClipToOutline(true);
            }
            StatsDb.ShotLog log = rows.get(position);
            ImageView thumb = v.findViewById(R.id.iv_thumb);
            thumb.setImageDrawable(null);
            TextView title = v.findViewById(R.id.tv_log_title);
            int type = log.type == StatsDb.TYPE_JUMP ? R.string.log_jump : R.string.log_skip;
            String label = AppLabel.cachedName(log.pkg);
            if (label == null) {
                title.setText(getString(type, AppLabel.shortPkg(log.pkg)));
                Context app = getApplicationContext();
                images.submit(title, false, () -> AppLabel.name(app, log.pkg),
                        name -> title.setText(getString(type, name)));
            } else {
                images.cancel(title);
                title.setText(getString(type, label));
            }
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
