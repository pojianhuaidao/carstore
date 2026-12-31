package com.carstore.market;

/** 分类图标键 -> 本地矢量图标 */
public final class IconRes {

    private IconRes() {
    }

    public static int of(String key) {
        if (key == null) {
            return R.drawable.ic_cat_other;
        }
        switch (key) {
            case "all":
                return R.drawable.ic_cat_all;
            case "updates":
                return R.drawable.ic_cat_update;
            case "media":
                return R.drawable.ic_cat_media;
            case "navi":
                return R.drawable.ic_cat_navi;
            case "carlink":
                return R.drawable.ic_cat_carlink;
            case "tool":
                return R.drawable.ic_cat_tool;
            case "life":
                return R.drawable.ic_cat_life;
            case "other":
            default:
                return R.drawable.ic_cat_other;
        }
    }
}
