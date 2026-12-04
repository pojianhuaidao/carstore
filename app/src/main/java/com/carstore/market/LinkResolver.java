package com.carstore.market;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 下载地址动态解析器：让商店每次下载都去官方渠道实时取最新 APK 直链，而不是写死地址。
 *
 * 两种解析模式，由清单字段 resolveType 指定：
 * 1) html 模式：GET 官方页面 HTML，用正则（resolveRegex，可留空用内置规则）找 .apk 链接；
 *    若页面本身找不到，则解析页面内的 &lt;script src&gt; 抓取 JS，再到 JS 里找 .apk
 *    （脚本最多 12 个、单文件最多 3MB）。
 * 2) json 模式：GET 官方接口，按 resolvePath 这类键路径（如 data.url）取直链，
 *    并可同时按 resolveVersionPath（如 data.version）取版本号。
 *
 * 其它约定：自动处理 gzip 响应、HTML/JS 内的反斜杠转义（\/ → /）、相对路径补全、
 * 10 秒超时、移动端 UA。所有方法均为同步阻塞方法，必须在后台线程调用；
 * 解析失败一律返回 null，由调用方决定回退策略。
 */
public final class LinkResolver {

    private static final String TAG = "LinkResolver";

    /** 连接 / 读取超时（毫秒） */
    private static final int TIMEOUT_MS = 10000;
    /** html 模式最多解析的脚本文件数量 */
    private static final int MAX_SCRIPT_COUNT = 12;
    /** 单个页面 / 脚本的最大读取字节数（3MB） */
    private static final int MAX_BODY_BYTES = 3 * 1024 * 1024;

    /** 移动端 UA，部分官网按 UA 返回不同的下载链接 */
    private static final String UA = "Mozilla/5.0 (Linux; Android 12; Car) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    /** 默认 apk 链接正则：匹配页面/脚本中的绝对地址 */
    private static final String DEFAULT_APK_REGEX =
            "(?i)https?://[^\\s\"'<>()\\[\\]{},;\\\\]+?\\.apk(?:\\?[^\\s\"'<>()\\[\\]{},;\\\\]*)?";

    /** 页面里以引号包裹的相对路径 apk 链接 */
    private static final String RELATIVE_APK_REGEX =
            "(?i)[\"']([^\"']{1,300}?\\.apk(?:\\?[^\"']*)?)[\"']";

    /** 页面内的 script 标签 */
    private static final Pattern SCRIPT_SRC = Pattern.compile(
            "(?is)<script[^>]*?\\bsrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");

    private static final Pattern CHARSET_PATTERN =
            Pattern.compile("(?i)charset\\s*=\\s*[\"']?([a-z0-9_\\-]+)");

    private static final String DEFAULT_JSON_PATH = "data.url";

    private LinkResolver() {
    }

    /** 解析结果：直链 + 可选版本号 */
    public static final class Result {
        public final String url;
        public final String version;

        public Result(String url, String version) {
            this.url = url;
            this.version = version;
        }

        public boolean isOk() {
            return !Utils.isEmpty(url);
        }
    }

    /**
     * 解析官方最新 APK 直链，同步方法，需在后台线程调用。
     *
     * @param entry 清单条目（需配置 resolveUrl）
     * @return 直链；解析失败返回 null
     */
    public static String resolve(StoreModel.AppEntry entry) {
        Result result = resolveDetailed(entry);
        return result == null ? null : result.url;
    }

    /**
     * 解析官方最新 APK 直链，并尽可能取回版本号，同步方法，需在后台线程调用。
     *
     * @param entry 清单条目（需配置 resolveUrl）
     * @return 解析结果；解析失败返回 null
     */
    public static Result resolveDetailed(StoreModel.AppEntry entry) {
        if (entry == null || Utils.isEmpty(entry.resolveUrl)) {
            return null;
        }
        String mode = modeOf(entry);
        try {
            if ("json".equals(mode)) {
                return resolveJson(entry);
            }
            return resolveHtml(entry);
        } catch (Exception e) {
            Log.w(TAG, "解析异常(" + mode + "): " + entry.resolveUrl, e);
            return null;
        }
    }

    /** 判定解析模式：显式 resolveType 优先，否则按 URL 特征推断 */
    private static String modeOf(StoreModel.AppEntry entry) {
        String type = entry.resolveType == null ? "" : entry.resolveType.trim().toLowerCase(Locale.ROOT);
        if ("json".equals(type) || "html".equals(type)) {
            return type;
        }
        String url = entry.resolveUrl == null ? "" : entry.resolveUrl.trim().toLowerCase(Locale.ROOT);
        int cut = url.indexOf('?');
        String path = cut > 0 ? url.substring(0, cut) : url;
        if (path.endsWith(".json") || path.contains("/api/") || path.contains("/api.")) {
            return "json";
        }
        return "html";
    }

    // ---------------------------------------------------------------- html 模式

    private static Result resolveHtml(StoreModel.AppEntry entry) throws Exception {
        String base = entry.resolveUrl.trim();
        Page page = fetch(base, entry.referer);
        if (page == null) {
            Log.w(TAG, "官方页面获取失败: " + base);
            return null;
        }
        String hit = findApkInText(page.body, entry.resolveRegex, page.url);
        if (hit != null) {
            Log.i(TAG, "页面直链: " + hit);
            return new Result(hit, null);
        }

        List<String> scripts = scriptSrcs(page.body, page.url);
        Set<String> seen = new HashSet<>();
        int used = 0;
        for (String src : scripts) {
            if (used >= MAX_SCRIPT_COUNT) {
                break;
            }
            if (!seen.add(src)) {
                continue;
            }
            used++;
            Page js = fetch(src, entry.referer);
            if (js == null || Utils.isEmpty(js.body)) {
                continue;
            }
            String found = findApkInText(js.body, entry.resolveRegex, js.url);
            if (found != null) {
                Log.i(TAG, "脚本直链(" + src + "): " + found);
                return new Result(found, null);
            }
        }
        Log.w(TAG, "页面未解析到直链: " + base + "，已检查脚本 " + used + " 个");
        return null;
    }

    /** 从 HTML / JS 文本里找 apk 链接 */
    private static String findApkInText(String text, String customRegex, String base) {
        if (Utils.isEmpty(text)) {
            return null;
        }
        String body = unescape(text);
        if (!Utils.isEmpty(customRegex)) {
            String hit = matchFirst(body, customRegex.trim(), base, false);
            if (hit != null) {
                return hit;
            }
        }
        String hit = matchFirst(body, DEFAULT_APK_REGEX, base, true);
        if (hit != null) {
            return hit;
        }
        return matchFirst(body, RELATIVE_APK_REGEX, base, true);
    }

    private static String matchFirst(String body, String regex, String base, boolean requireApk) {
        try {
            Matcher m = Pattern.compile(regex).matcher(body);
            while (m.find()) {
                String cand = (m.groupCount() >= 1 && !Utils.isEmpty(m.group(1))) ? m.group(1) : m.group();
                String abs = absolutize(cand, base);
                if (abs == null) {
                    continue;
                }
                if (requireApk && !looksLikeApk(abs)) {
                    continue;
                }
                return abs;
            }
        } catch (Exception e) {
            Log.w(TAG, "正则匹配失败: " + regex, e);
        }
        return null;
    }

    /** 提取页面内的 script src，并补全为绝对地址 */
    private static List<String> scriptSrcs(String html, String base) {
        List<String> list = new ArrayList<>();
        if (Utils.isEmpty(html)) {
            return list;
        }
        Matcher m = SCRIPT_SRC.matcher(html);
        while (m.find()) {
            String src = m.group(1) != null ? m.group(1)
                    : (m.group(2) != null ? m.group(2) : m.group(3));
            if (Utils.isEmpty(src)) {
                continue;
            }
            String s = src.trim().replace("\\/", "/");
            if (s.startsWith("data:") || s.startsWith("javascript:")
                    || s.startsWith("#") || s.startsWith("blob:")) {
                continue;
            }
            String abs = absolutize(s, base);
            if (abs != null) {
                list.add(abs);
            }
        }
        return list;
    }

    // ---------------------------------------------------------------- json 模式

    private static Result resolveJson(StoreModel.AppEntry entry) throws Exception {
        Page page = fetch(entry.resolveUrl.trim(), entry.referer);
        if (page == null || Utils.isEmpty(page.body)) {
            Log.w(TAG, "官方接口获取失败: " + entry.resolveUrl);
            return null;
        }
        JSONObject root = parseJsonObject(page.body);
        if (root == null) {
            Log.w(TAG, "官方接口返回内容不是 JSON: " + entry.resolveUrl);
            return null;
        }
        String path = Utils.isEmpty(entry.resolvePath) ? DEFAULT_JSON_PATH : entry.resolvePath.trim();
        String url = jsonPath(root, path);
        String version = null;
        if (!Utils.isEmpty(entry.resolveVersionPath)) {
            version = jsonPath(root, entry.resolveVersionPath.trim());
        }
        // 接口里存在多个下载资产时（例如同时提供 arm64 与其他架构），用 resolveRegex 精确锚定
        if (!Utils.isEmpty(entry.resolveRegex)) {
            try {
                String picked = deepFindByRegex(root,
                        Pattern.compile(entry.resolveRegex.trim(), Pattern.CASE_INSENSITIVE), 0);
                if (!Utils.isEmpty(picked)) {
                    url = picked;
                    Log.i(TAG, "按 resolveRegex 命中资产: " + picked);
                }
            } catch (Exception ignored) {
            }
        }
        if (Utils.isEmpty(url)) {
            url = deepFindApk(root, 0);
        }
        if (Utils.isEmpty(url)) {
            Log.w(TAG, "官方接口未取到直链，取值路径: " + path);
            return null;
        }
        String abs = absolutize(unescape(url.trim()), page.url);
        if (abs == null) {
            Log.w(TAG, "官方接口直链无法补全: " + url);
            return null;
        }
        Log.i(TAG, "接口直链: " + abs + (version == null ? "" : "，版本 " + version));
        return new Result(abs, version);
    }

    /** 兼容 JSONP / 数组根 / 前后杂质，取出 JSON 对象 */
    private static JSONObject parseJsonObject(String raw) {
        if (raw == null) {
            return null;
        }
        String body = raw.trim();
        try {
            if (body.startsWith("[")) {
                JSONArray arr = new JSONArray(body);
                return arr.length() == 0 ? null : arr.optJSONObject(0);
            }
            int left = body.indexOf('{');
            int right = body.lastIndexOf('}');
            if (left < 0 || right <= left) {
                return null;
            }
            return new JSONObject(body.substring(left, right + 1));
        } catch (Exception e) {
            Log.w(TAG, "JSON 解析失败", e);
            return null;
        }
    }

    /**
     * 按键路径取值，路径用点号分段，每段可带数组下标，例如：
     * data.url / data.list[0].url / result.data[0].downloadUrl
     */
    private static String jsonPath(JSONObject root, String path) {
        if (root == null || Utils.isEmpty(path)) {
            return null;
        }
        Object cur = root;
        for (String rawSeg : path.split("\\.")) {
            String seg = rawSeg.trim();
            if (seg.isEmpty()) {
                continue;
            }
            String field = seg;
            int index = -1;
            int bracket = seg.indexOf('[');
            if (bracket >= 0) {
                field = seg.substring(0, bracket).trim();
                int end = seg.indexOf(']', bracket);
                String num = end > bracket ? seg.substring(bracket + 1, end).trim() : "";
                try {
                    index = num.isEmpty() ? 0 : Integer.parseInt(num);
                } catch (NumberFormatException e) {
                    index = 0;
                }
            }
            if (!field.isEmpty()) {
                if (!(cur instanceof JSONObject)) {
                    return null;
                }
                cur = ((JSONObject) cur).opt(field);
            }
            if (index >= 0) {
                if (!(cur instanceof JSONArray)) {
                    return null;
                }
                cur = ((JSONArray) cur).opt(index);
            } else if (cur instanceof JSONArray) {
                JSONArray arr = (JSONArray) cur;
                cur = arr.length() == 0 ? null : arr.opt(0);
            }
            if (cur == null || cur == JSONObject.NULL) {
                return null;
            }
        }
        if (cur instanceof JSONObject || cur instanceof JSONArray) {
            return null;
        }
        String value = String.valueOf(cur).trim();
        return value.isEmpty() ? null : value;
    }

    /** 配置的取值路径失效时，在 JSON 里深搜第一个 apk 直链兜底 */
    private static String deepFindApk(Object node, int depth) {
        if (node == null || depth > 6) {
            return null;
        }
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String key = it.next();
                String hit = deepFindApk(obj.opt(key), depth + 1);
                if (hit != null) {
                    return hit;
                }
            }
            return null;
        }
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                String hit = deepFindApk(arr.opt(i), depth + 1);
                if (hit != null) {
                    return hit;
                }
            }
            return null;
        }
        if (node instanceof String) {
            String s = ((String) node).trim();
            if (looksLikeApk(unescape(s))) {
                return s;
            }
        }
        return null;
    }

    /** 深度遍历 JSON，返回第一个“匹配正则的 APK 直链”，优先完整 URL，其次相对路径 */
    private static String deepFindByRegex(Object node, Pattern pattern, int depth) {
        String hit = scanRegex(node, pattern, depth, true);
        return hit != null ? hit : scanRegex(node, pattern, depth, false);
    }

    /** 按需只接受 http(s) 开头的结果，避免误取资产文件名这类裸字符串 */
    private static String scanRegex(Object node, Pattern pattern, int depth, boolean absoluteOnly) {
        if (node == null || depth > 6) {
            return null;
        }
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String hit = scanRegex(obj.opt(it.next()), pattern, depth + 1, absoluteOnly);
                if (hit != null) {
                    return hit;
                }
            }
            return null;
        }
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                String hit = scanRegex(arr.opt(i), pattern, depth + 1, absoluteOnly);
                if (hit != null) {
                    return hit;
                }
            }
            return null;
        }
        if (node instanceof String) {
            String s = ((String) node).trim();
            String plain = unescape(s);
            if (!looksLikeApk(plain)) {
                return null;
            }
            if (absoluteOnly && !plain.toLowerCase(Locale.US).startsWith("http")) {
                return null;
            }
            if (pattern.matcher(plain).find()) {
                return s;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 网络与字符串工具
    /** 页面/接口抓取结果 */
    private static final class Page {
        String body;
        String url;
    }

    /** GET 一个地址，自动处理 gzip、超时、UA、重定向、字符集；失败返回 null */
    private static Page fetch(String url) {
        return fetch(url, null);
    }

    /** 带 Referer 的 GET：部分官方接口会校验来源页，缺失来源会直接 403 */
    private static Page fetch(String url, String referer) {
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
            conn.setRequestProperty("Accept", "text/html,application/json,application/xhtml+xml,*/*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            String ref = referer == null ? "" : referer.trim();
            if (Utils.isEmpty(ref)) {
                try {
                    URL u = new URL(url);
                    ref = u.getProtocol() + "://" + u.getHost() + "/";
                } catch (Exception ignored) {
                }
            }
            if (!Utils.isEmpty(ref)) {
                conn.setRequestProperty("Referer", ref);
            }
            conn.connect();

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                Log.w(TAG, "HTTP " + code + " -> " + url);
                return null;
            }
            is = conn.getInputStream();
            String encoding = conn.getContentEncoding();
            if (encoding != null && encoding.toLowerCase(Locale.ROOT).contains("gzip")) {
                is = new GZIPInputStream(is);
            }
            Page page = new Page();
            page.body = readLimited(is, MAX_BODY_BYTES, charsetOf(conn.getContentType()));
            page.url = conn.getURL() == null ? url : conn.getURL().toString();
            return page;
        } catch (Exception e) {
            Log.w(TAG, "请求失败: " + url + "，" + e.getClass().getSimpleName());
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

    /** 限量读取，超过 max 字节直接截断，避免大文件撑爆内存 */
    private static String readLimited(InputStream is, int max, Charset charset) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            int allow = Math.min(n, max - total);
            if (allow > 0) {
                out.write(buf, 0, allow);
                total += allow;
            }
            if (total >= max) {
                break;
            }
        }
        return new String(out.toByteArray(), charset);
    }

    private static Charset charsetOf(String contentType) {
        if (contentType != null) {
            Matcher m = CHARSET_PATTERN.matcher(contentType);
            if (m.find()) {
                try {
                    return Charset.forName(m.group(1));
                } catch (Exception ignored) {
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    /** 处理 HTML / JS 里的转义写法，如 \\/ 、\\u002F 、&amp; */
    private static String unescape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\/", "/")
                .replace("\\u002F", "/")
                .replace("\\u002f", "/")
                .replace("\\u0026", "&")
                .replace("&amp;", "&");
    }

    /** 相对路径 / 协议相对路径补全为绝对地址 */
    private static String absolutize(String candidate, String base) {
        if (candidate == null) {
            return null;
        }
        String c = candidate.trim();
        if (c.isEmpty()) {
            return null;
        }
        c = c.replace("\r", "").replace("\n", "");
        if (c.startsWith("//")) {
            String scheme = (base != null && base.toLowerCase(Locale.ROOT).startsWith("http://"))
                    ? "http:" : "https:";
            c = scheme + c;
        }
        String lower = c.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return c;
        }
        if (Utils.isEmpty(base)) {
            return null;
        }
        try {
            return new URL(new URL(base), c).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean looksLikeApk(String url) {
        if (url == null) {
            return false;
        }
        String u = url.toLowerCase(Locale.ROOT);
        int cut = u.indexOf('?');
        if (cut > 0) {
            u = u.substring(0, cut);
        }
        cut = u.indexOf('#');
        if (cut > 0) {
            u = u.substring(0, cut);
        }
        return u.endsWith(".apk");
    }
}
