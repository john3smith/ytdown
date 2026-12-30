package com.local.ytdown;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.net.VpnService;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class AppVpnActivity extends Activity {
    private static final int VPN_PERMISSION = 52;
    private record App(String name, String label) {}
    private final List<CheckBox> rows = new ArrayList<>();
    private Set<String> selected;
    private TextView status, empty;
    private LinearLayout content;
    private EditText search;
    private Button action;
    private boolean loaded, requesting;
    private Boolean locked;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        selected = AppVpnService.selection(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.background));
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.ime() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + dp(16), bars.top, bars.right + dp(16), bars.bottom + dp(8));
            return insets;
        });
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setFocusableInTouchMode(true);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView heading = line(getString(R.string.app_vpn), 21);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        line("선택한 앱의 통신만 이 기기의 로컬 VPN으로 처리합니다. 다른 VPN과 동시에 쓸 수 없습니다. 앱을 바꾸려면 먼저 꺼 주세요.", 14);
        status = line("", 15);
        status.setTextColor(getColor(R.color.accent));
        search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("앱 이름 또는 패키지명");
        search.setTextSize(16);
        search.setMinHeight(dp(52));
        search.setText(state == null ? "" : state.getString("query", ""));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { filter(); }
            public void afterTextChanged(Editable s) {}
        });
        content.addView(search, -1, -2);
        empty = line("앱 목록을 불러오는 중입니다.", 14);
        action = new Button(this);
        action.setTextSize(16);
        action.setAllCaps(false);
        action.setSingleLine(false);
        action.setEllipsize(null);
        action.setMinHeight(dp(52));
        action.setOnClickListener(v -> toggle());
        root.addView(action, -1, -2);
        setContentView(root);
        new Thread(this::loadApps, "vpn-app-list").start();
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<App> apps = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : pm.queryIntentActivities(launcher, 0)) {
            String name = ri.activityInfo.packageName;
            try {
                if (!seen.add(name) || !AppVpnService.selectable(this, name)) continue;
                String label = ri.loadLabel(pm).toString().replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
                apps.add(new App(name, label.isEmpty() ? name : label));
            } catch (PackageManager.NameNotFoundException ignored) {
                // Uninstalled while listing.
            }
        }
        Collator order = Collator.getInstance();
        apps.sort((a, b) -> order.compare(a.label(), b.label()));
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            Set<String> installed = new HashSet<>();
            for (App a : apps) installed.add(a.name());
            if (selected.retainAll(installed)) save();
            apps.sort((a, b) -> Boolean.compare(selected.contains(b.name()), selected.contains(a.name())));
            for (App a : apps) {
                CheckBox box = new CheckBox(this);
                box.setText(a.label() + "\n" + a.name());
                box.setTextSize(14);
                box.setMinHeight(dp(60));
                box.setPadding(dp(8), dp(9), dp(6), dp(9));
                box.setBackgroundColor(getColor(R.color.surface));
                box.setTag(AppSearch.index(a.label(), a.name()));
                box.setChecked(selected.contains(a.name()));
                box.setOnCheckedChangeListener((v, checked) -> {
                    if (checked) selected.add(a.name());
                    else selected.remove(a.name());
                    save();
                    render();
                });
                rows.add(box);
                content.addView(box, -1, -2);
            }
            loaded = true;
            locked = null;
            filter();
            render();
        });
    }

    private void save() {
        getSharedPreferences("app_vpn", MODE_PRIVATE).edit()
                .putStringSet("packages", new HashSet<>(selected)).apply();
    }

    private void filter() {
        if (!loaded) return;
        String query = AppSearch.key(search.getText().toString());
        boolean any = false;
        for (CheckBox box : rows) {
            boolean show = box.getTag().toString().contains(query);
            box.setVisibility(show ? View.VISIBLE : View.GONE);
            any |= show;
        }
        empty.setText("일치하는 앱이 없습니다. 인터넷 권한이 있는 실행 가능한 앱만 표시합니다.");
        empty.setVisibility(any ? View.GONE : View.VISIBLE);
    }

    private void toggle() {
        if (!AppVpnService.running.isEmpty()) {
            // A system binding can keep VpnService alive after stopService().
            startService(new Intent(this, AppVpnService.class).setAction(AppVpnService.STOP));
            return;
        }
        if (!loaded || selected.isEmpty() || requesting) return;
        requesting = true;
        render();
        try {
            Intent permission = VpnService.prepare(this);
            if (permission != null) startActivityForResult(permission, VPN_PERMISSION);
            else startVpn();
        } catch (RuntimeException unavailable) {
            failed();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != VPN_PERMISSION) return;
        if (resultCode == RESULT_OK) startVpn();
        else failed();
    }

    private void startVpn() {
        try {
            requesting = true;
            ContextCompat.startForegroundService(this, new Intent(this, AppVpnService.class)
                    .setAction(AppVpnService.START));
            action.postDelayed(() -> { requesting = false; render(); }, 1000);
        } catch (RuntimeException unavailable) {
            failed();
        }
    }

    private void failed() {
        requesting = false;
        render();
        Toast.makeText(this, "VPN을 시작하지 않았습니다.", Toast.LENGTH_SHORT).show();
    }

    private void render() {
        boolean running = !AppVpnService.running.isEmpty();
        if (running) requesting = false;
        if (locked == null || locked != (running || requesting)) {
            locked = running || requesting;
            for (CheckBox row : rows) row.setEnabled(!locked);
        }
        String summary = running ? AppVpnService.running.size() + "개 앱 적용 중 · HTTPS 분할 "
                + AppVpnService.connections + "건" : "꺼짐 · " + selected.size() + "개 선택";
        if (!summary.contentEquals(status.getText())) status.setText(summary);
        action.setEnabled(running || (!requesting && loaded && !selected.isEmpty()));
        String title = running ? "우회 끄기" : requesting ? "연결 중" : "선택한 앱 우회 켜기";
        if (!title.contentEquals(action.getText())) action.setText(title);
    }

    private final Runnable refresh = new Runnable() {
        public void run() { render(); action.postDelayed(this, 500); }
    };

    @Override protected void onResume() { super.onResume(); refresh.run(); }
    @Override protected void onPause() { action.removeCallbacks(refresh); super.onPause(); }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("query", search.getText().toString());
        super.onSaveInstanceState(state);
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private TextView line(String label, int size) {
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(size);
        text.setTextColor(getColor(R.color.text_primary));
        text.setPadding(0, dp(10), 0, dp(6));
        content.addView(text, -1, -2);
        return text;
    }
}
