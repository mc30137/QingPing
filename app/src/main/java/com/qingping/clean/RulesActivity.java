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
        RuleInput input = RuleInput.parse(spType.getSelectedItemPosition(), etPkg.getText().toString(),
                etValue.getText().toString(), etDelay.getText().toString());
        if (input.error != null) {
            toast(message(input));
            return;
        }
        if (!RuleStore.add(this, input.rule)) {
            toast(getString(R.string.rule_error_store));
            return;
        }
        etValue.setText("");
        toast(getString(R.string.rule_added));
        refresh();
    }

    private String message(RuleInput input) {
        switch (input.error) {
            case FORMAT: return getString(R.string.rule_error_format);
            case SPECIAL: return getString(R.string.rule_error_special, Rule.SPECIAL_PKG);
            case SCOPE: return getString(R.string.rule_error_scope);
            case EMPTY: return getString(R.string.rule_error_empty);
            case XY: return getString(R.string.rule_error_xy);
            case PERCENT: return getString(R.string.rule_error_percent);
            case REGEX: return getString(R.string.rule_error_regex, input.detail);
            case DELAY: return getString(R.string.rule_error_delay);
            default: return getString(R.string.rule_error_type);
        }
    }

    private String typeName(int type) {
        switch (type) {
            case Rule.TYPE_TEXT: return getString(R.string.rule_text);
            case Rule.TYPE_ID: return getString(R.string.rule_id);
            case Rule.TYPE_XY: return getString(R.string.rule_xy);
            case Rule.TYPE_IMG_AD_XY: return getString(R.string.rule_image);
            case Rule.TYPE_SPECIAL_PKG: return getString(R.string.rule_special);
            default: return getString(R.string.rule_unknown);
        }
    }

    private void confirmReset() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.rule_reset)
                .setMessage(R.string.rule_reset_message)
                .setPositiveButton(R.string.action_clear, (d, w) -> {
                    RuleStore.clear(this);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        final Rule r = shown.get(position);
        if (r.builtin) {
            toast(getString(R.string.rule_builtin_locked));
            return true;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.rule_delete)
                .setMessage(getString(R.string.rule_delete_message, typeName(r.type), r.pkg, r.value))
                .setPositiveButton(R.string.action_delete, (d, w) -> {
                    if (!RuleStore.remove(this, r.id)) toast(getString(R.string.rule_error_store));
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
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
            String origin = getString(r.builtin ? R.string.rule_builtin : R.string.rule_custom);
            ((TextView) v.findViewById(R.id.tv_rule_title))
                    .setText(getString(R.string.rule_title, origin, typeName(r.type), r.pkg));
            String description = r.value;
            if (!Rule.validScope(r.type, r.pkg)) {
                description = getString(R.string.rule_disabled, r.value);
            } else if (r.delayMs > 0) {
                description = getString(R.string.rule_delay, r.value, r.delayMs);
            }
            ((TextView) v.findViewById(R.id.tv_rule_desc)).setText(description);
            return v;
        }
    }
}
