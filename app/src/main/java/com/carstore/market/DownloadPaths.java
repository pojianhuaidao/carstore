package com.carstore.market;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 下载目录统一入口。
 *
 * 全应用（下载落盘、文件互传共享目录、清理与安装包统计）一律使用车机公共下载目录
 * /storage/emulated/0/Download；旧版本落在应用私有外部目录
 * （Android/data/包名/files/Download）里的安装包在首次使用时平滑迁移到公共目录，
 * 保证历史已下载的安装包不丢失。
 */
public final class DownloadPaths {

    private static volatile boolean migrated;

    private DownloadPaths() {
    }

    /** 车机公共下载目录，取不到时返回 null */
    public static File publicDir() {
        try {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) {
                return null;
            }
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            return dir;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 旧版本使用的应用私有下载目录，仅用于历史文件迁移与兼容读取 */
    public static File legacyDir(Context ctx) {
        try {
            return ctx.getApplicationContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 最后的兜底目录：应用内部存储（公共目录不可写且私有目录不可用时） */
    public static File fallbackDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "Download");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static boolean writable(File dir) {
        if (dir == null) {
            return false;
        }
        if (!dir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir.isDirectory() && dir.canWrite();
    }

    /**
     * 统一下载目录：优先车机公共下载目录，公共目录不可写（未授予存储访问权限）时退回
     * 应用私有目录，保证下载功能在任何权限状态下都不会中断。
     */
    public static File dir(Context ctx) {
        File pub = publicDir();
        if (writable(pub)) {
            return pub;
        }
        File legacy = legacyDir(ctx);
        if (writable(legacy)) {
            return legacy;
        }
        return fallbackDir(ctx);
    }

    /** 当前使用的下载目录是否为车机公共下载目录 */
    public static boolean isPublicDir(File dir) {
        File pub = publicDir();
        return dir != null && pub != null && pub.getAbsolutePath().equals(dir.getAbsolutePath());
    }

    /**
     * 把旧私有下载目录里的安装包（以及未完成的分片）迁移到公共下载目录。
     * 目标目录已有同名文件时不覆盖；源文件迁移成功后删除，失败则原样保留，不会丢包。
     * 需要在后台线程调用（可能涉及大文件复制）。
     */
    public static synchronized int migrate(Context ctx) {
        if (migrated) {
            return 0;
        }
        File legacy = legacyDir(ctx);
        File pub = publicDir();
        if (legacy == null || pub == null || !writable(pub)
                || legacy.getAbsolutePath().equals(pub.getAbsolutePath())) {
            return 0;
        }
        File[] files;
        try {
            files = legacy.listFiles();
        } catch (Exception ignored) {
            return 0;
        }
        if (files == null) {
            migrated = true;
            return 0;
        }
        int moved = 0;
        for (File f : files) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String lower = f.getName().toLowerCase(java.util.Locale.ROOT);
            if (!lower.endsWith(".apk") && !lower.endsWith(".part") && !lower.endsWith(".part.meta")) {
                continue;
            }
            File dst = new File(pub, f.getName());
            if (dst.isFile() && dst.length() == f.length()) {
                // 目标目录已有完整同名文件，源文件直接清理，避免重复占用
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                continue;
            }
            if (dst.exists()) {
                // 目标目录已有同名但内容不同的文件，保留目标，源文件不删，交人工处理
                continue;
            }
            if (copy(f, dst)) {
                //noinspection ResultOfMethodCallIgnored
                if (f.delete()) {
                    moved++;
                }
            }
        }
        migrated = true;
        return moved;
    }

    private static boolean copy(File src, File dst) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            return dst.length() == src.length();
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}