package com.carstore.market;

import android.content.Context;
import android.util.TypedValue;

/** 尺寸与通用工具 */
public final class Utils {

    private Utils() {
    }

    public static int dp(Context ctx, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                ctx.getResources().getDisplayMetrics()));
    }

    public static float density(Context ctx) {
        return ctx.getResources().getDisplayMetrics().density;
    }

    public static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static String safe(String s) {
        return s == null ? "" : s;
    }

    /**
     * 版本号规范化：去掉前导 v、空格，并过滤「最新」「待更新」这类中文占位文案。
     * 返回空串表示该字段不是可展示的版本号。
     */
    public static String cleanVersion(String v) {
        if (isEmpty(v)) {
            return "";
        }
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        if (s.isEmpty()) {
            return "";
        }
        // GitHub tag 常带构建前缀（build-70-0.3.15、1.9.2-build44），抽出其中最后一段纯版本号
        if (!s.matches("[0-9][0-9.]*")) {
            java.util.regex.Matcher mat = java.util.regex.Pattern
                    .compile("(\\d+(?:\\.\\d+){1,3})").matcher(s);
            String last = null;
            while (mat.find()) {
                last = mat.group(1);
            }
            if (last != null) {
                return last;
            }
        }
        boolean hasDigit = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
                continue;
            }
            if (c == '.' || c == '-' || c == '_' || c == '+'
                    || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                continue;
            }
            return "";
        }
        return hasDigit ? s : "";
    }

    /** 版本号比较：a > b 返回 1，相等 0，a < b 返回 -1；任一侧无法解析时返回 0 */
    public static int compareVersion(String a, String b) {
        String x = cleanVersion(a);
        String y = cleanVersion(b);
        if (x.isEmpty() || y.isEmpty()) {
            return 0;
        }
        String[] xs = x.split("[.\\-_+]");
        String[] ys = y.split("[.\\-_+]");
        int n = Math.max(xs.length, ys.length);
        for (int i = 0; i < n; i++) {
            long xi = i < xs.length ? digitsOf(xs[i]) : 0L;
            long yi = i < ys.length ? digitsOf(ys[i]) : 0L;
            if (xi != yi) {
                return xi > yi ? 1 : -1;
            }
        }
        return 0;
    }

    private static long digitsOf(String s) {
        long v = 0L;
        boolean any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                break;
            }
            v = v * 10L + (c - '0');
            any = true;
        }
        return any ? v : 0L;
    }

    /** 清单里的版本号展示值：优先真实 versionName，其次 version，统一带 v 前缀 */
    public static String displayVersion(StoreModel.AppEntry entry) {
        if (entry == null) {
            return "";
        }
        String v = cleanVersion(entry.versionName);
        if (v.isEmpty()) {
            v = cleanVersion(entry.version);
        }
        return v.isEmpty() ? "" : "v" + v;
    }

    /** 字节数转可读体积，用于服务器未返回长度时展示下载进度 */
    public static String fileSize(long bytes) {
        if (bytes <= 0) {
            return "0 KB";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(java.util.Locale.CHINA, "%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(java.util.Locale.CHINA, "%.1f MB", mb);
        }
        return String.format(java.util.Locale.CHINA, "%.2f GB", mb / 1024.0);
    }
}
