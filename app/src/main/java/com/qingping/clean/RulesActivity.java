package com.qingping.clean;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class RulesActivity extends Activity implements AdapterView.OnItemLongClickListener {
    private EditText etPkg;
    private EditText etValue;
    private EditText etDelay;
    private Spinner spType;
    private ListView lv;
    private RuleAdapter adapter;
    private List<Rule> shown = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_rules);

        etPkg = findViewById(R.id.et_pkg);
        etValue = findViewById(R.id.et_value);
        etDelay = findViewById(R.id.et_delay);
        spType = findViewById(R.id.sp_type);
        lv = findViewById(R.id.lv_rules);

        ArrayAdapter<String> types = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item,
                getResources().getStringArray(R.array.rule_types));
        types.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spType.setAdapter(types);

        adapter = new RuleAdapter();
        lv.setAdapter(adapter);
        lv.setOnItemLongClickListener(this);

        findViewById(R.id.btn_add).setOnClickListener(v -> addRule());
        findViewById(R.id.btn_reset).setOnClickListener(v -> confirmReset());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        shown = RuleStore.all(this);
        adapter.notifyDataSetChanged();
    }

    private void addRule() {
        String pkg = etPkg.getText().toString().trim();
        String value = etValue.getText().toString().trim();
        if (pkg.isEmpty()) {
            pkg = Rule.ANY;
        }
        int type = spType.getSelectedItemPosition();
        if (!Rule.validScope(type, pkg)) {
            toast(type == Rule.TYPE_SPECIAL_PKG ? "专属增强仅支持 " + Rule.SPECIAL_PKG
                    : "坐标规则必须指定一个应用包名，不能留空或使用 *");
            return;
        }
        if (type == Rule.TYPE_SPECIAL_PKG) {
            if (value.isEmpty()) {
                value = "special";
            }
        } else if (value.isEmpty()) {
            toast("请填写规则内容");
            return;
        }
        if (type == Rule.TYPE_XY || type == Rule.TYPE_IMG_AD_XY) {
            int[] xy = Rule.parseXy(value);
            if (xy == null) {
                toast("坐标格式应为 x,y，例如 980,180");
                return;
            }
            if (type == Rule.TYPE_IMG_AD_XY
                    && (xy[0] < 0 || xy[0] > 1000 || xy[1] < 0 || xy[1] > 1000)) {
                toast("图片广告坐标用 0–1000 的千分比，例如 906,67");
                return;
            }
        }
        if (type == Rule.TYPE_TEXT) {
            try {
                Pattern.compile(value);
            } catch (PatternSyntaxException e) {
                toast("正则表达式不合法：" + e.getDescription());
                return;
            }
        }
        long delay = 0;
        try {
            delay = Long.parseLong(etDelay.getText().toString().trim());
        } catch (NumberFormatException ignored) {
        }
        if (delay < 0 || delay > 10000) {
            toast("延迟请填 0 到 10000 之间的毫秒数");
            return;
        }
        Rule r = new Rule(pkg, type, value, delay, false);
        RuleStore.add(this, r);
        etValue.setText("");
        toast("已添加，服务最多 10 秒后加载新规则");
        refresh();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this)
                .setTitle("清空自定义规则")
                .setMessage("内置规则会保留，仅删除你自己添加的规则。继续吗？")
                .setPositiveButton("清空", (d, w) -> {
                    RuleStore.clear(this);
                    refresh();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        final Rule r = shown.get(position);
        if (r.builtin) {
            toast("内置规则不可删除，可添加自己的规则覆盖不到的场景");
            return true;
        }
        new AlertDialog.Builder(this)
                .setTitle("删除规则")
                .setMessage(r.typeName() + " · " + r.pkg + "\n" + r.value)
                .setPositiveButton("删除", (d, w) -> {
                    RuleStore.remove(this, r.id);
                    refresh();
                })
                .setNegativeButton("取消", null)
                .show();
        return true;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private class RuleAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return shown.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(RulesActivity.this)
                        .inflate(R.layout.item_rule, parent, false);
            }
            Rule r = shown.get(position);
            ((TextView) v.findViewById(R.id.tv_rule_title))
                    .setText((r.builtin ? "内置 · " : "自定义 · ") + r.typeName() + " · " + r.pkg);
            String extra = !Rule.validScope(r.type, r.pkg) ? "    已停用（包名不符合限制）"
                    : r.delayMs > 0 ? "    延迟 " + r.delayMs + "ms" : "";
            ((TextView) v.findViewById(R.id.tv_rule_desc)).setText(r.value + extra);
            return v;
        }
    }
}
