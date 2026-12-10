package com.carstore.market;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.Inflater;

/**
 * 直接从官方 APK 安装包里读版本号，不需要下载整个安装包。
 *
 * 有些厂商（例如酷我音乐车载公版）的下载接口只返回一个固定文件名的直链，
 * 文件名和接口里都没有版本号，但官方安装包内的 versionName 就是最新版本。
 * 这里用 HTTP Range 分段读取：先取 zip 尾部的中央目录，定位 AndroidManifest.xml
 * 的偏移与压缩大小，再只取这一段做 inflate，最后解析二进制清单取出
 * versionName / versionCode，几十 MB 的包通常只需几百 KB 流量。
 */
final class ApkVersionProbe {

    private static final String TAG = "ApkVersionProbe";
    private static final String UA = "Mozilla/5.0 (Linux; Android 12; Car) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private static final int TAIL_WINDOW = 512 * 1024;
    private static final int MAX_CD_BYTES = 4 * 1024 * 1024;
    private static final int MAX_MANIFEST_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LOCAL_HEADER = 2048;
    private static final int TIMEOUT_MS = 12000;

    private static final int EOCD_SIG = 0x06054b50;
    private static final int CD_SIG = 0x02014b50;
    private static final int LFH_SIG = 0x04034b50;

    private ApkVersionProbe() {
    }

    /** 探测失败返回 null；成功返回「官方安装包」来源的结果 */
    static VersionProbe.Result probe(String apkUrl) {
        if (Utils.isEmpty(apkUrl)) {
            android.util.Log.w(TAG, "empty url");
            return null;
        }
        try {
            long total = contentLength(apkUrl);
            if (total <= 0) {
                android.util.Log.w(TAG, "no length: " + apkUrl);
                return null;
            }
            long tailFrom = Math.max(0, total - TAIL_WINDOW);
            Segment tail = rangeGet(apkUrl, tailFrom, total - 1);
            if (tail == null) {
                android.util.Log.w(TAG, "no range support: " + apkUrl);
                return null;
            }
            int[] eocd = findEocd(tail.data);
            if (eocd == null) {
                android.util.Log.w(TAG, "no eocd: " + apkUrl);
                return null;
            }
            int cdSize = eocd[0];
            long cdStart = eocd[1] & 0xffffffffL;
            if (cdSize <= 0 || cdSize > MAX_CD_BYTES) {
                android.util.Log.w(TAG, "bad cd size: " + cdSize);
                return null;
            }
            byte[] cd;
            if (cdStart >= tailFrom) {
                int rel = (int) (cdStart - tailFrom);
                if (rel + cdSize > tail.data.length) {
                    android.util.Log.w(TAG, "cd truncated: " + apkUrl);
                    return null;
                }
                cd = new byte[cdSize];
                System.arraycopy(tail.data, rel, cd, 0, cdSize);
            } else {
                Segment s2 = rangeGet(apkUrl, cdStart, cdStart + cdSize - 1);
                if (s2 == null) {
                    return null;
                }
                cd = s2.data;
            }
            int[] entry = findManifestEntry(cd);
            if (entry == null) {
                android.util.Log.w(TAG, "no manifest entry: " + apkUrl);
                return null;
            }
            int method = entry[0];
            int csize = entry[1];
            long lho = entry[2] & 0xffffffffL;
            if (lho <= 0) {
                return null;
            }
            Segment head = rangeGet(apkUrl, lho, lho + 30 + MAX_LOCAL_HEADER - 1);
            if (head == null || head.data.length < 30 || le32(head.data, 0) != LFH_SIG) {
                android.util.Log.w(TAG, "bad local header: " + apkUrl);
                return null;
            }
            int fnLen = le16(head.data, 26);
            int exLen = le16(head.data, 28);
            int localCsize = (int) le32(head.data, 18);
            if (csize <= 0 || csize > MAX_MANIFEST_BYTES) {
                csize = localCsize;
            }
            long dataFrom = lho + 30 + fnLen + exLen;
            if (csize > 0 && csize <= MAX_MANIFEST_BYTES) {
                Segment body = rangeGet(apkUrl, dataFrom, dataFrom + csize - 1);
                if (body != null && body.data.length >= csize) {
                    VersionProbe.Result r = build(inflate(body.data, csize, method), apkUrl);
                    if (r != null) {
                        return r;
                    }
                }
            }
            // 清单条目的压缩大小缺失（zip64 / data descriptor）时，读一段数据宽松解压再试
            Segment guess = rangeGet(apkUrl, dataFrom, dataFrom + 256 * 1024 - 1);
            if (guess != null) {
                VersionProbe.Result r = build(inflateLoose(guess.data), apkUrl);
                if (r != null) {
                    return r;
                }
            }
            android.util.Log.w(TAG, "no version resolved: " + apkUrl);
            return null;
        } catch (Exception e) {
            android.util.Log.w(TAG, "probe error: " + apkUrl + " " + e);
            return null;
        }
    }

    private static VersionProbe.Result build(byte[] axml, String apkUrl) {
        if (axml == null || axml.length == 0) {
            return null;
        }
        String[] parsed = parseManifest(axml);
        if (parsed == null || Utils.isEmpty(parsed[0])) {
            return null;
        }
        android.util.Log.i(TAG, "apk version " + parsed[0] + " <- " + apkUrl);
        return new VersionProbe.Result(parsed[0], "官方安装包", apkUrl);
    }

    /** 不知道压缩长度时：把可读到的数据尽量解出来，清单头部足以解析版本 */
    private static byte[] inflateLoose(byte[] src) {
        Inflater inf = new Inflater(true);
        try {
            inf.setInput(src, 0, src.length);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[8192];
            for (int i = 0; i < 64; i++) {
                int n;
                try {
                    n = inf.inflate(buf);
                } catch (java.util.zip.DataFormatException e) {
                    break;
                }
                if (n <= 0) {
                    break;
                }
                bos.write(buf, 0, n);
                if (bos.size() > MAX_MANIFEST_BYTES) {
                    break;
                }
            }
            return bos.toByteArray();
        } finally {
            inf.end();
        }
    }

    // ------------------------------------------------------------ 网络

    private static long contentLength(String url) {
        try {
            HttpURLConnection c = open(url);
            try {
                c.setRequestMethod("HEAD");
                if (c.getResponseCode() == 200) {
                    String len = c.getHeaderField("Content-Length");
                    if (len != null) {
                        return Long.parseLong(len.trim());
                    }
                }
            } finally {
                c.disconnect();
            }
        } catch (Exception ignored) {
        }
        try {
            HttpURLConnection c = open(url);
            try {
                c.setRequestProperty("Range", "bytes=0-0");
                int code = c.getResponseCode();
                if (code == 206) {
                    return parseTotal(c.getHeaderField("Content-Range"));
                }
                if (code == 200) {
                    String len = c.getHeaderField("Content-Length");
                    if (len != null) {
                        return Long.parseLong(len.trim());
                    }
                }
                return -1;
            } finally {
                c.disconnect();
            }
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static long parseTotal(String contentRange) {
        if (contentRange == null) {
            return -1;
        }
        int slash = contentRange.lastIndexOf('/');
        if (slash < 0) {
            return -1;
        }
        try {
            return Long.parseLong(contentRange.substring(slash + 1).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private static final class Segment {
        byte[] data;
    }

    private static Segment rangeGet(String url, long from, long to) {
        HttpURLConnection c = null;
        try {
            c = open(url);
            c.setRequestProperty("Range", "bytes=" + from + "-" + to);
            if (c.getResponseCode() != 206) {
                // 服务器忽略 Range 会返回 200 全量包，直接放弃，避免几十 MB 流量
                return null;
            }
            Segment s = new Segment();
            s.data = readAll(c.getInputStream(), (int) Math.min(Integer.MAX_VALUE, to - from + 1));
            return s.data.length == 0 ? null : s;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }

    private static byte[] readAll(InputStream in, int expect) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(expect > 0 ? Math.min(expect, 1 << 20) : 8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    // ------------------------------------------------------------ zip

    private static int[] findEocd(byte[] tail) {
        for (int i = tail.length - 22; i >= 0; i--) {
            if (le32(tail, i) == EOCD_SIG) {
                return new int[]{(int) le32(tail, i + 12), (int) le32(tail, i + 16)};
            }
        }
        return null;
    }

    /** 返回 {压缩方式, 压缩大小, 本地头偏移} */
    private static int[] findManifestEntry(byte[] cd) {
        int[] walked = walkCd(cd);
        if (walked != null) {
            return walked;
        }
        // 中央目录里带 zip64 扩展字段时逐条遍历容易错位，改用文件名反查条目记录
        byte[] needle = "AndroidManifest.xml".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (int i = cd.length - needle.length; i >= 46; i--) {
            boolean hit = true;
            for (int k = 0; k < needle.length; k++) {
                if (cd[i - 46 + 46 + k] != needle[k]) {
                    hit = false;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            int rec = i - 46;
            if (le32(cd, rec) != CD_SIG) {
                continue;
            }
            int method = le16(cd, rec + 10);
            int csize = (int) le32(cd, rec + 20);
            int lho = (int) le32(cd, rec + 42);
            if (lho > 0) {
                return new int[]{method, csize, lho};
            }
        }
        return null;
    }

    private static int[] walkCd(byte[] cd) {
        int p = 0;
        while (p + 46 <= cd.length && le32(cd, p) == CD_SIG) {
            int method = le16(cd, p + 10);
            int csize = (int) le32(cd, p + 20);
            int fnLen = le16(cd, p + 28);
            int exLen = le16(cd, p + 30);
            int cmLen = le16(cd, p + 32);
            int lho = (int) le32(cd, p + 42);
            if (p + 46 + fnLen > cd.length) {
                return null;
            }
            String name = new String(cd, p + 46, fnLen, java.nio.charset.StandardCharsets.UTF_8);
            if ("AndroidManifest.xml".equals(name)) {
                if (csize <= 0 || lho <= 0) {
                    return null;
                }
                return new int[]{method, csize, lho};
            }
            p += 46 + fnLen + exLen + cmLen;
        }
        return null;
    }

    private static byte[] inflate(byte[] src, int len, int method) {
        if (method == 0) {
            byte[] out = new byte[len];
            System.arraycopy(src, 0, out, 0, len);
            return out;
        }
        if (method != 8) {
            return null;
        }
        Inflater inf = new Inflater(true);
        try {
            inf.setInput(src, 0, len);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
            byte[] buf = new byte[8192];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n <= 0) {
                    break;
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            inf.end();
        }
    }
    // ------------------------------------------------------------ 二进制清单

    /** 返回 {versionName, versionCode} */
    private static String[] parseManifest(byte[] x) {
        if (x.length < 32) {
            return null;
        }
        String[] strings = null;
        int[] resIds = null;
        int p = 8;
        while (p + 8 <= x.length) {
            int type = le16(x, p);
            int hsize = le16(x, p + 2);
            int size = (int) le32(x, p + 4);
            if (size <= 0 || p + size > x.length) {
                break;
            }
            if (type == 0x0001) {
                strings = readStringPool(x, p, hsize);
            } else if (type == 0x0180) {
                int count = (size - hsize) / 4;
                resIds = new int[Math.max(count, 0)];
                for (int i = 0; i < count; i++) {
                    resIds[i] = (int) le32(x, p + hsize + i * 4);
                }
            } else if (type == 0x0102) {
                int nameIdx = (int) le32(x, p + 20);
                String tag = (strings != null && nameIdx >= 0 && nameIdx < strings.length)
                        ? strings[nameIdx] : "";
                if ("manifest".equals(tag)) {
                    return readManifestAttrs(x, p, hsize, strings, resIds);
                }
            }
            p += size;
        }
        return null;
    }

    private static String[] readManifestAttrs(byte[] x, int p, int hsize, String[] strings, int[] resIds) {
        int attrStart = le16(x, p + 24);
        int attrSize = le16(x, p + 26);
        int attrCount = le16(x, p + 28);
        if (attrSize <= 0) {
            return null;
        }
        String versionName = "";
        String versionCode = "";
        String pkg = "";
        int base = p + hsize + attrStart;
        for (int i = 0; i < attrCount; i++) {
            int off = base + i * attrSize;
            if (off + 20 > x.length) {
                break;
            }
            int nameIdx = (int) le32(x, off + 4);
            int dataType = x[off + 15] & 0xff;
            int data = (int) le32(x, off + 16);
            int rid = (resIds != null && nameIdx >= 0 && nameIdx < resIds.length) ? resIds[nameIdx] : 0;
            String name = (strings != null && nameIdx >= 0 && nameIdx < strings.length) ? strings[nameIdx] : "";
            if (rid == 0x0101021c || "versionName".equals(name)) {
                versionName = dataType == 0x03 ? poolString(strings, data) : String.valueOf(data);
            } else if (rid == 0x0101021b || "versionCode".equals(name)) {
                versionCode = String.valueOf(data);
            } else if (rid == 0 && "package".equals(name)) {
                pkg = dataType == 0x03 ? poolString(strings, data) : "";
            }
        }
        if (Utils.isEmpty(versionName) && Utils.isEmpty(versionCode)) {
            return null;
        }
        return new String[]{versionName, versionCode, pkg};
    }

    private static String poolString(String[] strings, int idx) {
        if (strings == null || idx < 0 || idx >= strings.length) {
            return "";
        }
        return strings[idx];
    }

    private static String[] readStringPool(byte[] x, int p, int hsize) {
        int count = (int) le32(x, p + 8);
        int flags = (int) le32(x, p + 16);
        int stringsStart = (int) le32(x, p + 20);
        if (count <= 0 || count > 100000) {
            return null;
        }
        int offsPos = p + hsize;
        if (offsPos + count * 4 > x.length) {
            return null;
        }
        boolean utf8 = (flags & (1 << 8)) != 0;
        int base = p + stringsStart;
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            int q = base + (int) le32(x, offsPos + i * 4);
            try {
                if (utf8) {
                    int n = x[q] & 0xff;
                    q += (n & 0x80) == 0 ? 1 : 2;
                    int len = x[q] & 0xff;
                    q += 1;
                    if ((len & 0x80) != 0) {
                        len = ((len & 0x7f) << 8) | (x[q] & 0xff);
                        q += 1;
                    }
                    out[i] = new String(x, q, len, java.nio.charset.StandardCharsets.UTF_8);
                } else {
                    int len = le16(x, q);
                    q += 2;
                    if ((len & 0x8000) != 0) {
                        len = ((len & 0x7fff) << 16) | le16(x, q);
                        q += 2;
                    }
                    out[i] = new String(x, q, len * 2, java.nio.charset.StandardCharsets.UTF_16LE);
                }
            } catch (Exception e) {
                out[i] = "";
            }
        }
        return out;
    }

    // ------------------------------------------------------------ 小工具

    private static int le16(byte[] b, int off) {
        if (off < 0 || off + 2 > b.length) {
            return 0;
        }
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    private static long le32(byte[] b, int off) {
        if (off < 0 || off + 4 > b.length) {
            return 0;
        }
        return (b[off] & 0xffL) | ((b[off + 1] & 0xffL) << 8)
                | ((b[off + 2] & 0xffL) << 16) | ((b[off + 3] & 0xffL) << 24);
    }
}