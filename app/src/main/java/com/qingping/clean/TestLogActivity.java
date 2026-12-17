package com.qingping.clean;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_test_log);

        tvInfo = findViewById(R.id.tv_test_info);
        tvEmpty = findViewById(R.id.tv_test_empty);
        lv = findViewById(R.id.lv_test_log);
        adapter = new LogAdapter();
        lv.setAdapter(adapter);

        findViewById(R.id.btn_refresh).setOnClickListener(v -> refresh());
        findViewById(R.id.btn_clear_shots).setOnClickListener(v -> confirmClear());
        lv.setOnItemClickListener((parent, view, position, id) -> showShot(adapter.getItem(position)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        List<StatsDb.ShotLog> logs = StatsDb.get(this).shotLogs();
        adapter.setRows(logs);
        boolean on = Prefs.bool(this, Prefs.K_TEST_MODE, false);
        File dir = ShotCapture.dirOf(this);
        tvInfo.setText((on ? "测试模式：已开启" : "测试模式：未开启（主界面可勾选）")
                + "\n已记录 " + logs.size() + " 条带截图的拦截（最多保留 60 张图片）"
                + "\n存储位置：" + (dir == null ? "外部存储不可用" : dir.getAbsolutePath()));
        boolean empty = logs.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        lv.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空截图与测试日志")
                .setMessage("会删除本机保存的全部测试截图，并移除明细中的截图关联；按应用统计不受影响。此操作不可恢复。")
                .setPositiveButton("清空", (d, w) -> StatsRecorder.clearShots(this, n -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    refresh();
                    Toast.makeText(this, "已删除 " + n + " 张截图", Toast.LENGTH_SHORT).show();
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showShot(StatsDb.ShotLog log) {
        if (log == null || log.shot == null || !new File(log.shot).exists()) {
            Toast.makeText(this, "截图文件已不存在（可能被系统清理或截屏失败）", Toast.LENGTH_LONG).show();
            return;
        }
        Bitmap bmp = decode(new File(log.shot), 2);
        if (bmp == null) {
            Toast.makeText(this, "无法读取截图", Toast.LENGTH_SHORT).show();
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(12, 12, 12, 12);
        iv.setImageBitmap(bmp);
        new AlertDialog.Builder(this)
                .setTitle(fmt.format(new Date(log.atMs)) + " · "
                        + AppLabel.name(this, log.pkg))
                .setView(iv)
                .setPositiveButton("关闭", null)
                .setOnDismissListener(d -> {
                    iv.setImageDrawable(null);
                    if (!bmp.isRecycled()) {
                        bmp.recycle();
                    }
                })
                .show();
    }

    private static Bitmap decode(File f, int sample) {
        if (f == null || !f.exists()) {
            return null;
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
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
            boolean exists = log.shot != null && new File(log.shot).exists();
            ImageView thumb = v.findViewById(R.id.iv_thumb);
            thumb.setImageBitmap(exists ? decode(new File(log.shot), 8) : null);
            ((TextView) v.findViewById(R.id.tv_log_title)).setText(
                    (log.type == StatsDb.TYPE_JUMP ? "拦截跳转" : "跳过开屏") + " · "
                            + AppLabel.name(TestLogActivity.this, log.pkg));
            ((TextView) v.findViewById(R.id.tv_log_detail)).setText(
                    fmt.format(new Date(log.atMs)) + " · " + (log.how == null ? "—" : log.how)
                            + (exists ? "" : " · 截图已丢失"));
            ((TextView) v.findViewById(R.id.tv_log_pkg)).setText(log.pkg);
            return v;
        }
    }
}
