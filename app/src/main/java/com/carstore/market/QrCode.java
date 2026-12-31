package com.carstore.market;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.util.Log;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.EnumMap;
import java.util.Map;

/**
 * 二维码生成：只用 zxing core 的编码能力，不引入 zxing-android 的扫码 Activity。
 * 文件互传页把当前共享地址（http://IP:8899）画成二维码，手机扫一下直接在浏览器打开。
 */
public final class QrCode {

    private static final String TAG = "QrCode";

    private QrCode() {
    }

    /**
     * 把文本编码为二维码位图。
     *
     * @param text   二维码内容，空内容返回 null
     * @param sizePx 目标边长（像素），实际结果由 zxing 按模块数取整
     * @return 位图；编码失败返回 null，由调用方隐藏视图，不向上抛异常
     */
    public static Bitmap encode(String text, int sizePx) {
        if (text == null) {
            return null;
        }
        String content = text.trim();
        if (content.isEmpty() || sizePx <= 0) {
            return null;
        }
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            // 车机屏有反光、手机摄像头离得也近，容错提到 M，局部脏点仍能识别
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            // 四周留 1 个模块的静区，配合白底容器即可扫
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix matrix = new QRCodeWriter()
                    .encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
            int w = matrix.getWidth();
            int h = matrix.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int offset = y * w;
                for (int x = 0; x < w; x++) {
                    pixels[offset + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h);
            return bitmap;
        } catch (Exception e) {
            Log.w(TAG, "二维码生成失败: " + content, e);
            return null;
        }
    }
}
