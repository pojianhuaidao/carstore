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
}
