package com.carstore.market;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** 应用清单数据模型：完全由 apps.json 驱动，便于后续增删软件与分类 */
public class StoreModel {

    /** 商店标题，可在清单里覆盖 */
    public String title = "车机应用商店";
    /** 清单在线地址（可选），填了之后点刷新会优先拉取远程清单 */
    public String manifestUrl = "";
    /** 清单版本号，仅用于展示 */
    public String manifestVersion = "";

    public final List<Category> categories = new ArrayList<>();
    public final List<AppEntry> apps = new ArrayList<>();

    public List<AppEntry> appsOf(String categoryId) {
        boolean all = categoryId == null || "all".equals(categoryId);
        List<AppEntry> result = new ArrayList<>();
        for (AppEntry e : apps) {
            if (all) {
                // 「全部应用」只汇入可下载的软件条目，「实用工具」分类单独入口，不再重复出现
                if (!"tool".equals(e.category)) {
                    result.add(e);
                }
            } else if (categoryId.equals(e.category)) {
                result.add(e);
            }
        }
        return result;
    }

    public Category categoryOf(String id) {
        for (Category c : categories) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
    }

    public int countOf(String categoryId) {
        return appsOf(categoryId).size();
    }

    public static class Category {
        public String id = "all";
        public String name = "全部";
        /** 图标键：all / media / navi / tool / life / other，未知则用默认图标 */
        public String icon = "all";
    }

    public static class AppEntry implements Serializable {

        private static final long serialVersionUID = 1L;

        public String name = "";
        public String packageName = "";
        public String category = "all";
        public String version = "";
        /** 安装包真实 versionName（完整版本号），列表与详情统一优先展示它 */
        public String versionName = "";
        public long versionCode = 0L;
        /** 一句话简介 */
        public String summary = "";
        /** 详细介绍，详情页展示，可留空（留空回退 summary） */
        public String desc = "";
        /** 开发者 / 发行方，详情页展示，可留空 */
        public String developer = "";
        /** 角标文字，如 官方 / 开源 / 车机版，可留空 */
        public String tag = "";
        /** 图标网络地址，可留空，留空时显示首字母色块 */
        public String iconUrl = "";
        /** 内置图标文件名（assets/icons 下），可留空，默认用 包名.png */
        public String iconAsset = "";
        /** 下载地址：.apk 直链或官方下载页，均由清单配置 */
        public String url = "";
        /** 安装包大小，如 65.2 MB，可留空 */
        public String size = "";
        /** 官方主页，可留空 */
        public String homepage = "";

        /** 动态解析入口：官方页面或官方接口地址，配置后下载前会实时解析最新直链 */
        public String resolveUrl = "";
        /** 解析方式：html=抓页面找 apk 链接（默认）；json=按路径从接口取值 */
        public String resolveType = "";
        /** html 模式下自定义的 apk 链接正则，可留空用内置规则 */
        public String resolveRegex = "";
        /** json 模式下的取值路径，如 data.url、data.list[0].url，可留空默认 data.url */
        public String resolvePath = "";
        /** json 模式下的版本号取值路径，如 data.version，可留空 */
        public String resolveVersionPath = "";
        /** 解析时的来源页 Referer，部分官方接口校验来源，缺失会返回 403，可留空 */
        public String referer = "";

        /** 内置功能入口：file_share=文件互传；留空表示普通可下载应用 */
        public String action = "";

        /** 是否配置了动态解析 */
        public boolean hasResolver() {
            return resolveUrl != null && !resolveUrl.trim().isEmpty();
        }

        /** 是否可以直接下载：静态 .apk 直链、任意 http(s) 直链（含 302 跳转，如酷狗官方下载页）
         *  或配置了动态解析 */
        public boolean canDownload() {
            if (hasResolver()) {
                return true;
            }
            if (isDirectApk()) {
                return true;
            }
            String u = url == null ? "" : url.trim().toLowerCase();
            return u.startsWith("http://") || u.startsWith("https://");
        }

        public String key() {
            String pkg = packageName == null ? "" : packageName.trim();
            if (pkg.isEmpty()) {
                return name == null ? "" : name.trim();
            }
            // 同一包名可能存在多条（如 64 位 / 32 位兼容版），
            // 用条目名做后缀区分，避免下载进度、暂停状态和文件互相覆盖
            String tag = name == null ? "" : name.trim();
            if (tag.isEmpty()) {
                return pkg;
            }
            return pkg + "#" + Integer.toHexString(Math.abs(tag.hashCode()));
        }

        public boolean isDirectApk() {
            if (url == null) {
                return false;
            }
            String u = url.toLowerCase();
            int cut = u.indexOf('?');
            if (cut > 0) {
                u = u.substring(0, cut);
            }
            return u.endsWith(".apk");
        }

        public String fileName() {
            String base = key();
            if (base.isEmpty()) {
                base = "app";
            }
            base = base.replaceAll("[^A-Za-z0-9._-]", "_");
            // 纯中文名会被全部替换成下划线，此时用短哈希保证文件名可读可区分
            if (base.replace("_", "").replace(".", "").isEmpty()) {
                base = "app" + Integer.toHexString(Math.abs(key().hashCode()));
            }
            if (version != null && !version.trim().isEmpty()) {
                base = base + "_" + version.trim().replaceAll("[^A-Za-z0-9._-]", "_");
            }
            return base + ".apk";
        }
    }
}
