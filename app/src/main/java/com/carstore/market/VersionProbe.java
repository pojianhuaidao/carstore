package com.carstore.market;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 官方最新版本探测器：详情页每次打开都去官方渠道实时识别版本号，而不是只写死在清单里。
 *
 * 识别顺序（命中即止）：
 * 1) 官方接口（resolveType=json）里按 resolveVersionPath 取值；
 * 2) 官方页面 HTML 正文里的版本表述，也会继续读取页面引用的 JS 脚本，
 *    覆盖“版本号只出现在当前 JS 里”的情况；
 * 3) 官方 APK 直链文件名里的版本号（如 app-8.9.5-arm64.apk）；
 * 4) 以上都失败才回退清单里写的版本。
 *
 * 结果按包名缓存 30 分钟，避免频繁访问官方站点；同步方法，必须在后台线程调用。
 */
public final class VersionProbe {

    private static final String TAG = "VersionProbe";
    private static final int TIMEOUT_MS = 9000;
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SCRIPT = 6;
    private static final long CACHE_TTL_MS = 30 * 60 * 1000L;

    private static final String UA = "Mozilla/5.0 (Linux; Android 12; Car) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    /** 页面 / 脚本里常见的版本表述，按可信度从高到低排列 */
    private static final Pattern[] VERSION_PATTERNS = new Pattern[]{
            // JSON 字段：{"versionName":"8.9.5"} / "version":"8.9.5" / "versionCode"
            Pattern.compile("(?i)[\"'](?:versionName|version_name|version|appVersion|latestVersion)"
                    + "[\"']\\s*[:=]\\s*[\"']v?(\\d+(?:\\.\\d+){1,3})[\"']"),
            // 中文表述：版本号 8.9.5 / 版本：v8.9.5 / 当前版本 v1.2.0
            Pattern.compile("版本(?:号)?\\s*[:：]?\\s*(?:v|V)?\\s*(\\d+(?:\\.\\d+){1,3})"),
            // JS 变量：version = '8.9.5' / ver:"1.0.0"
            Pattern.compile("(?i)\\b(?:ver|version|verName|appVer)\\b\\s*[:=]\\s*[\"']v?(\\d+(?:\\.\\d+){1,3})[\"']"),
            // 兜底：v8.9.5 这种带 v 的写法
            Pattern.compile("(?i)\\bv(\\d+\\.\\d+(?:\\.\\d+){0,2})\\b"),
    };

    /** APK 文件名里的版本 */
    private static final Pattern FILE_VERSION =
            Pattern.compile("(?i)(\\d+\\.\\d+(?:\\.\\d+){0,2})(?=[-_]|\\+build|\\.apk)");

    private static final Pattern SCRIPT_SRC = Pattern.compile(
            "(?is)<script[^>]*?\\bsrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");

    private static final Pattern CHARSET_PATTERN =
            Pattern.compile("(?i)charset\\s*=\\s*[\"']?([a-z0-9_\\-]+)");

    private VersionProbe() {
    }

    /** 探测结果 */
    public static final class Result {
        public final String version;
        /** 版本来源说明，例如「官方接口」「官方页面」「官方直链」 */
        public final String source;
        /** 同时拿到的下载直链，可能为空 */
        public final String url;

        Result(String version, String source, String url) {
            this.version = version == null ? "" : version;
            this.source = source == null ? "" : source;
            this.url = url == null ? "" : url;
        }

        public boolean isOk() {
            return !Utils.isEmpty(version);
        }
    }

    // ------------------------------------------------------------ 缓存

    /** 内存缓存项：列表每次绑定都要读版本，避免每次都走 SharedPreferences */
    private static final class Mem {
        final Result result;
        final long at;

        Mem(Result result, long at) {
            this.result = result;
            this.at = at;
        }
    }

    private static final java.util.Map<String, Mem> MEM = new java.util.HashMap<>();

    private static String cacheKey(StoreModel.AppEntry entry) {
        return "vp_" + entry.key();
    }

    /**
     * 列表与详情页共用的版本展示值：优先已探测到的官方最新版本，回退清单标注版本。
     * 保证同一应用在两处显示完全一致。
     */
    public static String displayVersion(Context context, StoreModel.AppEntry entry) {
        if (entry == null) {
            return "";
        }
        Result c = cached(context, entry);
        if (c != null && c.isOk()) {
            String v = Utils.cleanVersion(c.version);
            if (!Utils.isEmpty(v)) {
                return "v" + v;
            }
        }
        return Utils.displayVersion(entry);
    }

    /**
     * 只取在线探测到的最新版本，不做清单回退；没有探测结果时返回空串。
     * 详情页只展示在线版本号，因此不能再用清单标注值兜底。
     */
    public static String probedVersion(Context context, StoreModel.AppEntry entry) {
        if (context == null || entry == null) {
            return "";
        }
        Result c = cached(context, entry);
        if (c != null && c.isOk()) {
            String v = Utils.cleanVersion(c.version);
            if (!Utils.isEmpty(v)) {
                return "v" + v;
            }
        }
        return "";
    }

    /** 读取未过期的缓存版本，没有则返回 null */
    public static Result cached(Context context, StoreModel.AppEntry entry) {
        if (context == null || entry == null) {
            return null;
        }
        String memKey = cacheKey(entry);
        synchronized (MEM) {
            Mem mem = MEM.get(memKey);
            if (mem != null) {
                if (System.currentTimeMillis() - mem.at <= CACHE_TTL_MS) {
                    return mem.result;
                }
                MEM.remove(memKey);
            }
        }
        try {
            android.content.SharedPreferences p = context.getSharedPreferences("version_probe", 0);
            long at = p.getLong(cacheKey(entry) + "_at", 0L);
            if (at <= 0 || System.currentTimeMillis() - at > CACHE_TTL_MS) {
                return null;
            }
            String v = p.getString(cacheKey(entry) + "_v", "");
            String s = p.getString(cacheKey(entry) + "_s", "");
            String u = p.getString(cacheKey(entry) + "_u", "");
            if (Utils.isEmpty(v)) {
                return null;
            }
            Result r = new Result(v, s, u);
            synchronized (MEM) {
                MEM.put(memKey, new Mem(r, at));
            }
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    private static void save(Context context, StoreModel.AppEntry entry, Result r) {
        if (context == null || entry == null || r == null || !r.isOk()) {
            return;
        }
        synchronized (MEM) {
            MEM.put(cacheKey(entry), new Mem(r, System.currentTimeMillis()));
        }
        try {
            context.getSharedPreferences("version_probe", 0).edit()
                    .putLong(cacheKey(entry) + "_at", System.currentTimeMillis())
                    .putString(cacheKey(entry) + "_v", r.version)
                    .putString(cacheKey(entry) + "_s", r.source)
                    .putString(cacheKey(entry) + "_u", r.url)
                    .apply();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ 探测

    /** 同步探测，需在后台线程调用 */
    public static Result probe(StoreModel.AppEntry entry) {
        if (entry == null) {
            return null;
        }
        String url = "";
        // 1) 官方接口 / 官方页面里的直链，json 模式可同时拿到版本号
        if (entry.hasResolver()) {
            LinkResolver.Result r = LinkResolver.resolveDetailed(entry);
            if (r != null) {
                url = r.url == null ? "" : r.url;
                if (!Utils.isEmpty(r.version)) {
                    String v = clean(r.version);
                    if (!Utils.isEmpty(v)) {
                        return new Result(v, "官方接口", url);
                    }
                }
            }
            // 2) 官方页面 / 页面引用的 JS 正文里找版本表述
            String v = probePageVersion(entry.resolveUrl);
            if (!Utils.isEmpty(v)) {
                return new Result(v, "官方页面", url);
            }
        }
        // 3) 直链文件名里的版本
        String fromFile = versionFromUrl(!Utils.isEmpty(url) ? url : entry.url);
        if (!Utils.isEmpty(fromFile)) {
            return new Result(fromFile, "官方直链", url);
        }
        return new Result("", "", url);
    }

    /** 带缓存的探测，命中缓存直接回调，不访问网络 */
    public static void probeAsync(final Context context, final StoreModel.AppEntry entry,
                                  final Callback callback) {
        if (entry == null) {
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        Result cached = cached(context, entry);
        if (cached != null) {
            if (callback != null) {
                callback.onResult(cached);
            }
            return;
        }
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.execute(() -> {
            final Result r = probe(entry);
            if (r != null && r.isOk()) {
                save(context, entry, r);
            }
            main.post(() -> {
                if (callback != null) {
                    callback.onResult(r);
                }
            });
            pool.shutdown();
        });
    }

    public interface Callback {
        void onResult(Result result);
    }

    // ------------------------------------------------------------ 页面解析

    private static String probePageVersion(String pageUrl) {
        if (Utils.isEmpty(pageUrl)) {
            return null;
        }
        Page page = fetch(pageUrl.trim());
        if (page == null || Utils.isEmpty(page.body)) {
            return null;
        }
        String hit = findVersion(page.body);
        if (hit != null) {
            Log.i(TAG, "页面版本: " + hit + " <- " + pageUrl);
            return hit;
        }
        // 页面正文没有，继续看它引用的脚本（很多官网版本号是 JS 渲染的）
        int used = 0;
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = SCRIPT_SRC.matcher(page.body);
        while (m.find() && used < MAX_SCRIPT) {
            String src = m.group(1) != null ? m.group(1)
                    : (m.group(2) != null ? m.group(2) : m.group(3));
            if (Utils.isEmpty(src)) {
                continue;
            }
            String abs = absolutize(src.trim().replace("\\/", "/"), page.url);
            if (abs == null || !seen.add(abs)) {
                continue;
            }
            used++;
            Page js = fetch(abs);
            if (js == null || Utils.isEmpty(js.body)) {
                continue;
            }
            String v = findVersion(js.body);
            if (v != null) {
                Log.i(TAG, "脚本版本: " + v + " <- " + abs);
                return v;
            }
        }
        return null;
    }

    /** 在文本里按可信度依次匹配版本号 */
    private static String findVersion(String text) {
        String body = text.replace("\\/", "/").replace("&nbsp;", " ");
        for (Pattern p : VERSION_PATTERNS) {
            Matcher m = p.matcher(body);
            String best = null;
            int guard = 0;
            while (m.find() && guard++ < 200) {
                String v = clean(m.group(1));
                if (!isPlausible(v)) {
                    continue;
                }
                // 取最高版本，避免命中页面里示例文本的低版本
                if (best == null || compareVersion(v, best) > 0) {
                    best = v;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return null;
    }

    static String versionFromUrl(String url) {
        if (Utils.isEmpty(url)) {
            return null;
        }
        String name = url;
        int cut = name.indexOf('?');
        if (cut > 0) {
            name = name.substring(0, cut);
        }
        cut = name.lastIndexOf('/');
        if (cut >= 0 && cut + 1 < name.length()) {
            name = name.substring(cut + 1);
        }
        Matcher m = FILE_VERSION.matcher(name);
        String best = null;
        while (m.find()) {
            String v = clean(m.group(1));
            if (!isPlausible(v)) {
                continue;
            }
            if (best == null || compareVersion(v, best) > 0) {
                best = v;
            }
        }
        return best;
    }

    /** 规范化：去掉前导 v、多余空格与尾点 */
    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        String v = s.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        // 兼容「百度网盘Android版v13.39.2」这类带中文前缀的版本表述：提取首个版本号
        if (v.matches(".*[^0-9.vV ].*")) {
            java.util.regex.Matcher vm = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+){1,3})").matcher(v);
            if (vm.find()) {
                v = vm.group(1);
            }
        }
        while (v.endsWith(".")) {
            v = v.substring(0, v.length() - 1);
        }
        return v.trim();
    }

    /** 合理性校验：排除年份、IP、超大版本号这类噪声 */
    private static boolean isPlausible(String v) {
        if (Utils.isEmpty(v)) {
            return false;
        }
        String[] parts = v.split("\\.");
        if (parts.length < 2) {
            return false;
        }
        try {
            int major = Integer.parseInt(parts[0]);
            if (major > 999) {
                return false;
            }
            for (String p : parts) {
                if (Integer.parseInt(p) > 999) {
                    return false;
                }
            }
        } catch (NumberFormatException e) {
            return false;
        }
        if (v.startsWith("192.168") || v.startsWith("127.0") || v.startsWith("10.")) {
            return false;
        }
        return true;
    }

    /** 版本号比较，返回 >0 表示 a 更新 */
    private static int compareVersion(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length ? parseInt(x[i]) : 0;
            int yi = i < y.length ? parseInt(y[i]) : 0;
            if (xi != yi) {
                return xi - yi;
            }
        }
        return 0;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------ 网络

    private static final class Page {
        String body;
        String url;
    }

    private static Page fetch(String url) {
        HttpURLConnection conn = null;
        InputStream is = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "text/html,application/javascript,*/*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            conn.connect();
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            is = conn.getInputStream();
            String enc = conn.getContentEncoding();
            if (enc != null && enc.toLowerCase().contains("gzip")) {
                is = new GZIPInputStream(is);
            }
            Page p = new Page();
            p.body = readLimited(is);
            p.url = conn.getURL() == null ? url : conn.getURL().toString();
            return p;
        } catch (Exception e) {
            return null;
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (Exception ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readLimited(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            int allow = Math.min(n, MAX_BODY_BYTES - total);
            if (allow > 0) {
                out.write(buf, 0, allow);
                total += allow;
            }
            if (total >= MAX_BODY_BYTES) {
                break;
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String absolutize(String candidate, String base) {
        if (Utils.isEmpty(candidate)) {
            return null;
        }
        String c = candidate.trim();
        if (c.startsWith("data:") || c.startsWith("javascript:") || c.startsWith("#")) {
            return null;
        }
        if (c.startsWith("//")) {
            c = "https:" + c;
        }
        String lower = c.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return c;
        }
        try {
            return new URL(new URL(base), c).toString();
        } catch (Exception e) {
            return null;
        }
    }
}
