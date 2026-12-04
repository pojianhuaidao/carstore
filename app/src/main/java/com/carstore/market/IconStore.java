package com.carstore.market;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 应用图标仓库：统一按“软件自带图标”优先级取图，替代原来的首字母色块。
 *
 * 取图顺序（前一级命中即止）：
 * 1) 本机已安装该应用：直接取 PackageManager 里的应用图标，即软件自带图标，最真实；
 * 2) 安装包内置图标 assets/icons/&lt;包名&gt;.png，构建期从官方渠道提取，未安装也能显示原图标；
 * 3) 本地磁盘缓存 filesDir/icons/&lt;包名&gt;.png，之前网络取到的图标，离线可用；
 * 4) 清单里的 iconUrl 网络图标，取到后落盘缓存，后续秒开；
 * 5) 以上都没有，才回退首字母色块。
 */
public class IconStore {

    private static final String TAG = "IconStore";
    private static final String ASSET_DIR = "icons";
    private static final String CACHE_DIR = "icons";

    private static IconStore instance;

    public static synchronized IconStore get(Context context) {
        if (instance == null) {
            instance = new IconStore(context.getApplicationContext());
        }
        return instance;
    }

    private final Context app;
    private final PackageManager pm;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> memory = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    /** 已经确认过没有图标的键，避免反复重试 */
    private final Set<String> missing = new HashSet<>();
    private final Set<String> loading = new HashSet<>();

    private IconStore(Context context) {
        this.app = context;
        this.pm = context.getPackageManager();
    }

    /** 包名（或名称）对应的内置图标资源名 */
    private static String assetNameOf(StoreModel.AppEntry entry) {
        if (entry == null) {
            return "";
        }
        if (!Utils.isEmpty(entry.iconAsset)) {
            String n = entry.iconAsset.trim();
            return n.toLowerCase().endsWith(".png") ? n : n + ".png";
        }
        String key = entry.key();
        if (Utils.isEmpty(key)) {
            return "";
        }
        return key.replaceAll("[^A-Za-z0-9._-]", "_") + ".png";
    }

    private File cacheFileOf(StoreModel.AppEntry entry) {
        String name = assetNameOf(entry);
        if (Utils.isEmpty(name)) {
            return null;
        }
        File dir = new File(app.getFilesDir(), CACHE_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        return new File(dir, name);
    }

    /**
     * 绑定图标到 ImageView；任何一级都没有命中时调用 fallback 让调用方显示首字母色块。
     * 必须在主线程调用。
     */
    public void bind(final StoreModel.AppEntry entry, final ImageView target, final Runnable fallback) {
        if (entry == null || target == null) {
            if (fallback != null) {
                fallback.run();
            }
            return;
        }
        final String key = entry.key();
        target.setTag(key);
        // 1) 内存缓存
        Bitmap cached = memory.get(key);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        if (missing.contains(key)) {
            // 已经确认取不到，但已安装应用可能是刚装上的，允许再查一次已安装图标
            Drawable installed = installedIcon(entry.packageName);
            if (installed != null) {
                target.setImageDrawable(installed);
                return;
            }
            if (fallback != null) {
                fallback.run();
            }
            return;
        }
        synchronized (loading) {
            if (loading.contains(key)) {
                return;
            }
            loading.add(key);
        }
        pool.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = resolve(entry);
            } catch (Exception e) {
                Log.w(TAG, "图标解析异常: " + key, e);
            }
            final Bitmap result = bitmap;
            main.post(() -> {
                synchronized (loading) {
                    loading.remove(key);
                }
                if (result == null) {
                    Drawable installed = installedIcon(entry.packageName);
                    if (installed != null) {
                        target.setImageDrawable(installed);
                        return;
                    }
                    missing.add(key);
                    if (fallback != null) {
                        fallback.run();
                    }
                    return;
                }
                memory.put(key, result);
                if (key.equals(target.getTag())) {
                    target.setImageBitmap(result);
                }
            });
        });
    }

    /** 后台线程：按 2)3)4) 顺序取图标位图 */
    private Bitmap resolve(StoreModel.AppEntry entry) {
        String pkg = entry.packageName == null ? "" : entry.packageName.trim();
        // 已安装应用的图标是 Drawable，只有位图形态才走这里；非位图在 bind 里直接设置
        Drawable installed = installedIcon(pkg);
        if (installed instanceof BitmapDrawable) {
            return ((BitmapDrawable) installed).getBitmap();
        }
        // 2) 内置图标
        Bitmap asset = decodeAsset(assetNameOf(entry));
        if (asset != null) {
            return asset;
        }
        // 3) 磁盘缓存
        File cache = cacheFileOf(entry);
        if (cache != null && cache.isFile()) {
            Bitmap bmp = BitmapFactory.decodeFile(cache.getAbsolutePath());
            if (bmp != null) {
                return bmp;
            }
        }
        // 4) 网络图标
        if (!Utils.isEmpty(entry.iconUrl)) {
            Bitmap bmp = download(entry.iconUrl.trim());
            if (bmp != null) {
                saveCache(cache, bmp);
                return bmp;
            }
        }
        return null;
    }

    private Bitmap decodeAsset(String name) {
        if (Utils.isEmpty(name)) {
            return null;
        }
        try (InputStream is = app.getAssets().open(ASSET_DIR + "/" + name)) {
            return BitmapFactory.decodeStream(is);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 本机已安装应用的真实图标，取不到返回 null */
    private Drawable installedIcon(String packageName) {
        if (Utils.isEmpty(packageName)) {
            return null;
        }
        try {
            return pm.getApplicationIcon(packageName);
        } catch (Exception ignored) {
            return null;
        }
    }

    private Bitmap download(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) CarStore/1.3");
            try (InputStream is = conn.getInputStream()) {
                return BitmapFactory.decodeStream(is);
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * 从已下载的安装包里解出软件自带的 launcher 图标并写入本地缓存。
     * 下载完成时调用一次，之后即使没安装也能显示真实图标，不必等装上才有。
     */
    public void putFromApk(final StoreModel.AppEntry entry, final File apk) {
        if (entry == null || apk == null || !apk.isFile()) {
            return;
        }
        pool.execute(() -> {
            try {
                PackageInfo info = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                if (info == null || info.applicationInfo == null) {
                    return;
                }
                // 未安装的 APK 必须补上 sourceDir，否则 loadIcon 取不到资源
                info.applicationInfo.sourceDir = apk.getAbsolutePath();
                info.applicationInfo.publicSourceDir = apk.getAbsolutePath();
                Bitmap bitmap = drawableToBitmap(info.applicationInfo.loadIcon(pm));
                if (bitmap == null) {
                    return;
                }
                File target = cacheFileOf(entry);
                saveCache(target, bitmap);
                synchronized (missing) {
                    missing.remove(entry.key());
                }
                memory.put(entry.key(), bitmap);
                Log.i(TAG, "已从安装包提取自带图标: " + entry.key());
            } catch (Throwable e) {
                Log.w(TAG, "提取安装包图标失败: " + entry.key(), e);
            }
        });
    }

    /** Drawable 转位图，最大边压到 192px，避免大图标占内存 */
    private static Bitmap drawableToBitmap(Drawable drawable) {
        if (drawable == null) {
            return null;
        }
        if (drawable instanceof BitmapDrawable) {
            Bitmap raw = ((BitmapDrawable) drawable).getBitmap();
            if (raw != null) {
                return raw;
            }
        }
        int w = Math.max(1, drawable.getIntrinsicWidth());
        int h = Math.max(1, drawable.getIntrinsicHeight());
        float scale = Math.min(1f, 192f / Math.max(w, h));
        w = Math.max(1, (int) (w * scale));
        h = Math.max(1, (int) (h * scale));
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        drawable.setBounds(0, 0, w, h);
        drawable.draw(canvas);
        return out;
    }

    private void saveCache(File target, Bitmap bitmap) {
        if (target == null || bitmap == null) {
            return;
        }
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(target);
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
        } catch (Exception ignored) {
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 首字母徽标：给 TextView 上色并显示首字 */
    public static void applyLetter(TextView letter, StoreModel.AppEntry entry) {
        if (letter == null) {
            return;
        }
        String name = entry == null || entry.name == null ? "" : entry.name.trim();
        if (name.isEmpty()) {
            letter.setText("?");
            return;
        }
        int end = 1;
        if (name.length() >= 2 && Character.isLetter(name.charAt(0))
                && Character.isUpperCase(name.charAt(0))) {
            // 英文名取前两个字母，读数更像正常标识
            char second = name.charAt(1);
            if (Character.isLetter(second) && Character.isLowerCase(second)) {
                end = 2;
            }
        }
        letter.setText(name.substring(0, end).toUpperCase());
    }
}
