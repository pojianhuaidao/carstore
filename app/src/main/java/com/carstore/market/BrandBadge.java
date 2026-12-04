package com.carstore.market;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.widget.TextView;

/**
 * 应用徽标：没有真实图标时，用品牌主色渐变 + 首字母合成一个统一风格的图标，
 * 比单一纯色块更接近常见应用的视觉质感，也避免各条目风格杂乱。
 */
public final class BrandBadge {

    /** 已知品牌的渐变配色：{关键字, 起始色, 结束色}，关键字按包名/应用名小写包含匹配 */
    private static final String[][] BRANDS = {
            {"amap", "#3D8BFF", "#0B47B8"},
            {"autonavi", "#3D8BFF", "#0B47B8"},
            {"baidumap", "#3B72FF", "#1E2FC4"},
            {"qqmusic", "#3CD68A", "#0C8A4E"},
            {"tencent", "#3CD68A", "#0C8A4E"},
            {"kuwo", "#FFC13C", "#D97F00"},
            {"kugou", "#38BDF8", "#0369A1"},
            {"netease", "#FF5B5B", "#A30000"},
            {"163", "#FF5B5B", "#A30000"},
            {"migu", "#FF6A6A", "#C2001A"},
            {"ximalaya", "#FF8A5B", "#D63D12"},
            {"bilibili", "#FF8CB0", "#C4295E"},
            {"bili", "#FF8CB0", "#C4295E"},
            {"hicar", "#7C8CFF", "#2B2FA8"},
            {"miauto", "#7C8CFF", "#2B2FA8"},
            {"diplay", "#7C8CFF", "#2B2FA8"},
            {"carlink", "#7C8CFF", "#2B2FA8"},
            {"icar", "#8B7CFF", "#3B2BA8"},
            {"hypercar", "#8B7CFF", "#3B2BA8"},
            {"lx-music", "#3EE0C9", "#0E8F86"},
            {"lxmusic", "#3EE0C9", "#0E8F86"},
            {"toside", "#3EE0C9", "#0E8F86"},
            {"xunlei", "#4FA8FF", "#1155CC"},
            {"cctv", "#FF6B6B", "#B3001B"},
            {"cntv", "#FF6B6B", "#B3001B"},
            {"lebo", "#FF9A5B", "#E04E22"},
            {"mirrorcast", "#FF9A5B", "#E04E22"},
            {"douyin", "#3A3A4A", "#101018"},
            {"aweme", "#3A3A4A", "#101018"},
            {"weixin", "#4ADE80", "#0B8A46"},
    };

    /** 未知品牌的通用渐变对，按 key 哈希稳定落色 */
    private static final String[][] PALETTE = {
            {"#6C8CFF", "#2A3FC7"},
            {"#5AC8FA", "#0A6FBF"},
            {"#7ED6A5", "#15854F"},
            {"#FFC46B", "#D77A00"},
            {"#FF8FA8", "#B81F4B"},
            {"#B79BFF", "#5A2EC7"},
            {"#63D3D0", "#0C7B78"},
            {"#9AA6B8", "#48566B"},
    };

    private BrandBadge() {
    }

    /**
     * 图标兜底风格，改这一个常量即可整体切换：
     * 0 = 品牌渐变实底（白字），1 = 浅底彩字（品牌色字 + 浅灰底），2 = 深色玻璃（深底 + 品牌色字 + 细描边）
     */
    public static final int STYLE_GRADIENT = 0;
    public static final int STYLE_LIGHT = 1;
    public static final int STYLE_DARK_GLASS = 2;
    public static final int STYLE = STYLE_GRADIENT;

    /** 给 TextView 套上渐变圆角底 + 首字母，作为图标兜底 */
    public static void apply(TextView letter, StoreModel.AppEntry entry) {
        if (letter == null) {
            return;
        }
        int[] pair = colorsOf(entry);
        float radius = Utils.dp(letter.getContext(),
                letter.getResources().getInteger(R.integer.icon_corner_radius));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(radius);
        if (STYLE == STYLE_LIGHT) {
            // 浅底彩字：白灰底 + 品牌色首字母，整体更清爽，适合浅色主题的列表
            bg.setColors(new int[]{0xFFF6F8FB, 0xFFE9EEF5});
            bg.setGradientType(GradientDrawable.LINEAR_GRADIENT);
            bg.setOrientation(GradientDrawable.Orientation.TL_BR);
            bg.setStroke(Math.max(1, (int) Utils.dp(letter.getContext(), 1)), 0x14000000);
            letter.setTextColor(pair[1]);
        } else if (STYLE == STYLE_DARK_GLASS) {
            // 深色玻璃：深灰底 + 品牌色字，车机夜间模式下不刺眼
            bg.setColors(new int[]{0xFF262B33, 0xFF14171C});
            bg.setGradientType(GradientDrawable.LINEAR_GRADIENT);
            bg.setOrientation(GradientDrawable.Orientation.TL_BR);
            bg.setStroke(Math.max(1, (int) Utils.dp(letter.getContext(), 1)), 0x33FFFFFF);
            letter.setTextColor(pair[0]);
        } else {
            bg.setColors(new int[]{pair[0], pair[1]});
            bg.setGradientType(GradientDrawable.LINEAR_GRADIENT);
            bg.setOrientation(GradientDrawable.Orientation.TL_BR);
            // 一圈极淡的白边，模拟图标的玻璃反光，避免大块纯色发闷
            bg.setStroke(Math.max(1, (int) Utils.dp(letter.getContext(), 1)), 0x33FFFFFF);
            letter.setTextColor(Color.WHITE);
        }
        letter.setBackground(bg);
        IconStore.applyLetter(letter, entry);
    }

    /** 取条目的渐变配色 */
    public static int[] colorsOf(StoreModel.AppEntry entry) {
        String pkg = entry == null || entry.packageName == null ? "" : entry.packageName.toLowerCase();
        String name = entry == null || entry.name == null ? "" : entry.name.toLowerCase();
        String mix = pkg + " " + name;
        for (String[] row : BRANDS) {
            if (mix.contains(row[0])) {
                return new int[]{Color.parseColor(row[1]), Color.parseColor(row[2])};
            }
        }
        String key = entry == null ? "" : entry.key();
        String[] row = PALETTE[Math.abs(key.hashCode()) % PALETTE.length];
        return new int[]{Color.parseColor(row[0]), Color.parseColor(row[1])};
    }
}
