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

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class StatsActivity extends Activity {
    private final SimpleDateFormat shortFmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
    private final SimpleDateFormat csvFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());

    private TextView tvSummary;
    private TextView tvEmpty;
    private ListView lv;
    private StatAdapter adapter;
    private boolean byCount = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_stats);

        tvSummary = findViewById(R.id.tv_summary);
        tvEmpty = findViewById(R.id.tv_empty);
        lv = findViewById(R.id.lv_stats);
        adapter = new StatAdapter();
        lv.setAdapter(adapter);

        findViewById(R.id.btn_sort).setOnClickListener(v -> {
            byCount = !byCount;
            refresh();
        });
        findViewById(R.id.btn_export).setOnClickListener(v -> exportCsv());
        findViewById(R.id.btn_clear).setOnClickListener(v -> confirmClear());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        List<StatsDb.Row> rows = StatsDb.get(this).queryAll(byCount);
        adapter.setRows(rows);
        int[] t = StatsDb.get(this).totals();
        tvSummary.setText("累计跳过 " + t[0] + " 次 · 拦截跳转 " + t[1] + " 次 · 涉及 " + t[2] + " 个应用"
                + "\n今日拦截 " + StatsDb.get(this).todayTotal() + " 次 · 当前按"
                + (byCount ? "次数" : "最近时间") + "排序");
        boolean empty = rows.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        lv.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空统计")
                .setMessage("会删除全部按应用汇总与最近拦截明细，且不可恢复。继续吗？")
                .setPositiveButton("清空", (d, w) -> StatsRecorder.clear(this, success -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    refresh();
                    Toast.makeText(this, success ? "统计已清空" : "清空统计失败", Toast.LENGTH_SHORT).show();
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportCsv() {
        try {
            File dir = getExternalFilesDir(null);
            if (dir == null) {
                Toast.makeText(this, "外部存储不可用", Toast.LENGTH_SHORT).show();
                return;
            }
            File out = new File(dir, "qingping_stats.csv");
            BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(out, false), "UTF-8"));
            try {
                w.write(0xFEFF);   // BOM，方便 Excel 正确识别中文
                w.write("时间,应用,包名,类型,方式\n");
                for (StatsDb.Event e : StatsDb.get(this).allEvents()) {
                    w.write(csv(csvFmt.format(new Date(e.atMs))) + ","
                            + csv(AppLabel.name(this, e.pkg)) + ","
                            + csv(e.pkg) + ","
                            + csv(e.type == StatsDb.TYPE_JUMP ? "拦截跳转" : "跳过开屏") + ","
                            + csv(e.how == null ? "" : e.how) + "\n");
                }
            } finally {
                w.close();
            }
            Toast.makeText(this, "已导出：" + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static String csv(String s) {
        String v = s == null ? "" : s.replace("\"", "\"\"");
        return "\"" + v + "\"";
    }

    private class StatAdapter extends BaseAdapter {
        private List<StatsDb.Row> rows = new ArrayList<>();

        void setRows(List<StatsDb.Row> r) {
            rows = r;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(StatsActivity.this)
                        .inflate(R.layout.item_stat, parent, false);
            }
            StatsDb.Row r = rows.get(position);
            ((ImageView) v.findViewById(R.id.iv_stat_icon))
                    .setImageDrawable(AppLabel.icon(StatsActivity.this, r.pkg));
            ((TextView) v.findViewById(R.id.tv_stat_name))
                    .setText(AppLabel.name(StatsActivity.this, r.pkg));
            ((TextView) v.findViewById(R.id.tv_stat_pkg)).setText(r.pkg);
            ((TextView) v.findViewById(R.id.tv_stat_count)).setText(String.valueOf(r.total));
            String when = r.lastMs > 0 ? shortFmt.format(new Date(r.lastMs)) : "—";
            ((TextView) v.findViewById(R.id.tv_stat_detail))
                    .setText("跳过 " + r.skip + " · 跳转 " + r.jump + " · 最近 " + when);
            return v;
        }
    }
}
