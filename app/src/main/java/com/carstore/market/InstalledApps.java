package com.carstore.market;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 已安装应用查询（带短时缓存，避免网格滚动时反复查 PackageManager） */
public class InstalledApps {

    private static final String TAG = "InstalledApps";
    /** 缓存有效期：安装/卸载后最多 10 秒即自动失效，避免列表长期沿用旧状态 */
    private static final long CACHE_TTL = 10_000L;

    public static class Info {
        public boolean installed;
        public long versionCode;
        public String versionName = "";

        public static final Info NONE = new Info();
    }

    private final PackageManager pm;
    private final Map<String, Info> cache = new HashMap<>();
    private long lastClear = 0L;

    public InstalledApps(Context context) {
        this.pm = context.getPackageManager();
    }

    public void invalidate() {
        cache.clear();
        lastClear = System.currentTimeMillis();
    }

    public Info query(String packageName) {
        if (Utils.isEmpty(packageName)) {
            return Info.NONE;
        }
        long now = System.currentTimeMillis();
        if (now - lastClear > CACHE_TTL) {
            cache.clear();
            lastClear = now;
        }
        Info cached = cache.get(packageName);
        if (cached != null) {
            return cached;
        }
        Info info = new Info();
        try {
            PackageInfo pi = pm.getPackageInfo(packageName, 0);
            fill(info, pi);
        } catch (Exception e) {
            PackageInfo fallback = findByList(packageName);
            if (fallback != null) {
                fill(info, fallback);
                Log.w(TAG, "getPackageInfo failed but visible: " + packageName);
            } else {
                info.installed = false;
                Log.w(TAG, "not installed or invisible: " + packageName + " (" + e.getClass().getSimpleName() + ")");
            }
        }
        cache.put(packageName, info);
        return info;
    }

    private void fill(Info info, PackageInfo pi) {
        info.installed = true;
        info.versionName = pi.versionName == null ? "" : pi.versionName;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.versionCode = pi.getLongVersionCode();
        } else {
            info.versionCode = pi.versionCode;
        }
    }

    private PackageInfo findByList(String packageName) {
        try {
            List<PackageInfo> all = pm.getInstalledPackages(0);
            if (all != null) {
                for (PackageInfo pi : all) {
                    if (pi != null && packageName.equals(pi.packageName)) {
                        return pi;
                    }
                }
            }
        } catch (Exception ignored) {
            // ignore
        }
        return null;
    }
}
