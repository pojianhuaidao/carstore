package com.carstore.market;

import android.content.Context;
import android.os.Environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 参考 IDM 思路的多通道并行下载引擎。
 *
 * 与"单通道多连接"不同，这里把文件切成小块放进全局队列，由固定数量 worker 抢块，
 * 每个 worker 按通道实时速度挑最优通道，因此：
 * 1. 多个镜像通道可以同时为同一个文件服务，突破单个镜像的限速；
 * 2. 变慢/出错的通道会被降权、冷却、剔除，不再拖住整个下载；
 * 3. 块级断点续传，中断后只补没下完的块；
 * 4. 通道不支持 Range 时自动降级为单连接顺序下载。
 */
public class IdmDownloader {

    public static final int STATE_IDLE = 0;
    public static final int STATE_RUNNING = 1;
    public static final int STATE_DONE = 2;
    public static final int STATE_FAILED = 3;
    /** 已暂停：断点信息保留在 .part/.part.meta 里，可继续 */
    public static final int STATE_PAUSED = 4;

    /** 与系统 DownloadManager 的 id 空间隔开 */
    public static final long ID_BASE = 4_000_000_000_000L;

    private static final int MAX_WORKERS = 8;
    private static final long CHUNK_MIN = 256L * 1024L;
    private static final long CHUNK_MAX = 2L * 1024L * 1024L;
    private static final long SAMPLE_BYTES = 32L * 1024L;
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";

    /** 单个通道（可能是 GitHub 直链，也可能是加速镜像） */
    public static class Channel {
        public final String url;
        public final String referer;
        public long total = -1;
        public boolean ranged = false;
        public volatile double speed = 0D;      // bytes/s，滑动估算
        public volatile int active = 0;
        public volatile int fails = 0;
        public volatile boolean disabled = false;
        public volatile long got = 0L;

        Channel(String url) {
            this(url, "");
        }

        Channel(String url, String referer) {
            this.url = url;
            this.referer = referer == null ? "" : referer;
        }
    }

    public static class Task {
        public final long id;
        public final StoreModel.AppEntry entry;
        public final List<String> candidates;
        public final File part;
        public final File meta;
        public final File target;

        public volatile int mirror = 0;
        public volatile int state = STATE_IDLE;
        public volatile String err = "";
        public volatile long total = -1L;
        public volatile boolean abort = false;
        public volatile boolean paused = false;

        final List<Channel> channels = Collections.synchronizedList(new ArrayList<Channel>());
        final AtomicLong bytesDone = new AtomicLong(0L);
        final AtomicInteger doneBlocks = new AtomicInteger(0);
        final ArrayDeque<Integer> queue = new ArrayDeque<Integer>();

        volatile long chunkSize = CHUNK_MIN;
        volatile int blockCount = 0;
        volatile boolean[] blockFlags;
        volatile int retryBudget = 12;
        volatile boolean singleMode = false;
        volatile Channel single = null;
        volatile long startedAt = 0L;
        volatile double speed = 0D;

        Task(long id, StoreModel.AppEntry entry, List<String> candidates, File dir) {
            this.id = id;
            this.entry = entry;
            this.candidates = candidates;
            String base = entry.fileName();
            if (base == null || base.trim().length() == 0) {
                base = "carstore_" + id + ".apk";
            }
            this.target = new File(dir, base);
            this.part = new File(dir, base + ".part");
            this.meta = new File(dir, base + ".part.meta");
        }
    }

    private final File dir;
    private final Map<Long, Task> tasks = new ConcurrentHashMap<Long, Task>();
    private final AtomicLong seq = new AtomicLong(0L);
    private final ExecutorService pool;
    /** worker 独立线程池：runTask 自身占一个线程等待结果，worker 若同池会被挤住 */
    private final ExecutorService workerPool = Executors.newCachedThreadPool(new ThreadFactory() {
        private final AtomicInteger n = new AtomicInteger(0);

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "idm-worker-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    /** 进程级单例：列表页与详情页必须看到同一份任务表，否则详情页查不到已开始的下载 */
    private static volatile IdmDownloader INSTANCE = null;

    public static IdmDownloader get(Context context) {
        IdmDownloader local = INSTANCE;
        if (local == null) {
            synchronized (IdmDownloader.class) {
                local = INSTANCE;
                if (local == null) {
                    local = new IdmDownloader(context);
                    INSTANCE = local;
                }
            }
        }
        return local;
    }

    public IdmDownloader(Context context) {
        // 下载统一落盘到车机公共下载目录（/storage/emulated/0/Download），公共目录不可写时自动退回私有目录
        File d = DownloadPaths.dir(context.getApplicationContext());
        if (d == null) {
            d = context.getApplicationContext().getFilesDir();
        }
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        this.dir = d;
        this.pool = Executors.newFixedThreadPool(MAX_WORKERS, new ThreadFactory() {
            private final AtomicInteger n = new AtomicInteger(0);

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "idm-dl-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
    }

    public static boolean isIdmId(long id) {
        return id >= ID_BASE;
    }

    public Task taskOf(long id) {
        return tasks.get(id);
    }

    // ------------------------------------------------------------------ 公共 API

    /** 提交下载任务，返回自增 id */
    public long submit(StoreModel.AppEntry entry, List<String> candidates) {
        long id = ID_BASE + seq.incrementAndGet();
        if (candidates == null || candidates.isEmpty()) {
            Task bad = new Task(id, entry, new ArrayList<String>(), dir);
            bad.state = STATE_FAILED;
            bad.err = "没有可用的下载地址";
            tasks.put(id, bad);
            return id;
        }
        Task t = new Task(id, entry, candidates, dir);
        tasks.put(id, t);
        start(t);
        return id;
    }

    public int[] statusOf(long id) {
        Task t = tasks.get(id);
        if (t == null) {
            return new int[]{STATE_IDLE, -1, 0, 0};
        }
        long total = t.total;
        long done = t.bytesDone.get();
        if (t.state == STATE_DONE) {
            long sz = t.target.exists() ? t.target.length() : (total > 0 ? total : done);
            return new int[]{STATE_DONE, 100, (int) sz, (int) (total > 0 ? total : sz)};
        }
        if (t.state == STATE_FAILED) {
            return new int[]{STATE_FAILED, -1, (int) done, (int) Math.max(total, 0)};
        }
        if (t.state == STATE_PAUSED) {
            if (total > 0) {
                int pct = (int) Math.min(99L, done * 100L / total);
                return new int[]{STATE_PAUSED, pct, (int) done, (int) total};
            }
            return new int[]{STATE_PAUSED, -1, (int) done, 0};
        }
        if (t.state == STATE_RUNNING) {
            if (total > 0) {
                int pct = (int) Math.min(99L, done * 100L / total);
                return new int[]{STATE_RUNNING, pct, (int) done, (int) total};
            }
            return new int[]{STATE_RUNNING, -1, (int) done, 0};
        }
        return new int[]{STATE_IDLE, -1, (int) done, (int) Math.max(total, 0)};
    }

    public String errorOf(long id) {
        Task t = tasks.get(id);
        return t == null ? null : (t.err == null || t.err.isEmpty() ? null : t.err);
    }

    public File fileOf(long id) {
        Task t = tasks.get(id);
        if (t == null) {
            return null;
        }
        if (t.state == STATE_DONE && t.target.exists()) {
            return t.target;
        }
        return null;
    }

    public double speedOf(long id) {
        Task t = tasks.get(id);
        return t == null ? 0D : t.speed;
    }

    public int channelCountOf(long id) {
        Task t = tasks.get(id);
        if (t == null) {
            return 0;
        }
        int n = 0;
        synchronized (t.channels) {
            for (Channel c : t.channels) {
                if (!c.disabled) {
                    n++;
                }
            }
        }
        return n;
    }

    public void cancel(long id) {
        Task t = tasks.get(id);
        if (t == null) {
            return;
        }
        t.abort = true;
        t.state = STATE_FAILED;
        t.err = "已取消下载";
        // 用户已确认取消：清掉分片、断点信息与已落盘的安装包
        try {
            if (t.part != null && t.part.exists()) {
                //noinspection ResultOfMethodCallIgnored
                t.part.delete();
            }
            if (t.meta != null && t.meta.exists()) {
                //noinspection ResultOfMethodCallIgnored
                t.meta.delete();
            }
            if (t.target != null && t.target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                t.target.delete();
            }
        } catch (Exception ignored) {
        }
    }

    /** 暂停下载：worker 检测到 paused 后立刻收尾，块级断点信息保留 */
    public boolean pause(long id) {
        Task t = tasks.get(id);
        if (t == null || t.state != STATE_RUNNING || t.paused) {
            return false;
        }
        t.paused = true;
        t.err = "";
        return true;
    }

    /** 继续下载：复用已有的块完成标记，只补没下完的块 */
    public boolean resume(long id) {
        final Task t = tasks.get(id);
        if (t == null || !t.paused) {
            return false;
        }
        t.paused = false;
        t.abort = false;
        t.err = "";
        t.state = STATE_RUNNING;
        t.startedAt = System.currentTimeMillis();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                resumeTask(t);
            }
        });
        return true;
    }

    public boolean isPaused(long id) {
        Task t = tasks.get(id);
        return t != null && t.state == STATE_PAUSED;
    }

    /** 切换加速通道：剔除当前最差通道并提高镜像序号，worker 会自动重新选路 */
    public boolean switchMirror(long id) {
        Task t = tasks.get(id);
        if (t == null) {
            return false;
        }
        Channel worst = null;
        int usable = 0;
        synchronized (t.channels) {
            for (Channel c : t.channels) {
                if (!c.disabled) {
                    usable++;
                    if (worst == null || c.speed < worst.speed) {
                        worst = c;
                    }
                }
            }
        }
        if (worst == null || usable <= 1) {
            return false;
        }
        worst.disabled = true;
        t.mirror = Math.min(t.mirror + 1, Math.max(0, t.candidates.size() - 1));
        t.retryBudget = Math.max(t.retryBudget, 8);
        return true;
    }

    // ------------------------------------------------------------------ 调度

    private void start(final Task t) {
        t.state = STATE_RUNNING;
        t.startedAt = System.currentTimeMillis();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                runTask(t);
            }
        });
    }

    private void runTask(Task t) {
        try {
            List<Channel> list = new ArrayList<Channel>();
            String ref = t.entry == null || t.entry.referer == null ? "" : t.entry.referer;
            for (String u : t.candidates) {
                list.add(new Channel(u, ref));
            }
            raceChannels(list);
            long expect = -1L;
            for (Channel c : list) {
                if (!c.disabled && c.total > 0) {
                    expect = c.total;
                    break;
                }
            }
            List<Channel> usable = new ArrayList<Channel>();
            for (Channel c : list) {
                if (!c.disabled && c.total > 0 && (expect <= 0 || c.total == expect)) {
                    usable.add(c);
                }
            }
            if (usable.isEmpty()) {
                fail(t, "下载通道全部不可用（地址可能已失效）");
                return;
            }
            // 通道按速度降序，供 UI/重试参考
            Collections.sort(usable, new Comparator<Channel>() {
                @Override
                public int compare(Channel a, Channel b) {
                    return Double.compare(b.speed, a.speed);
                }
            });
            t.channels.clear();
            t.channels.addAll(usable);
            t.total = usable.get(0).total;

            boolean anyRanged = false;
            for (Channel c : usable) {
                if (c.ranged) {
                    anyRanged = true;
                    break;
                }
            }
            // 需要 Referer 的条目（官方跳转页 / 防盗链，如酷狗官网）多为带时效签名的临时直链，
            // 多分块并发容易被限流或签名过期，统一降级为单连接顺序下载，保证一次会话内下完
            boolean viaReferer = t.entry != null && t.entry.referer != null
                    && !t.entry.referer.trim().isEmpty();
            if (!anyRanged || viaReferer) {
                if (viaReferer && t.meta.exists()) {
                    // 之前按分块模式留下的预分配 part 与块标记不可复用，清掉重新整包下载
                    //noinspection ResultOfMethodCallIgnored
                    t.part.delete();
                    //noinspection ResultOfMethodCallIgnored
                    t.meta.delete();
                    t.doneBlocks.set(0);
                    t.blockCount = 0;
                    t.bytesDone.set(0L);
                }
                t.singleMode = true;
                t.single = usable.get(0);
                singleDownload(t, t.single);
                return;
            }

            planBlocks(t);
            resumeMeta(t);
            t.bytesDone.set((long) t.doneBlocks.get() * t.chunkSize);

            runWorkers(t);
        } catch (Exception e) {
            fail(t, "下载异常：" + e.getMessage());
        }
    }

    /** 拉起块下载 worker 并等待全部结束，再统一收尾 */
    private void runWorkers(Task t) throws InterruptedException {
        final int workers = workerCount(t);
        final AtomicInteger alive = new AtomicInteger(workers);
        for (int i = 0; i < workers; i++) {
            workerPool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        work(t);
                    } finally {
                        alive.decrementAndGet();
                    }
                }
            });
        }
        while (alive.get() > 0 && !t.abort && !t.paused && t.state == STATE_RUNNING) {
            Thread.sleep(200L);
        }
        finish(t);
    }

    /** 暂停后继续：不重新探测通道，按已有块标记续下 */
    private void resumeTask(Task t) {
        try {
            if (t.singleMode || t.chunkSize <= 0 || t.blockFlags == null) {
                // 单连接或没有块信息，重新走完整流程（part 已有数据时会自动 Range 续传）
                runTask(t);
                return;
            }
            resumeMeta(t);
            t.bytesDone.set((long) t.doneBlocks.get() * t.chunkSize);
            if (t.blockCount > 0 && t.doneBlocks.get() >= t.blockCount) {
                finish(t);
                return;
            }
            runWorkers(t);
        } catch (Exception e) {
            fail(t, "继续下载失败：" + e.getMessage());
        }
    }

    private int workerCount(Task t) {
        int usable = 0;
        synchronized (t.channels) {
            for (Channel c : t.channels) {
                if (!c.disabled && c.ranged) {
                    usable++;
                }
            }
        }
        int w = Math.max(2, usable * 2);
        w = Math.min(w, Math.min(MAX_WORKERS, t.blockCount));
        return Math.max(1, w);
    }

    /** 并发采样各通道，探测文件长度、Range 支持与实际带宽 */
    private void raceChannels(List<Channel> list) {
        final List<Channel> chs = list;
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(chs.size());
        for (final Channel c : chs) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        probe(c);
                    } catch (Exception ignored) {
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }
        try {
            latch.await(6L, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private void probe(Channel c) {
        HttpURLConnection conn = null;
        long t0 = System.currentTimeMillis();
        long got = 0;
        try {
            conn = (HttpURLConnection) new URL(c.url).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", UA);
            if (!c.referer.isEmpty()) {
                conn.setRequestProperty("Referer", c.referer);
            }
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=0-" + (SAMPLE_BYTES - 1));
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                c.disabled = true;
                return;
            }
            c.ranged = (code == 206);
            long total = -1L;
            String cr = conn.getHeaderField("Content-Range");
            if (cr != null) {
                int slash = cr.lastIndexOf('/');
                if (slash >= 0) {
                    try {
                        total = Long.parseLong(cr.substring(slash + 1).trim());
                    } catch (Exception ignored) {
                    }
                }
            }
            if (total <= 0 && !c.ranged) {
                total = conn.getContentLength();
            }
            if (total <= 0) {
                c.disabled = true;
                return;
            }
            c.total = total;
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[16 * 1024];
            long limit = c.ranged ? SAMPLE_BYTES : Math.min(SAMPLE_BYTES, total);
            while (got < limit) {
                int want = (int) Math.min(buf.length, limit - got);
                int n = in.read(buf, 0, want);
                if (n <= 0) {
                    break;
                }
                got += n;
            }
            in.close();
            long cost = Math.max(1L, System.currentTimeMillis() - t0);
            c.got = got;
            c.speed = got * 1000D / cost;
        } catch (Exception e) {
            c.disabled = c.speed <= 0;
            c.fails++;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void planBlocks(Task t) {
        long total = t.total;
        long chunk = total / 48L;
        if (chunk < CHUNK_MIN) {
            chunk = CHUNK_MIN;
        }
        if (chunk > CHUNK_MAX) {
            chunk = CHUNK_MAX;
        }
        t.chunkSize = chunk;
        int count = (int) ((total + chunk - 1) / chunk);
        if (count <= 0) {
            count = 1;
        }
        t.blockCount = count;
        t.blockFlags = new boolean[count];
        t.queue.clear();
        for (int i = 0; i < count; i++) {
            t.queue.offer(i);
        }
    }

    // ------------------------------------------------------------------ worker

    private void work(Task t) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(t.part, "rw");
            if (raf.length() < t.total) {
                raf.setLength(t.total);
            }
        } catch (Exception e) {
            fail(t, "本地文件不可写：" + e.getMessage());
            return;
        }
        try {
            while (!t.abort && !t.paused && t.state == STATE_RUNNING) {
                Channel c = pick(t);
                if (c == null) {
                    // 所有通道暂时不可用，等待冷却或结束
                    if (allDead(t)) {
                        return;
                    }
                    Thread.sleep(400L);
                    continue;
                }
                int bi = take(t);
                if (bi < 0) {
                    return;
                }
                c.active++;
                boolean ok = false;
                try {
                    ok = fetchBlock(t, bi, c, raf);
                } catch (Exception e) {
                    ok = false;
                } finally {
                    c.active--;
                }
                if (ok) {
                    if (t.blockFlags != null && bi < t.blockFlags.length) {
                        t.blockFlags[bi] = true;
                    }
                    int finished = t.doneBlocks.incrementAndGet();
                    if (finished % 4 == 0) {
                        saveMeta(t);
                    }
                    if (finished >= t.blockCount) {
                        return;
                    }
                } else {
                    c.fails++;
                    if (c.fails >= 3) {
                        c.disabled = true;
                    }
                    int left = t.retryBudget;
                    if (left <= 0) {
                        fail(t, "多次重试仍无法完成，请稍后再试");
                        return;
                    }
                    t.retryBudget = left - 1;
                    give(t, bi);
                }
                updateSpeed(t);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            fail(t, "下载异常：" + e.getMessage());
        } finally {
            closeQuietly(raf);
        }
    }

    private boolean allDead(Task t) {
        synchronized (t.channels) {
            for (Channel c : t.channels) {
                if (!c.disabled && c.ranged) {
                    return false;
                }
            }
        }
        return true;
    }

    private Channel pick(Task t) {
        Channel best = null;
        double bestScore = -1D;
        synchronized (t.channels) {
            for (Channel c : t.channels) {
                if (c.disabled || !c.ranged) {
                    continue;
                }
                double score = c.speed / (1D + c.active * 1.6D);
                if (score > bestScore) {
                    bestScore = score;
                    best = c;
                }
            }
        }
        return best;
    }

    private int take(Task t) {
        synchronized (t.queue) {
            if (t.queue.isEmpty()) {
                return -1;
            }
            return t.queue.poll();
        }
    }

    private void give(Task t, int bi) {
        synchronized (t.queue) {
            t.queue.offer(bi);
        }
    }

    private boolean fetchBlock(Task t, int bi, Channel c, RandomAccessFile raf) throws IOException {
        long start = (long) bi * t.chunkSize;
        long end = Math.min(t.total, start + t.chunkSize) - 1L;
        if (start > end) {
            return true;
        }
        long t0 = System.currentTimeMillis();
        long pos = start;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(c.url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", UA);
            if (!c.referer.isEmpty()) {
                conn.setRequestProperty("Referer", c.referer);
            }
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code == 200) {
                c.ranged = false;
                return false;
            }
            if (code != 206) {
                throw new IOException("HTTP " + code);
            }
            raf.seek(start);
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[48 * 1024];
            while (pos <= end && !t.abort && !t.paused) {
                int want = (int) Math.min(buf.length, end - pos + 1L);
                int n = in.read(buf, 0, want);
                if (n <= 0) {
                    break;
                }
                raf.write(buf, 0, n);
                pos += n;
                t.bytesDone.addAndGet(n);
            }
            closeQuietly(in);
            if (pos <= end) {
                t.bytesDone.addAndGet(-(pos - start));
                return false;
            }
            long cost = Math.max(1L, System.currentTimeMillis() - t0);
            double inst = (pos - start) * 1000D / cost;
            c.speed = c.speed <= 0 ? inst : (c.speed * 0.55D + inst * 0.45D);
            return true;
        } catch (IOException e) {
            t.bytesDone.addAndGet(-(pos - start));
            throw e;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void updateSpeed(Task t) {
        long cost = Math.max(1L, System.currentTimeMillis() - t.startedAt);
        t.speed = t.bytesDone.get() * 1000D / cost;
    }

    // ------------------------------------------------------------------ 单连接降级

    private void singleDownload(Task t, Channel c) {
        HttpURLConnection conn = null;
        FileOutputStream fos = null;
        try {
            long already = t.part.exists() ? t.part.length() : 0L;
            if (already >= t.total) {
                finish(t);
                return;
            }
            conn = (HttpURLConnection) new URL(c.url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", UA);
            if (!c.referer.isEmpty()) {
                conn.setRequestProperty("Referer", c.referer);
            }
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (already > 0) {
                conn.setRequestProperty("Range", "bytes=" + already + "-");
            }
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                fail(t, "服务器返回错误 HTTP " + code);
                return;
            }
            if (code == 200) {
                already = 0L;
            }
            fos = new FileOutputStream(t.part, already > 0);
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[64 * 1024];
            long pos = already;
            t.bytesDone.set(already);
            while (!t.abort && !t.paused) {
                int n = in.read(buf);
                if (n <= 0) {
                    break;
                }
                fos.write(buf, 0, n);
                pos += n;
                t.bytesDone.set(pos);
                t.speed = pos * 1000D / Math.max(1L, System.currentTimeMillis() - t.startedAt);
            }
            fos.flush();
            closeQuietly(in);
            if (pos >= t.total) {
                finish(t);
            } else if (t.paused) {
                t.speed = 0D;
                t.state = STATE_PAUSED;
                t.err = "";
            } else {
                fail(t, "连接中断，已下载 " + (pos / 1024L) + " KB，可重新下载续传");
            }
        } catch (Exception e) {
            fail(t, "下载异常：" + e.getMessage());
        } finally {
            closeQuietly(fos);
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------ 收尾

    private void finish(Task t) {
        if (t.state == STATE_DONE || t.state == STATE_FAILED || t.state == STATE_PAUSED) {
            return;
        }
        if (t.paused) {
            saveMeta(t);
            t.speed = 0D;
            t.state = STATE_PAUSED;
            t.err = "";
            return;
        }
        // 单连接模式没有分块标记，按 part 实际长度与总长度比对判定是否下完
        if (t.singleMode && t.blockCount <= 0 && t.total > 0
                && t.part.exists() && t.part.length() >= t.total) {
            t.blockCount = 1;
            t.doneBlocks.set(1);
        }
        if (t.doneBlocks.get() >= t.blockCount && t.blockCount > 0) {
            try {
                if (t.part.exists()) {
                    if (t.target.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        t.target.delete();
                    }
                    //noinspection ResultOfMethodCallIgnored
                    t.part.renameTo(t.target);
                }
                //noinspection ResultOfMethodCallIgnored
                t.meta.delete();
                t.bytesDone.set(t.target.length());
                updateSpeed(t);
                t.state = STATE_DONE;
                t.err = "";
            } catch (Exception e) {
                fail(t, "文件写入失败：" + e.getMessage());
            }
            return;
        }
        if (t.state != STATE_FAILED) {
            fail(t, t.abort ? "已取消下载" : "下载未完成，请重试");
        }
    }

    private void fail(Task t, String msg) {
        t.err = msg;
        t.state = STATE_FAILED;
        saveMeta(t);
    }

    // ------------------------------------------------------------------ 断点续传元数据

    private void saveMeta(Task t) {
        if (t.blockCount <= 0 || t.chunkSize <= 0) {
            return;
        }
        FileOutputStream fos = null;
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("v2;").append(t.total).append(';').append(t.chunkSize)
                    .append(';').append(t.blockCount).append(';');
            for (int i = 0; i < t.blockCount; i++) {
                sb.append(t.blockFlags != null && t.blockFlags[i] ? '1' : '0');
            }
            fos = new FileOutputStream(t.meta, false);
            fos.write(sb.toString().getBytes("UTF-8"));
        } catch (Exception ignored) {
        } finally {
            closeQuietly(fos);
        }
    }

    private void resumeMeta(Task t) {
        if (!t.meta.exists() || !t.part.exists() || t.part.length() < t.total) {
            // 尺寸不匹配则重新开始
            if (t.part.exists() && t.part.length() != t.total) {
                //noinspection ResultOfMethodCallIgnored
                t.part.delete();
            }
            return;
        }
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(t.meta), "UTF-8"));
            String line = br.readLine();
            if (line == null) {
                return;
            }
            String[] p = line.split(";");
            if (p.length < 5 || !"v2".equals(p[0])) {
                return;
            }
            long total = Long.parseLong(p[1]);
            long chunk = Long.parseLong(p[2]);
            int count = Integer.parseInt(p[3]);
            String flags = p[4];
            if (total != t.total || chunk != t.chunkSize || count != t.blockCount
                    || flags.length() < count) {
                return;
            }
            t.blockFlags = new boolean[count];
            synchronized (t.queue) {
                t.queue.clear();
            }
            int done = 0;
            for (int i = 0; i < count; i++) {
                if (flags.charAt(i) == '1') {
                    t.blockFlags[i] = true;
                    done++;
                } else {
                    synchronized (t.queue) {
                        t.queue.offer(i);
                    }
                }
            }
            t.doneBlocks.set(done);
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }
}
