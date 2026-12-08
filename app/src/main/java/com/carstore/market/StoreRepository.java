package com.carstore.market;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 清单仓库：三层来源，优先级为
 * 1) 外部可编辑文件 /sdcard/Android/data/包名/files/apps.json（用户自己维护）
 * 2) 从清单在线地址缓存的 apps_remote.json
 * 3) 内置 assets/apps.json
 */
public class StoreRepository {

    private static final String TAG = "StoreRepo";
    public static final String ASSET_NAME = "apps.json";
    private static final String CACHE_NAME = "apps_remote.json";

    private final Context app;
    private String lastRaw;

    private static String stripBom(String s) {
        if (s == null) {
            return "";
        }
        if (!s.isEmpty() && s.charAt(0) == '\uFEFF') {
            s = s.substring(1);
        }
        return s.trim();
    }

    /**
     * 把当前生效的清单写成外部可编辑文件，便于用户自行增删应用条目。
     * 若外部文件已存在则直接返回，不覆盖用户已有内容。
     */
    public File exportExternal() throws Exception {
        File f = externalFile();
        if (f.isFile() && f.length() > 0) {
            return f;
        }
        if (lastRaw == null) {
            load();
        }
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(lastRaw.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
        return f;
    }

    public StoreRepository(Context context) {
        this.app = context.getApplicationContext();
    }

    public File externalFile() {
        File dir = app.getExternalFilesDir(null);
        if (dir == null) {
            dir = app.getFilesDir();
        }
        return new File(dir, ASSET_NAME);
    }

    private File remoteCache() {
        return new File(app.getFilesDir(), CACHE_NAME);
    }

    /** 读取本地可用清单（不联网） */
    public StoreModel load() throws Exception {
        File ext = externalFile();
        if (ext.isFile() && ext.length() > 0) {
            try {
                return parse(readFile(ext), "外部清单 " + ext.getAbsolutePath());
            } catch (Exception e) {
                Log.w(TAG, "外部清单解析失败，回退", e);
            }
        }
        File cache = remoteCache();
        if (cache.isFile() && cache.length() > 0) {
            try {
                return parse(readFile(cache), "远程缓存清单");
            } catch (Exception e) {
                Log.w(TAG, "远程缓存解析失败，回退", e);
            }
        }
        return parse(readAsset(), "内置清单");
    }

    /** 从网络刷新清单；失败抛异常，调用方保留旧数据 */
    public StoreModel refresh(String url) throws Exception {
        if (Utils.isEmpty(url)) {
            throw new IllegalArgumentException("清单地址为空");
        }
        String json = httpGet(url);
        StoreModel model = parse(json, "远程清单 " + url);
        File cache = remoteCache();
        try (FileOutputStream fos = new FileOutputStream(cache)) {
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
        if (Utils.isEmpty(model.manifestUrl)) {
            model.manifestUrl = url;
        }
        return model;
    }

    private String readAsset() throws Exception {
        try (InputStream is = app.getAssets().open(ASSET_NAME)) {
            return readStream(is);
        }
    }

    private String readFile(File f) throws Exception {
        try (InputStream is = new java.io.FileInputStream(f)) {
            return readStream(is);
        }
    }

    private String readStream(InputStream is) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) CarStore/1.0");
        conn.connect();
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("HTTP " + code);
        }
        try (InputStream is = conn.getInputStream()) {
            return readStream(is);
        } finally {
            conn.disconnect();
        }
    }

    private StoreModel parse(String json, String source) throws Exception {
        json = stripBom(json);
        lastRaw = json;
        JSONObject root = new JSONObject(json);
        StoreModel model = new StoreModel();
        String title = root.optString("title", "");
        if (!Utils.isEmpty(title)) {
            model.title = title;
        }
        model.manifestUrl = root.optString("manifestUrl", "");
        model.manifestVersion = root.optString("manifestVersion", "");

        JSONArray cats = root.optJSONArray("categories");
        if (cats != null) {
            for (int i = 0; i < cats.length(); i++) {
                JSONObject o = cats.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                StoreModel.Category c = new StoreModel.Category();
                c.id = o.optString("id", "");
                c.name = o.optString("name", "");
                c.icon = o.optString("icon", c.id);
                if (Utils.isEmpty(c.id) || Utils.isEmpty(c.name)) {
                    continue;
                }
                model.categories.add(c);
            }
        }
        if (model.categoryOf("all") == null) {
            StoreModel.Category all = new StoreModel.Category();
            all.id = "all";
            all.name = "全部";
            all.icon = "all";
            model.categories.add(0, all);
        }

        JSONArray apps = root.optJSONArray("apps");
        if (apps != null) {
            for (int i = 0; i < apps.length(); i++) {
                JSONObject o = apps.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                StoreModel.AppEntry e = new StoreModel.AppEntry();
                e.name = o.optString("name", "");
                e.packageName = o.optString("packageName", "");
                e.category = o.optString("category", "");
                e.version = o.optString("version", "");
                e.versionName = o.optString("versionName", "");
                e.versionCode = o.optLong("versionCode", 0L);
                e.summary = o.optString("summary", "");
                // 详情页字段，旧清单没有时保持空串，界面自动回退
                e.desc = o.optString("desc", "");
                e.developer = o.optString("developer", "");
                e.tag = o.optString("tag", "");
                e.iconUrl = o.optString("iconUrl", "");
                e.iconAsset = o.optString("iconAsset", "");
                e.url = o.optString("url", "");
                e.size = o.optString("size", "");
                e.homepage = o.optString("homepage", "");
                // 动态解析相关字段，旧清单没有这些键时保持空串，向后兼容
                e.resolveUrl = o.optString("resolveUrl", "");
                e.resolveType = o.optString("resolveType", "");
                e.resolveRegex = o.optString("resolveRegex", "");
                e.resolvePath = o.optString("resolvePath", "");
                e.resolveVersionPath = o.optString("resolveVersionPath", "");
                e.referer = o.optString("referer", "");
                // 内置入口/外链入口标记：非空时该条目不是可下载安装包，由本地页面承载
                e.action = o.optString("action", "");
                if (Utils.isEmpty(e.name)
                        || (Utils.isEmpty(e.action)
                        && Utils.isEmpty(e.homepage)
                        && Utils.isEmpty(e.url)
                        && Utils.isEmpty(e.resolveUrl))) {
                    Log.w(TAG, "跳过缺少 name 或下载地址的条目: " + o);
                    continue;
                }
                if (Utils.isEmpty(e.category)) {
                    e.category = "other";
                }
                model.apps.add(e);
            }
        }
        Log.i(TAG, "清单加载完成(" + source + ")：分类 " + model.categories.size()
                + "，应用 " + model.apps.size());
        return model;
    }
}
