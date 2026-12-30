package com.local.ytdown;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.LruCache;
import android.widget.ImageView;

import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class AppCatalogStore {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> ICONS = new LruCache<>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap icon) { return icon.getByteCount(); }
    };
    private static AppCatalog cached;

    private AppCatalogStore() {}

    static void load(Context context, boolean refresh, Consumer<AppCatalog> ready) {
        Context app = context.getApplicationContext();
        WORK.execute(() -> {
            try {
                AppCatalog result = read(app, refresh);
                MAIN.post(() -> ready.accept(result));
            } catch (RuntimeException failed) {
                MAIN.post(() -> ready.accept(null));
            }
        });
    }

    private static AppCatalog read(Context context, boolean refresh) {
        String locale = context.getResources().getConfiguration().getLocales().toLanguageTags();
        long now = System.currentTimeMillis();
        AtomicFile file = new AtomicFile(new File(context.getCacheDir(), "launcher-apps-v1.json"));
        if (!refresh && cached == null) {
            try {
                cached = AppCatalog.decode(new String(file.readFully(), StandardCharsets.UTF_8));
            } catch (IOException | JSONException ignored) {
                // The system may evict cache files at any time.
            }
        }
        if (!refresh && cached != null && cached.valid(locale, now)) return cached;
        PackageManager pm = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<AppCatalog.Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : pm.queryIntentActivities(launcher, 0)) {
            String name = ri.activityInfo.packageName;
            try {
                if (!seen.add(name) || !AppVpnService.selectable(context, name)) continue;
                String label = ri.loadLabel(pm).toString().replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
                entries.add(new AppCatalog.Entry(name, label.isEmpty() ? name : label));
            } catch (PackageManager.NameNotFoundException ignored) {
                // Removed during the scan.
            }
        }
        cached = new AppCatalog(entries, locale, now);
        ICONS.evictAll();
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(cached.encode().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException | JSONException ignored) {
            file.failWrite(out);
        }
        return cached;
    }

    static void bindIcon(ImageView view, String name, int pixels) {
        String key = name + ":" + pixels;
        view.setTag(key);
        Bitmap hit = ICONS.get(key);
        if (hit != null) {
            view.setImageBitmap(hit);
            return;
        }
        view.setImageResource(android.R.drawable.sym_def_app_icon);
        PackageManager pm = view.getContext().getApplicationContext().getPackageManager();
        WORK.execute(() -> {
            Bitmap icon = ICONS.get(key);
            if (icon == null) {
                try {
                    Drawable drawable = pm.getApplicationIcon(name);
                    icon = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888);
                    drawable.setBounds(0, 0, pixels, pixels);
                    drawable.draw(new Canvas(icon));
                    ICONS.put(key, icon);
                } catch (PackageManager.NameNotFoundException | RuntimeException missing) {
                    return;
                }
            }
            Bitmap result = icon;
            MAIN.post(() -> {
                if (key.equals(view.getTag())) view.setImageBitmap(result);
            });
        });
    }
}
