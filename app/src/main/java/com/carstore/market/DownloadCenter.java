package com.carstore.market;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 下载中心：默认走 IdmDownloader 多连接分块引擎（参考 IDM），
 *  GitHub 链接自动备好加速镜像候选，失败后按候选顺序自动切换通道重试 */
public class DownloadCenter {

    public static final int STATE_NONE = 0;
    public static final int STATE_RUNNING = 1;
    public static final int STATE_DONE = 2;
    public static final int STATE_FAILED = 3;
    /** 已暂停（仅自研引擎支持），点击可继续 */
    public static final int STATE_PAUSED = 4;

    private static final String SUFFIX_MIRRORS = "#mirrors";
    private static final String SUFFIX_INDEX = "#mirrorIndex";
    /** 预探测的文件长度按 downloadId 存在偏好里，键前缀如下 */
    private static final String PROBED_TOTAL_PREFIX = "dl_total_";

    private final Context app;
    private final DownloadManager dm;
    private final SharedPreferences prefs;
    private final IdmDownloader idm;

    public DownloadCenter(Context context) {
        this.app = context.getApplicationContext();
        this.dm = (DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE);
        this.prefs = app.getSharedPreferences("carstore_downloads", Context.MODE_PRIVATE);
        // 统一取进程级单例，保证列表页发起的下载在详情页同样可查到进度
        this.idm = IdmDownloader.get(app);
    }

    public long downloadIdOf(String key) {
        return prefs.getLong(key, -1L);
    }

    public void clear(String key) {
        prefs.edit().remove(key).remove(key + SUFFIX_MIRRORS).remove(key + SUFFIX_INDEX).apply();
    }

    /** 发起下载，返回 downloadId */
    public long start(StoreModel.AppEntry entry) {
        return start(entry, entry == null ? null : entry.url);
    }

    /** 用指定地址发起下载（地址可由 LinkResolver 动态解析得到），返回 downloadId */
    public long start(StoreModel.AppEntry entry, String url) {
        if (entry == null) {
            throw new IllegalArgumentException("应用条目为空");
        }
        if (Utils.isEmpty(url)) {
            throw new IllegalArgumentException("下载地址为空");
        }
        List<String> candidates = GithubMirror.candidates(url);
        saveCandidates(entry.key(), candidates);
        setIndex(entry.key(), 0);
        long old = downloadIdOf(entry.key());
        if (IdmDownloader.isIdmId(old)) {
            idm.cancel(old);
        }
        long id = idm.submit(entry, candidates);
        prefs.edit().putLong(entry.key(), id).apply();
        return id;
    }

    private long enqueue(StoreModel.AppEntry entry, String url) {
        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url.trim()));
        req.setTitle(entry.name);
        req.setDescription(GithubMirror.isMirrored(url) ? "加速通道下载" : "来自官方下载地址");
        req.setMimeType("application/vnd.android.package-archive");
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);
        req.setAllowedOverMetered(true);
        req.setAllowedOverRoaming(true);
        req.addRequestHeader("User-Agent",
                "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
        String file = entry.fileName();
        try {
            // 统一下载到车机公共下载目录
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, file);
        } catch (Exception e) {
            // 未授予存储访问权限时退回应用私有目录，保证下载不中断
            req.setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, file);
        }
        long id = dm.enqueue(req);
        prefs.edit().putLong(entry.key(), id).apply();
        return id;
    }

    /** 记录发起下载前 HEAD 探测到的文件总长度，供进度分母兜底 */
    public void setProbedTotal(long id, long total) {
        if (id <= 0 || total <= 0) {
            return;
        }
        prefs.edit().putLong(PROBED_TOTAL_PREFIX + id, total).apply();
    }

    /** HEAD 探测到的文件长度，没有记录返回 0 */
    public long probedTotal(long id) {
        return id <= 0 ? 0L : prefs.getLong(PROBED_TOTAL_PREFIX + id, 0L);
    }

    /** HEAD 探测远端文件长度，拿不到返回 -1 */
    public static long probeLength(String url) {
        if (url == null || url.trim().isEmpty()) {
            return -1L;
        }
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(url.trim()).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
            conn.connect();
            long len = conn.getContentLengthLong();
            if (len <= 0) {
                String range = conn.getHeaderField("Content-Range");
                if (range != null && range.contains("/")) {
                    try {
                        len = Long.parseLong(range.substring(range.indexOf('/') + 1).trim());
                    } catch (Exception ignored) {
                    }
                }
            }
            return len;
        } catch (Exception e) {
            return -1L;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 当前使用的是第几条候选通道（用于界面提示） */
    public int mirrorIndex(String key) {
        long id = downloadIdOf(key);
        if (IdmDownloader.isIdmId(id)) {
            IdmDownloader.Task t = idm.taskOf(id);
            if (t != null) {
                return t.mirror;
            }
        }
        return prefs.getInt(key + SUFFIX_INDEX, 0);
    }

    /** 是否还有下一条候选通道可用 */
    public boolean canRetryMirror(String key) {
        long id = downloadIdOf(key);
        if (IdmDownloader.isIdmId(id)) {
            IdmDownloader.Task t = idm.taskOf(id);
            return t != null && t.mirror + 1 < t.candidates.size();
        }
        List<String> list = loadCandidates(key);
        return list.size() > 1 && mirrorIndex(key) + 1 < list.size();
    }

    /** 换下一条候选通道（镜像/原始直链）继续下载，返回任务 id；无可用通道返回 -1 */
    public long retryNextMirror(StoreModel.AppEntry entry) {
        if (entry == null) {
            return -1L;
        }
        String key = entry.key();
        long id = downloadIdOf(key);
        if (IdmDownloader.isIdmId(id)) {
            if (idm.switchMirror(id)) {
                setIndex(key, idm.taskOf(id) == null ? 0 : idm.taskOf(id).mirror);
                return id;
            }
            return -1L;
        }
        List<String> list = loadCandidates(key);
        int idx = mirrorIndex(key);
        if (idx + 1 >= list.size()) {
            return -1L;
        }
        setIndex(key, idx + 1);
        return start(entry);
    }

    private void saveCandidates(String key, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(s);
        }
        prefs.edit().putString(key + SUFFIX_MIRRORS, sb.toString()).apply();
    }

    private List<String> loadCandidates(String key) {
        List<String> out = new ArrayList<>();
        String raw = prefs.getString(key + SUFFIX_MIRRORS, "");
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            if (!line.trim().isEmpty()) {
                out.add(line.trim());
            }
        }
        return out;
    }

    private void setIndex(String key, int idx) {
        prefs.edit().putInt(key + SUFFIX_INDEX, idx).apply();
    }

    /** 暂停下载，返回是否成功（系统 DownloadManager 任务不支持暂停） */
    public boolean pause(String key) {
        long id = downloadIdOf(key);
        return IdmDownloader.isIdmId(id) && idm.pause(id);
    }

    /** 继续被暂停的下载 */
    public boolean resume(String key) {
        long id = downloadIdOf(key);
        return IdmDownloader.isIdmId(id) && idm.resume(id);
    }

    public boolean isPaused(String key) {
        long id = downloadIdOf(key);
        return IdmDownloader.isIdmId(id) && idm.isPaused(id);
    }

    public void cancel(String key) {
        long id = downloadIdOf(key);
        if (IdmDownloader.isIdmId(id)) {
            idm.cancel(id);
            clear(key);
            return;
        }
        if (id > 0) {
            try {
                dm.remove(id);
            } catch (Exception ignored) {
            }
        }
        clear(key);
    }

    /** 查询状态：{state, percent, downloaded, total} */
    public int[] statusOf(long id) {
        if (id <= 0) {
            return new int[]{STATE_NONE, -1, 0, 0};
        }
        if (IdmDownloader.isIdmId(id)) {
            int[] st = idm.statusOf(id);
            return st != null ? st : new int[]{STATE_NONE, -1, 0, 0};
        }
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c == null || !c.moveToFirst()) {
                return new int[]{STATE_NONE, -1, 0, 0};
            }
            int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            if (total <= 0) {
                // 分块传输（chunked）时系统拿不到总长度，用 HEAD 预探测值兜底
                total = probedTotal(id);
            }
            int percent = -1;
            if (total > 0) {
                percent = (int) (done * 100 / total);
            }
            switch (status) {
                case DownloadManager.STATUS_SUCCESSFUL:
                    return new int[]{STATE_DONE, 100, (int) done, (int) total};
                case DownloadManager.STATUS_FAILED:
                    return new int[]{STATE_FAILED, -1, (int) done, (int) total};
                case DownloadManager.STATUS_RUNNING:
                case DownloadManager.STATUS_PAUSED:
                case DownloadManager.STATUS_PENDING:
                    return new int[]{STATE_RUNNING, percent, (int) done, (int) total};
                default:
                    return new int[]{STATE_RUNNING, percent, (int) done, (int) total};
            }
        } catch (Exception e) {
            return new int[]{STATE_NONE, -1, 0, 0};
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    /** 下载失败原因（中文短句），非失败态返回空串 */
    /** 当前任务实际使用的并行通道数（0 表示系统下载器或未开始） */
    public int idmChannels(long id) {
        return IdmDownloader.isIdmId(id) ? idm.channelCountOf(id) : 0;
    }

    public String failureReason(long id) {
        if (id <= 0) {
            return "";
        }
        if (IdmDownloader.isIdmId(id)) {
            return idm.errorOf(id);
        }
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c == null || !c.moveToFirst()) {
                return "";
            }
            int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            if (status != DownloadManager.STATUS_FAILED) {
                return "";
            }
            int reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
            switch (reason) {
                case DownloadManager.ERROR_UNHANDLED_HTTP_CODE:
                case DownloadManager.ERROR_HTTP_DATA_ERROR:
                    return "服务器返回错误（多为安装包地址已失效，见官方 Release）";
                case DownloadManager.ERROR_CANNOT_RESUME:
                    return "断点续传失败";
                case DownloadManager.ERROR_FILE_ERROR:
                    return "写入本地文件失败";
                case DownloadManager.ERROR_INSUFFICIENT_SPACE:
                    return "存储空间不足";
                case DownloadManager.ERROR_TOO_MANY_REDIRECTS:
                    return "重定向次数过多";
                case DownloadManager.ERROR_UNKNOWN:
                    return "网络连接失败";
                default:
                    return "错误码 " + reason;
            }
        } catch (Exception e) {
            return "";
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    /** 下载完成的安装包文件 */
    public File apkFileOf(long id) {
        if (id <= 0) {
            return null;
        }
        if (IdmDownloader.isIdmId(id)) {
            return idm.fileOf(id);
        }
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c == null || !c.moveToFirst()) {
                return null;
            }
            String uri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI));
            String path = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_FILENAME));
            if (path != null && !path.isEmpty()) {
                File f = new File(path);
                if (f.isFile()) {
                    return f;
                }
            }
            if (uri != null) {
                Uri u = Uri.parse(uri);
                if (u.getScheme() != null && u.getScheme().startsWith("file")) {
                    File f = new File(u.getPath());
                    if (f.isFile()) {
                        return f;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return null;
    }
}
