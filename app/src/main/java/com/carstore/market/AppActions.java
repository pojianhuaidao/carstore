package com.carstore.market;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 应用动作集合：下载 / 安装 / 打开。主界面和详情页共用同一套逻辑，
 * 保证在列表里点下载和在详情页点下载，走的解析、镜像、安装流程完全一致。
 */
public final class AppActions {

    /** 动作反馈回调，均在主线程回调 */
    public interface Callback {
        /** 状态可能变了，刷新界面 */
        void onChanged();

        /** 给用户的提示 */
        void onMessage(String message);
    }

    private AppActions() {
    }

    private static void toast(Context context, Callback cb, String msg) {
        if (cb != null) {
            cb.onMessage(msg);
            return;
        }
        if (context != null) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------ 打开

    /** 打开已安装应用 */
    public static void open(Context context, StoreModel.AppEntry entry, Callback cb) {
        if (entry == null || Utils.isEmpty(entry.packageName)) {
            toast(context, cb, "该应用没有声明包名");
            return;
        }
        try {
            ApkInstaller.openApp(context, entry.packageName);
            toast(context, cb, "正在打开 " + entry.name);
        } catch (Exception e) {
            toast(context, cb, "打开失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 下载

    /**
     * 发起下载：配置了动态解析的先实时向官方渠道解析最新直链，
     * 解析不到再退回清单里的静态地址或官方下载页。
     */
    public static void download(final Context context, final DownloadCenter dc,
                                final StoreModel.AppEntry entry, final Callback cb) {
        if (entry == null || dc == null) {
            return;
        }
        if (!entry.hasResolver()) {
            startWithUrl(context, dc, entry, entry.url, cb);
            return;
        }
        toast(context, cb, "正在获取 " + entry.name + " 官方最新地址…");
        final Handler main = new Handler(Looper.getMainLooper());
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.execute(() -> {
            String resolved = "";
            try {
                LinkResolver.Result r = LinkResolver.resolveDetailed(entry);
                if (r != null && r.isOk()) {
                    resolved = r.url == null ? "" : r.url;
                }
            } catch (Exception ignored) {
            }
            final String url = resolved;
            main.post(() -> {
                if (!Utils.isEmpty(url)) {
                    startWithUrl(context, dc, entry, url, cb);
                } else if (entry.isDirectApk()) {
                    startWithUrl(context, dc, entry, entry.url, cb);
                } else {
                    String page = !Utils.isEmpty(entry.homepage) ? entry.homepage : entry.url;
                    if (!Utils.isEmpty(page)) {
                        toast(context, cb, "未取到最新直链，已打开官方下载页");
                        try {
                            ApkInstaller.openUrl(context, page);
                        } catch (Exception ignored) {
                        }
                    } else {
                        toast(context, cb, "获取官方下载地址失败");
                    }
                }
            });
            pool.shutdown();
        });
    }

    private static void startWithUrl(Context context, DownloadCenter dc, StoreModel.AppEntry entry,
                                     String url, Callback cb) {
        if (Utils.isEmpty(url)) {
            String page = !Utils.isEmpty(entry.homepage) ? entry.homepage : "";
            if (!Utils.isEmpty(page)) {
                toast(context, cb, "暂无直链，已打开官方页面");
                try {
                    ApkInstaller.openUrl(context, page);
                } catch (Exception ignored) {
                }
            } else {
                toast(context, cb, "没有可用的下载地址");
            }
            return;
        }
        try {
            dc.start(entry, url);
            toast(context, cb, "开始下载 " + entry.name);
            if (cb != null) {
                cb.onChanged();
            }
        } catch (Exception e) {
            toast(context, cb, "下载发起失败：" + e.getMessage());
        }
    }

    /** 取消下载 */
    public static void cancel(Context context, DownloadCenter dc, StoreModel.AppEntry entry, Callback cb) {
        if (dc == null || entry == null) {
            return;
        }
        dc.cancel(entry.key());
        toast(context, cb, "已取消下载");
        if (cb != null) {
            cb.onChanged();
        }
    }

    // ------------------------------------------------------------ 安装

    /** 安装已下载完成的包 */
    public static void install(Context context, DownloadCenter dc, StoreModel.AppEntry entry, Callback cb) {
        if (dc == null || entry == null) {
            return;
        }
        long id = dc.downloadIdOf(entry.key());
        int[] st = dc.statusOf(id);
        if (st == null || st.length == 0 || st[0] != DownloadCenter.STATE_DONE) {
            toast(context, cb, "安装包未就绪");
            return;
        }
        File apk = dc.apkFileOf(id);
        if (apk == null || !apk.isFile()) {
            toast(context, cb, "安装包已不存在，请重新下载");
            dc.clear(entry.key());
            if (cb != null) {
                cb.onChanged();
            }
            return;
        }
        if (!ApkInstaller.canInstall(context)) {
            ApkInstaller.requestInstallPermission(context);
            toast(context, cb, "请先允许安装未知来源应用");
            return;
        }
        // 安装包已在本地，顺手把软件自带的 launcher 图标解出来缓存，装好后卡片就是真图标
        IconStore.get(context).putFromApk(entry, apk);
        try {
            ApkInstaller.install(context, apk);
        } catch (Exception e) {
            toast(context, cb, "安装失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 状态

    /** 已安装版本名，未安装返回 null */
    public static String installedVersion(Context context, String packageName) {
        if (context == null || Utils.isEmpty(packageName)) {
            return null;
        }
        try {
            return context.getPackageManager()
                    .getPackageInfo(packageName, 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }
}
