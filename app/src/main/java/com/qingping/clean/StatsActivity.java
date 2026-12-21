package com.qingping.clean;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class StatsActivity extends Activity {
    private final SimpleDateFormat shortFmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
    private final PageQuery<StatsDb.Snapshot> query = StatsRecorder.query();
    private final LruCache<String, AppLabel.Badge> badges = new LruCache<>(32);
    private RowLoader icons;
    private boolean isStopped;
    private TextView tvSummary;
    private TextView tvEmpty;
    private ListView lv;
    private StatAdapter adapter;
    private boolean byCount = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_stats);
        if (savedInstanceState != null) {
            byCount = savedInstanceState.getBoolean("byCount", true);
        }

        tvSummary = findViewById(R.id.tv_summary);
        tvEmpty = findViewById(R.id.tv_empty);
        lv = findViewById(R.id.lv_stats);
        icons = new RowLoader("QingPing-Icons");
        lv.setRecyclerListener(icons::cancel);
        adapter = new StatAdapter();
        lv.setAdapter(adapter);

        findViewById(R.id.btn_sort).setOnClickListener(v -> {
            byCount = !byCount;
            refresh();
        });
        findViewById(R.id.btn_export).setOnClickListener(v -> StatsRecorder.exportCsv(this));
        findViewById(R.id.btn_clear).setOnClickListener(v -> confirmClear());
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putBoolean("byCount", byCount);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isStopped = false;
        refresh();
    }

    @Override
    protected void onStop() {
        isStopped = true;
        query.cancel();
        icons.reset();
        badges.evictAll();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        icons.close();
        super.onDestroy();
    }

    private void refresh() {
        Context app = getApplicationContext();
        boolean sortByCount = byCount;
        query.load(() -> StatsDb.get(app).snapshot(sortByCount), snapshot -> {
            if (isFinishing() || isDestroyed()) return;
            icons.reset();
            if (snapshot == null) {
                adapter.setRows(new ArrayList<>());
                tvSummary.setText(R.string.stats_load_failed);
                tvEmpty.setVisibility(View.GONE);
                lv.setVisibility(View.GONE);
                return;
            }
            adapter.setRows(snapshot.rows);
            StatsDb.Summary summary = snapshot.summary;
            tvSummary.setText(getString(R.string.stats_summary, summary.skips, summary.jumps,
                    summary.apps, summary.today,
                    getString(sortByCount ? R.string.sort_count : R.string.sort_time)));
            boolean empty = snapshot.rows.isEmpty();
            tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
            lv.setVisibility(empty ? View.GONE : View.VISIBLE);
        });
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.stats_clear)
                .setMessage(R.string.stats_clear_message)
                .setPositiveButton(R.string.action_clear, (d, w) -> {
                    query.cancel();
                    StatsRecorder.clear(this, success -> {
                        if (isFinishing() || isDestroyed() || isStopped) return;
                        refresh();
                        Toast.makeText(this, success ? R.string.stats_cleared : R.string.stats_clear_failed,
                                Toast.LENGTH_SHORT).show();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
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

        private void showBadge(TextView name, ImageView icon, AppLabel.Badge badge) {
            name.setText(badge.label);
            if (badge.icon != null) {
                try {
                    icon.setImageDrawable(badge.icon.newDrawable(getResources()));
                    return;
                } catch (RuntimeException ignored) {
                    // 包更新、卸载或资源不可用时保留应用名并使用系统图标。
                }
            }
            icon.setImageResource(android.R.drawable.sym_def_app_icon);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(StatsActivity.this)
                        .inflate(R.layout.item_stat, parent, false);
            }
            StatsDb.Row r = rows.get(position);
            ImageView icon = v.findViewById(R.id.iv_stat_icon);
            TextView name = v.findViewById(R.id.tv_stat_name);
            AppLabel.Badge cached = r.pkg == null ? null : badges.get(r.pkg);
            if (cached != null) {
                icons.cancel(v);
                showBadge(name, icon, cached);
            } else {
                name.setText(AppLabel.shortPkg(r.pkg));
                icon.setImageDrawable(null);
                Context app = getApplicationContext();
                icons.submit(v, false, () -> new AppLabel.Badge(app, r.pkg), badge -> {
                    if (r.pkg != null) badges.put(r.pkg, badge);
                    showBadge(name, icon, badge);
                });
            }
            ((TextView) v.findViewById(R.id.tv_stat_pkg)).setText(r.pkg);
            ((TextView) v.findViewById(R.id.tv_stat_count)).setText(String.valueOf(r.total));
            String when = r.lastMs > 0 ? shortFmt.format(new Date(r.lastMs)) : "—";
            ((TextView) v.findViewById(R.id.tv_stat_detail))
                    .setText(getString(R.string.stats_detail, r.skip, r.jump, when));
            return v;
        }
    }
}
