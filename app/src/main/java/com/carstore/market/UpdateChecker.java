package com.carstore.market;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** 检查更新：读取 GitHub Release，比较版本号；GitHub API 也走加速通道 */
public final class UpdateChecker {

    /** 项目仓库（关于页展示与检查更新都用它） */
    public static final String REPO = "pojianhuaidao/carstore";
    public static final String PROJECT_URL = "https://github.com/" + REPO;
    public static final String RELEASES_URL = PROJECT_URL + "/releases";

    public static final String PREFS = "carstore_settings";
    public static final String KEY_AUTO = "auto_check_update";
    public static final String KEY_LAST = "last_check_time";
    /** 最近一次成功拉取到的最新版本缓存（离线时也能展示 GitHub 上的最新版本） */
    public static final String KEY_LATEST_TAG = "latest_tag";
    public static final String KEY_LATEST_VERSION = "latest_version";
    public static final String KEY_LATEST_TIME = "latest_time";

    private static final String API_LATEST =
            "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String ATOM_URL =
            "https://github.com/" + REPO + "/releases.atom";
    /** 单次探测的超时收紧，避免直连不通时长时间无反馈 */
    private static final int CONNECT_TIMEOUT = 6000;
    private static final int READ_TIMEOUT = 9000;

    /** 自动检查的最小间隔，避免每次打开都请求网络 */
    private static final long AUTO_INTERVAL_MS = 12 * 60 * 60 * 1000L;

    public interface Callback {
        void onResult(Result result);
    }

    public static class Result {
        public boolean success;
        public boolean hasUpdate;
        public String latestTag = "";
        public String latestVersion = "";
        public String downloadUrl = "";
        public String releasePage = "";
        public String message = "";
    }

    private UpdateChecker() {
    }

    public static String versionName(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.2.0";
        }
    }

    @SuppressWarnings("deprecation")
    public static long versionCode(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 3L;
        }
    }

    /** 异步检查，回调在主线程 */
    public static void checkAsync(final Context ctx, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            final Result r = checkBlocking(app);
            if (cb != null) {
                new Handler(Looper.getMainLooper()).post(() -> cb.onResult(r));
            }
        }).start();
    }

    /** 阻塞检查：GitHub REST API（官方 + 加速镜像）优先，失败再用 release atom 兜底 */
    public static Result checkBlocking(Context ctx) {
        Result r = new Result();
        Exception last = null;
        for (String api : GithubMirror.apiCandidates(API_LATEST)) {
            try {
                fillFromJson(r, new JSONObject(httpGet(api)));
                return finish(r, ctx);
            } catch (Exception e) {
                last = e;
            }
        }
        for (String feed : GithubMirror.atomCandidates(ATOM_URL)) {
            try {
                String tag = pickTagFromAtom(httpGet(feed));
                if (!tag.isEmpty()) {
                    fillFromTag(r, tag);
                    return finish(r, ctx);
                }
                last = new IllegalStateException("release 源无有效版本号");
            } catch (Exception e) {
                last = e;
            }
        }
        r.success = false;
        r.message = "检查更新失败：" + (last == null ? "网络不可用" : last.getMessage());
        return r;
    }

    private static void fillFromJson(Result r, JSONObject o) {
        r.latestTag = o.optString("tag_name", "");
        r.latestVersion = normalizeVersion(r.latestTag);
        r.releasePage = o.optString("html_url", RELEASES_URL);
        JSONArray assets = o.optJSONArray("assets");
        String apkName = "";
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) {
                    continue;
                }
                String name = a.optString("name", "");
                if (name.toLowerCase().endsWith(".apk")) {
                    apkName = name;
                    r.downloadUrl = GithubMirror.accelerate(a.optString("browser_download_url", ""));
                    break;
                }
            }
        }
        if (r.downloadUrl.isEmpty() && !r.latestTag.isEmpty() && !apkName.isEmpty()) {
            r.downloadUrl = GithubMirror.accelerate(assetUrl(r.latestTag, apkName));
        }
    }

    /** atom 源没有资产列表，按 CI 固定命名规则拼出安装包地址 */
    private static void fillFromTag(Result r, String tag) {
        r.latestTag = tag;
        r.latestVersion = normalizeVersion(tag);
        r.releasePage = PROJECT_URL + "/releases/tag/" + tag;
        r.downloadUrl = GithubMirror.accelerate(
                assetUrl(tag, "CarStore-" + normalizeVersion(tag) + "-arm64-v8a.apk"));
    }

    private static String assetUrl(String tag, String assetName) {
        return PROJECT_URL + "/releases/download/" + tag + "/" + assetName;
    }

    /** 收口：比较版本、生成提示、写入最新版本缓存 */
    private static Result finish(Result r, Context ctx) {
        r.success = !r.latestVersion.isEmpty();
        r.hasUpdate = compareVersion(r.latestVersion, versionName(ctx)) > 0;
        r.message = !r.success ? "检查更新失败：release 信息为空"
                : (r.hasUpdate ? "发现新版本 " + r.latestVersion
                : "已是最新版本（" + versionName(ctx) + "）");
        if (r.success) {
            ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LATEST_TAG, r.latestTag)
                    .putString(KEY_LATEST_VERSION, r.latestVersion)
                    .putLong(KEY_LATEST_TIME, System.currentTimeMillis())
                    .apply();
        }
        return r;
    }

    /** 从 releases.atom 中取最新一条的 tag */
    private static String pickTagFromAtom(String xml) {
        if (xml == null || xml.isEmpty()) {
            return "";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("releases/tag/([^\"<\\s]+)").matcher(xml);
        if (m.find()) {
            return m.group(1).trim();
        }
        m = java.util.regex.Pattern.compile("CarStore\\s+(v?[0-9][0-9.]*)").matcher(xml);
        if (m.find()) {
            return m.group(1).trim();
        }
        return "";
    }

    /** 缓存中的 GitHub 最新版本，从未成功拉取过返回空串 */
    public static String cachedLatestVersion(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LATEST_VERSION, "");
    }

    /** 缓存拉取时间的可读文本，无缓存返回空串 */
    public static String cachedLatestTime(Context ctx) {
        long t = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_LATEST_TIME, 0L);
        if (t <= 0) {
            return "";
        }
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(new java.util.Date(t));
    }

    /** 启动时静默检查，受「自动检查更新」开关控制 */
    public static void autoCheckIfEnabled(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        final SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_AUTO, true)) {
            return;
        }
        long last = sp.getLong(KEY_LAST, 0L);
        if (System.currentTimeMillis() - last < AUTO_INTERVAL_MS) {
            return;
        }
        checkAsync(app, r -> {
            // 失败不记时间，避免一次网络抖动把下次自动检查推到 12 小时之后
            if (!r.success) {
                return;
            }
            sp.edit().putLong(KEY_LAST, System.currentTimeMillis()).apply();
            if (r.hasUpdate) {
                Toast.makeText(app, "发现新版本 " + r.latestVersion + "，可到「关于」里更新",
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(READ_TIMEOUT);
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "CarStore-Android");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.connect();
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("HTTP " + code);
        }
        StringBuilder sb = new StringBuilder();
        try (InputStream is = conn.getInputStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } finally {
            conn.disconnect();
        }
        return sb.toString();
    }

    /** v1.2.0 / 1.2.0-xxx 统一成 1.2.0 形式 */
    private static String normalizeVersion(String tag) {
        if (tag == null) {
            return "";
        }
        String v = tag.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        int cut = v.indexOf('-');
        if (cut > 0) {
            v = v.substring(0, cut);
        }
        return v;
    }

    /** 按数值段比较版本，a>b 返回正数 */
    public static int compareVersion(String a, String b) {
        String[] sa = (a == null ? "" : a).split("\\.");
        String[] sb = (b == null ? "" : b).split("\\.");
        int n = Math.max(sa.length, sb.length);
        for (int i = 0; i < n; i++) {
            int va = i < sa.length ? toInt(sa[i]) : 0;
            int vb = i < sb.length ? toInt(sb[i]) : 0;
            if (va != vb) {
                return va - vb;
            }
        }
        return 0;
    }

    private static int toInt(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }
}
