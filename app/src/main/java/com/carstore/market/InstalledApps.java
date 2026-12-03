package com.carstore.market;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.util.HashMap;
import java.util.Map;

/** 已安装应用查询（带短时缓存，避免网格滚动时反复查 PackageManager） */
public class InstalledApps {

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
        if (now - lastClear > 60_000L) {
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
            info.installed = true;
            info.versionName = pi.versionName == null ? "" : pi.versionName;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                info.versionCode = pi.getLongVersionCode();
            } else {
                info.versionCode = pi.versionCode;
            }
        } catch (Exception ignored) {
            info.installed = false;
        }
        cache.put(packageName, info);
        return info;
    }
}
