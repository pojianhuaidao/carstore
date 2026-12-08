package com.carstore.market;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import java.io.File;

/**
 * 文件互传前台服务：把局域网共享常驻在通知栏，避免切到别的界面后共享断掉。
 */
public class FileShareService extends Service {

    public static final String ACTION_START = "com.carstore.market.share.START";
    public static final String ACTION_STOP = "com.carstore.market.share.STOP";
    public static final String EXTRA_DIR = "dir";

    private static final String CHANNEL_ID = "carstore_share";
    private static final int NOTIFY_ID = 8801;

    private static FileShareServer server;
    private static String shareDir;

    public static boolean isRunning() {
        return server != null && server.isRunning();
    }

    public static FileShareServer server() {
        return server;
    }

    public static String shareDirPath() {
        return shareDir;
    }

    public static void start(Context context, File dir) {
        Intent it = new Intent(context, FileShareService.class);
        it.setAction(ACTION_START);
        if (dir != null) {
            it.putExtra(EXTRA_DIR, dir.getAbsolutePath());
        }
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(it);
        } else {
            context.startService(it);
        }
    }

    public static void stop(Context context) {
        Intent it = new Intent(context, FileShareService.class);
        it.setAction(ACTION_STOP);
        context.startService(it);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        String dir = intent == null ? null : intent.getStringExtra(EXTRA_DIR);
        boolean ok = startShare(dir);
        startForeground(NOTIFY_ID, buildNotification(ok));
        return START_STICKY;
    }

    private boolean startShare(String dir) {
        if (dir != null && !dir.equals(shareDir) && server != null) {
            server.stop();
            server = null;
        }
        if (server == null) {
            File root = dir == null || dir.trim().isEmpty()
                    ? FileShareActivity.defaultShareDir(this) : new File(dir);
            server = new FileShareServer(this, root);
            shareDir = root.getAbsolutePath();
        }
        if (!server.isRunning()) {
            try {
                server.start();
            } catch (Exception e) {
                server = null;
                shareDir = null;
                return false;
            }
        }
        return true;
    }

    private void shutdown() {
        if (server != null) {
            server.stop();
            server = null;
        }
        shareDir = null;
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification(boolean ok) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "文件互传",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
        Intent open = new Intent(this, FileShareActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flag = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flag);

        String title = ok ? "文件互传已开启" : "文件互传启动失败";
        StringBuilder text = new StringBuilder();
        if (ok) {
            java.util.List<String> ips = FileShareServer.localAddresses();
            if (ips.isEmpty()) {
                text.append("当前没有可用局域网地址");
            } else {
                for (int i = 0; i < ips.size(); i++) {
                    if (i > 0) {
                        text.append(" / ");
                    }
                    text.append("http://").append(ips.get(i)).append(':').append(FileShareServer.PORT);
                }
            }
        } else {
            text.append("端口 ").append(FileShareServer.PORT).append(" 被占用，请重试");
        }

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(text.toString())
                .setStyle(new Notification.BigTextStyle().bigText(text.toString()))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(true)
                .setContentIntent(pi);
        if (Build.VERSION.SDK_INT >= 21) {
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
        }
        return b.build();
    }
}
