package com.local.ytdown;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class AppVpnService extends VpnService {
    static final String START = "com.local.ytdown.VPN_START";
    static final String STOP = "com.local.ytdown.VPN_STOP";
    private static final String CHANNEL = "app_https";
    private static final int NOTIFICATION = 3415;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    static Set<String> running = Collections.emptySet();
    static Runnable statusChanged;
    private boolean opened;

    private static native int openTunnel(int fd);
    private static native void closeTunnel();
    private static native long splitCount();

    static Set<String> selection(Context context) {
        return new HashSet<>(context.getSharedPreferences("app_vpn", MODE_PRIVATE)
                .getStringSet("packages", Collections.emptySet()));
    }

    static boolean selectable(Context context, String name) throws PackageManager.NameNotFoundException {
        PackageManager pm = context.getPackageManager();
        android.content.pm.ApplicationInfo info = pm.getApplicationInfo(name, 0);
        String[] packages = pm.getPackagesForUid(info.uid);
        return info.enabled && info.uid != android.os.Process.myUid()
                && packages != null && packages.length == 1 && name.equals(packages[0])
                && pm.checkPermission(android.Manifest.permission.INTERNET, name) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !START.equals(intent.getAction())) {
            shutdown();
            return START_NOT_STICKY;
        }
        try {
            Set<String> selected = selection(this);
            if (selected.isEmpty()) {
                shutdown();
                return START_NOT_STICKY;
            }
            if (opened && selected.equals(running)) return START_NOT_STICKY;
            if (prepare(this) != null) throw new IOException();
            Intent settings = new Intent(this, AppVpnActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent show = PendingIntent.getActivity(this, 0, settings, PendingIntent.FLAG_IMMUTABLE);
            PendingIntent stop = PendingIntent.getService(this, 1,
                    new Intent(this, AppVpnService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
            if (Build.VERSION.SDK_INT >= 26) {
                getSystemService(NotificationManager.class).createNotificationChannel(
                        new NotificationChannel(CHANNEL, getString(R.string.app_vpn), NotificationManager.IMPORTANCE_LOW));
            }
            String title = getString(R.string.app_name) + " · " + getString(R.string.app_vpn);
            startForeground(NOTIFICATION, new NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_lock).setOngoing(true)
                    .setContentTitle(title)
                    .setContentText("선택한 앱 " + selected.size() + "개에 적용 중")
                    .setContentIntent(show).addAction(0, "끄기", stop).build());

            Builder builder = new Builder().setSession(title)
                    .setConfigureIntent(show).setMtu(1500)
                    .addAddress("10.86.0.1", 32).addAddress("fd86:8741::1", 128)
                    .addRoute("0.0.0.0", 0).addRoute("::", 0);
            // Never establish an empty allowlist. Android would route every app through it.
            for (String name : selected) {
                if (!selectable(this, name)) throw new IOException();
                builder.addAllowedApplication(name);
            }
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
            System.loadLibrary("appvpn");
            try (ParcelFileDescriptor tunnel = builder.establish()) {
                if (tunnel == null) throw new IOException();
                // Replace the old tunnel only after Android accepted the new allowlist.
                if (opened) {
                    MAIN.removeCallbacks(monitor);
                    closeTunnel();
                    opened = false;
                }
                if (openTunnel(tunnel.getFd()) != 1) throw new IOException();
                opened = true;
            }
            running = Collections.unmodifiableSet(selected);
            if (statusChanged != null) statusChanged.run();
            monitor.run();
        } catch (Exception | LinkageError error) {
            Toast.makeText(this, "시작하지 못했습니다. 선택한 앱과 VPN 권한을 확인해 주세요.", Toast.LENGTH_LONG).show();
            shutdown();
        }
        return START_NOT_STICKY;
    }

    private final Runnable monitor = new Runnable() {
        @Override public void run() {
            if (!opened) return;
            if (splitCount() < 0) shutdown();
            else MAIN.postDelayed(this, 2000);
        }
    };

    private void shutdown() {
        release();
        stopSelf();
    }

    private void release() {
        MAIN.removeCallbacks(monitor);
        if (opened) {
            opened = false;
            closeTunnel();
        }
        running = Collections.emptySet();
        if (statusChanged != null) statusChanged.run();
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    @Override public void onRevoke() { MAIN.post(this::shutdown); }

    @Override public void onDestroy() {
        release();
        super.onDestroy();
    }
}
