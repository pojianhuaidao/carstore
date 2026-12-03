package com.carstore.market;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 轻量网络图标加载器：线程池 + 内存缓存，不依赖第三方库 */
public class ImageLoader {

    private static ImageLoader instance;

    public static synchronized ImageLoader get() {
        if (instance == null) {
            instance = new ImageLoader();
        }
        return instance;
    }

    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private final Set<String> loading = new HashSet<>();
    private final Set<String> failed = new HashSet<>();

    public void load(final String url, final ImageView target) {
        if (url == null || url.trim().isEmpty()) {
            return;
        }
        final String key = url.trim();
        target.setTag(key);
        Bitmap cached = cache.get(key);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        if (failed.contains(key)) {
            return;
        }
        synchronized (loading) {
            if (loading.contains(key)) {
                return;
            }
            loading.add(key);
        }
        pool.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = download(key);
            } catch (Exception ignored) {
            }
            final Bitmap result = bmp;
            main.post(() -> {
                synchronized (loading) {
                    loading.remove(key);
                }
                if (result == null) {
                    failed.add(key);
                    return;
                }
                cache.put(key, result);
                if (key.equals(target.getTag())) {
                    target.setImageBitmap(result);
                }
            });
        });
    }

    private Bitmap download(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) CarStore/1.0");
        try (InputStream is = conn.getInputStream()) {
            return BitmapFactory.decodeStream(is);
        } finally {
            conn.disconnect();
        }
    }
}
