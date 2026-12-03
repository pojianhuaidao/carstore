package com.carstore.market;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * GitHub 下载加速：把 GitHub 的 release / raw 直链改写为国内可访问的加速前缀，
 * 并给出多条候选（镜像优先，原始直链兜底），供下载层按顺序回退。
 */
public final class GithubMirror {

    /** 加速前缀，按可用性排序；全部失效时会自动回退到原始直链 */
    private static final String[] PREFIXES = {
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://ghfile.geekertao.top/"
    };

    private static final String[] GITHUB_HOSTS = {
            "github.com/",
            "objects.githubusercontent.com/",
            "raw.githubusercontent.com/",
            "gist.githubusercontent.com/",
            "codeload.github.com/"
    };

    private GithubMirror() {
    }

    public static boolean isGithubUrl(String url) {
        if (url == null) {
            return false;
        }
        String u = url.trim().toLowerCase(Locale.ROOT);
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            return false;
        }
        for (String host : GITHUB_HOSTS) {
            if (u.contains("://" + host)) {
                return true;
            }
        }
        return false;
    }

    /** 该地址是否已经是加速地址 */
    public static boolean isMirrored(String url) {
        if (url == null) {
            return false;
        }
        for (String p : PREFIXES) {
            if (url.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 生成候选下载地址：GitHub 链接返回「镜像1、镜像2、镜像3、原始直链」，
     * 非 GitHub 链接原样返回。
     */
    public static List<String> candidates(String url) {
        List<String> out = new ArrayList<>();
        if (url == null || url.trim().isEmpty()) {
            return out;
        }
        String raw = url.trim();
        if (!isGithubUrl(raw)) {
            out.add(raw);
            return out;
        }
        for (String p : PREFIXES) {
            out.add(p + raw);
        }
        out.add(raw);
        return out;
    }

    /** 单个地址的加速版本（取第一条镜像），用于只需要一个 URL 的场景 */
    public static String accelerate(String url) {
        List<String> list = candidates(url);
        return list.isEmpty() ? url : list.get(0);
    }

    /** GitHub API 地址的候选：官方 API 优先，失败后走可用的 API 镜像 */
    public static List<String> apiCandidates(String apiUrl) {
        List<String> out = new ArrayList<>();
        if (apiUrl == null || apiUrl.trim().isEmpty()) {
            return out;
        }
        String raw = apiUrl.trim();
        out.add(raw);
        String path = raw.replaceFirst("^https?://api\\.github\\.com/", "");
        if (!path.equals(raw)) {
            out.add("https://gh-proxy.com/https://api.github.com/" + path);
            out.add("https://ghfast.top/https://api.github.com/" + path);
        }
        return out;
    }
}
