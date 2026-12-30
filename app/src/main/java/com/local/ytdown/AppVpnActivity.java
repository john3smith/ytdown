package com.local.ytdown;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class AppVpnActivity extends Activity {
    private static final int VPN_PERMISSION = 52;
    private final AppsAdapter adapter = new AppsAdapter();
    private List<AppCatalog.Entry> ordered = Collections.emptyList();
    private Set<String> selected;
    private Set<String> pinned;
    private ListView list;
    private EditText search;
    private TextView message;
    private Switch power;
    private View refresh, clear;
    private boolean loading, requesting, failed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        selected = AppVpnService.selection(this);
        pinned = new HashSet<>(selected);
        if (state != null) {
            pinned = new HashSet<>(state.getStringArrayList("pinned"));
            requesting = state.getBoolean("requesting");
            if (requesting) selected = new HashSet<>(state.getStringArrayList("pending"));
        }
        list = new ListView(this);
        list.setBackgroundColor(getColor(R.color.background));
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        list.setDivider(null);
        list.setDividerHeight(dp(8));
        list.setSelector(android.R.color.transparent);
        list.setItemsCanFocus(true);
        list.setFocusableInTouchMode(true);
        list.requestFocus();
        ViewCompat.setOnApplyWindowInsetsListener(list, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.ime() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + dp(16), bars.top, bars.right + dp(16), bars.bottom + dp(12));
            return insets;
        });
        View header = getLayoutInflater().inflate(R.layout.vpn_header, list, false);
        android.content.res.Configuration config = getResources().getConfiguration();
        if (config.screenWidthDp < 380 && config.fontScale > 1.5f) {
            ((TextView) header.findViewById(R.id.vpn_title)).setTextSize(16);
        }
        header.findViewById(R.id.vpn_back).setOnClickListener(v -> finish());
        refresh = header.findViewById(R.id.vpn_refresh);
        refresh.setOnClickListener(v -> load(true));
        message = header.findViewById(R.id.vpn_message);
        power = header.findViewById(R.id.vpn_power);
        power.setOnClickListener(v -> applySelection(power.isChecked()));
        search = header.findViewById(R.id.vpn_search);
        clear = header.findViewById(R.id.vpn_clear);
        clear.setOnClickListener(v -> search.setText(""));
        search.setText(state == null ? "" : state.getString("query", ""));
        search.setOnEditorActionListener((v, id, event) -> {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(), 0);
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { filter(); }
            public void afterTextChanged(Editable s) {}
        });
        list.addHeaderView(header, null, false);
        list.setAdapter(adapter);
        setContentView(list);
        load(false);
    }

    private void load(boolean force) {
        loading = true;
        refresh.setEnabled(false);
        clear.setVisibility(search.length() == 0 ? View.GONE : View.VISIBLE);
        render();
        AppCatalogStore.load(this, force, catalog -> {
            if (isFinishing() || isDestroyed()) return;
            loading = false;
            refresh.setEnabled(true);
            failed = catalog == null;
            if (catalog != null) {
                Set<String> installed = new HashSet<>();
                for (AppCatalog.Entry app : catalog.entries) installed.add(app.name());
                if (!requesting && selected.retainAll(installed)) {
                    save();
                    if (!AppVpnService.running.isEmpty()) applySelection(!selected.isEmpty());
                }
                if (force) pinned = new HashSet<>(selected);
                ordered = catalog.ordered(pinned);
            }
            filter();
            if (force) list.setSelection(0);
        });
    }

    private void filter() {
        clear.setVisibility(search.length() == 0 ? View.GONE : View.VISIBLE);
        String query = AppSearch.key(search.getText().toString());
        adapter.visible.clear();
        for (AppCatalog.Entry app : ordered) {
            if (app.index().contains(query)) adapter.visible.add(app);
        }
        adapter.notifyDataSetChanged();
        render();
    }

    private void toggle(String name) {
        if (requesting || loading) return;
        boolean adding = !selected.remove(name);
        if (adding) selected.add(name);
        // Update marks in place, including while searching. Do not move the viewport.
        updateChecks();
        if (adding || !AppVpnService.running.isEmpty()) {
            applySelection(!selected.isEmpty());
        } else {
            // Removing a saved app while paused must not turn the others back on.
            save();
            render();
        }
    }

    private void updateChecks() {
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (child.getTag() instanceof AppCatalog.Entry app) mark(child, app);
        }
    }

    private void mark(View row, AppCatalog.Entry app) {
        boolean checked = selected.contains(app.name());
        ((CheckBox) row.findViewById(R.id.vpn_check)).setChecked(checked);
        row.setBackgroundResource(checked ? R.drawable.vpn_checked : R.drawable.vpn_card);
    }

    private void save() {
        getSharedPreferences("app_vpn", MODE_PRIVATE).edit()
                .putStringSet("packages", new HashSet<>(selected)).apply();
    }

    private void applySelection(boolean enable) {
        try {
            if (enable) {
                Intent permission = VpnService.prepare(this);
                if (permission != null) {
                    requesting = true;
                    render();
                    startActivityForResult(permission, VPN_PERMISSION);
                    return;
                }
            }
            dispatch(enable);
        } catch (RuntimeException unavailable) {
            cancelRequest();
        }
    }

    private void dispatch(boolean enable) {
        requesting = false;
        Intent intent = new Intent(this, AppVpnService.class);
        if (enable) ContextCompat.startForegroundService(this, intent.setAction(AppVpnService.START));
        else startService(intent.setAction(AppVpnService.STOP));
        // Service callbacks run on this same main thread, after the preference update.
        save();
        render();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != VPN_PERMISSION) return;
        if (resultCode == RESULT_OK && !selected.isEmpty()) {
            try {
                dispatch(true);
                return;
            } catch (RuntimeException unavailable) {
                // Keep the previous selection when the system does not allow startup.
            }
        }
        cancelRequest();
    }

    private void cancelRequest() {
        requesting = false;
        selected = AppVpnService.selection(this);
        updateChecks();
        render();
        Toast.makeText(this, "우회를 시작하지 못했습니다.", Toast.LENGTH_SHORT).show();
    }

    private void render() {
        boolean active = !AppVpnService.running.isEmpty();
        power.setChecked(active);
        power.setEnabled(!requesting && (active || !selected.isEmpty()));
        String status = requesting ? "연결 대기 중" : active
                ? AppVpnService.running.size() + "개 앱 적용 중" : "꺼짐 · " + selected.size() + "개 선택";
        power.setText(status);
        String hint = loading && ordered.isEmpty() ? "앱을 불러오는 중입니다."
                : failed ? "목록을 불러오지 못했습니다. 새로고침해 주세요."
                : adapter.visible.isEmpty() ? "일치하는 앱이 없습니다." : "";
        message.setText(hint);
        message.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private final Runnable statusChanged = this::render;

    @Override protected void onResume() {
        super.onResume();
        AppVpnService.statusChanged = statusChanged;
        render();
    }

    @Override protected void onPause() {
        if (AppVpnService.statusChanged == statusChanged) AppVpnService.statusChanged = null;
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("query", search.getText().toString());
        state.putStringArrayList("pinned", new ArrayList<>(pinned));
        state.putBoolean("requesting", requesting);
        if (requesting) state.putStringArrayList("pending", new ArrayList<>(selected));
        super.onSaveInstanceState(state);
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private final class AppsAdapter extends BaseAdapter {
        final List<AppCatalog.Entry> visible = new ArrayList<>();
        @Override public int getCount() { return visible.size(); }
        @Override public AppCatalog.Entry getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View row, ViewGroup parent) {
            if (row == null) {
                row = getLayoutInflater().inflate(R.layout.vpn_app_row, parent, false);
                row.setOnClickListener(v -> toggle(((AppCatalog.Entry) v.getTag()).name()));
                row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                    @Override public void onInitializeAccessibilityNodeInfo(View v, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(v, info);
                        info.setClassName(CheckBox.class.getName());
                        info.setCheckable(true);
                        info.setChecked(((CheckBox) v.findViewById(R.id.vpn_check)).isChecked());
                    }
                });
            }
            AppCatalog.Entry app = getItem(position);
            row.setTag(app);
            ((TextView) row.findViewById(R.id.vpn_label)).setText(app.label());
            ((TextView) row.findViewById(R.id.vpn_package)).setText(app.name());
            AppCatalogStore.bindIcon((ImageView) row.findViewById(R.id.vpn_icon), app.name(), dp(40));
            mark(row, app);
            return row;
        }
    }
}
