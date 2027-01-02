package com.carstore.market;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;

public class MainActivity extends AppCompatActivity implements NavAdapter.Callback, AppAdapter.Callback {

    private StoreRepository repository;
    private DownloadCenter downloadCenter;
    private InstalledApps installed;

    private StoreModel model = new StoreModel();
    private NavAdapter navAdapter;
    private AppAdapter appAdapter;

    private View navPanel;
    private RecyclerView rvNav;
    private RecyclerView rvApps;
    private TextView tvTitle;
    private TextView tvCount;
    private TextView tvNavFooter;
    private View emptyView;
    private TextView tvEmpty;
    private TextView tvEmptyHint;
    private ImageView btnRefresh;
    private ImageView btnAbout;
    private android.widget.EditText etSearch;
    private ImageView btnClearSearch;
    private GridLayoutManager gridLayoutManager;

    private String currentCategory = "all";
    /** 搜索关键字，非空时列表只显示匹配项，分类侧栏保持原样 */
    private String keyword = "";
    private int lastRvWidth = 0;
    /** 「可更新」页签上次展示的数量，用于判断是否需要重排列表 */
    private int lastUpdatableShown = -1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** 正在解析官方最新直链的条目 key，避免重复点击并发解析 */
    private final java.util.HashSet<String> resolvingKeys = new java.util.HashSet<>();
    /** 已经从安装包里提取过自带图标的条目，避免重复解析 */
    private final java.util.HashSet<String> iconExtracted = new java.util.HashSet<>();
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (appAdapter != null && rvApps != null) {
                autoRetryMirrors();
                extractIconsFromDoneApks();
                // 只刷真正在下载的那一格：整屏重绑会让其它卡片跟着一起闪
                appAdapter.refreshProgress(rvApps);
                if (hasActiveDownload()) {
                    handler.postDelayed(this, 800);
                }
            }
        }
    };

    /** 「可更新」页签计数同步：连续到达的探测结果合并成一次，避免主线程反复查包 */
    private final Runnable updatableSync = this::syncUpdatableTab;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        repository = new StoreRepository(this);
        downloadCenter = new DownloadCenter(this);
        installed = new InstalledApps(this);

        bindViews();
        setupNavWidth();
        setupLists();
        loadManifest(false);
        UpdateChecker.autoCheckIfEnabled(this);
        handler.postDelayed(this::extractIconsFromDoneApks, 1500);
        // 把旧版本落在应用私有目录里的历史安装包平滑迁移到车机公共下载目录
        new Thread(() -> DownloadPaths.migrate(this)).start();
    }

    private void bindViews() {
        navPanel = findViewById(R.id.navPanel);
        rvNav = findViewById(R.id.rvNav);
        rvApps = findViewById(R.id.rvApps);
        tvTitle = findViewById(R.id.tvTitle);
        tvCount = findViewById(R.id.tvCount);
        tvNavFooter = findViewById(R.id.tvNavFooter);
        emptyView = findViewById(R.id.emptyView);
        tvEmpty = findViewById(R.id.tvEmpty);
        tvEmptyHint = findViewById(R.id.tvEmptyHint);
        btnRefresh = findViewById(R.id.btnRefresh);
        btnAbout = findViewById(R.id.btnAbout);
        etSearch = findViewById(R.id.etSearch);
        btnClearSearch = findViewById(R.id.btnClearSearch);
        etSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                keyword = s == null ? "" : s.toString();
                btnClearSearch.setVisibility(keyword.trim().isEmpty() ? View.GONE : View.VISIBLE);
                renderCategory();
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });
        btnClearSearch.setOnClickListener(v -> etSearch.setText(""));
        btnAbout.setOnClickListener(v -> startActivity(new Intent(MainActivity.this, AboutActivity.class)));

        btnRefresh.setOnClickListener(v -> loadManifest(true));
        // 长按刷新按钮：把当前清单导出为可编辑文件，改完点一下刷新即可生效
        btnRefresh.setOnLongClickListener(v -> {
            new Thread(() -> {
                try {
                    final File f = repository.exportExternal();
                    runOnUiThread(() -> Toast.makeText(MainActivity.this,
                            "清单文件：\n" + f.getAbsolutePath() + "\n编辑保存后点刷新生效",
                            Toast.LENGTH_LONG).show());
                } catch (final Exception e) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this,
                            "导出清单失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
            return true;
        });

        final String externalPath = repository.externalFile().getAbsolutePath();
        tvNavFooter.setOnLongClickListener(v -> {
            Toast.makeText(this, "可编辑清单：\n" + externalPath, Toast.LENGTH_LONG).show();
            return true;
        });
    }

    /** 侧栏宽度按屏幕宽度比例计算，适配 1024x600 / 1280x720 / 1920x720 等车机屏 */
    private void setupNavWidth() {
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int navW = Math.round(screenW * 0.21f);
        navW = Math.max(Utils.dp(this, 168), Math.min(navW, Math.round(screenW * 0.30f)));
        ViewGroup.LayoutParams lp = navPanel.getLayoutParams();
        lp.width = navW;
        navPanel.setLayoutParams(lp);
    }

    private void setupLists() {
        navAdapter = new NavAdapter(this);
        rvNav.setLayoutManager(new LinearLayoutManager(this));
        rvNav.setAdapter(navAdapter);
        rvNav.setHasFixedSize(false);

        appAdapter = new AppAdapter(this, downloadCenter, installed, this);
        gridLayoutManager = new GridLayoutManager(this, 4);
        rvApps.setLayoutManager(gridLayoutManager);
        rvApps.setAdapter(appAdapter);
        rvApps.addItemDecoration(new GridSpaceDecoration(Utils.dp(this, 12)));
        rvApps.setHasFixedSize(false);
        rvApps.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l;
            if (w > 0 && Math.abs(w - lastRvWidth) > Utils.dp(this, 8)) {
                lastRvWidth = w;
                int span = computeSpanCount(w);
                if (span != gridLayoutManager.getSpanCount()) {
                    gridLayoutManager.setSpanCount(span);
                }
            }
        });
    }

    private int computeSpanCount(int widthPx) {
        int minCard = Utils.dp(this, 196);
        int gap = Utils.dp(this, 12);
        int n = (widthPx + gap) / (minCard + gap);
        return Math.max(2, Math.min(5, n));
    }

    /** 加载清单：forceNet 为 true 时优先从在线地址拉取 */
    private void loadManifest(final boolean forceNet) {
        btnRefresh.setEnabled(false);
        new Thread(() -> {
            StoreModel loaded = null;
            String error = null;
            try {
                if (forceNet) {
                    StoreModel local;
                    try {
                        local = repository.load();
                    } catch (Exception e) {
                        local = new StoreModel();
                    }
                    String url = local.manifestUrl;
                    if (!Utils.isEmpty(url)) {
                        try {
                            loaded = repository.refresh(url);
                        } catch (Exception e) {
                            error = "在线清单获取失败：" + e.getMessage();
                        }
                    }
                }
                if (loaded == null) {
                    loaded = repository.load();
                }
            } catch (Exception e) {
                error = "清单解析失败：" + e.getMessage();
            }
            final StoreModel result = loaded;
            final String errMsg = error;
            handler.post(() -> {
                btnRefresh.setEnabled(true);
                if (result != null) {
                    applyModel(result);
                }
                if (errMsg != null) {
                    Toast.makeText(this, errMsg, Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private void applyModel(StoreModel result) {
        model = result;
        if (Utils.isEmpty(model.title)) {
            model.title = getString(R.string.app_name);
        }
        setTitle(model.title);
        if (!NavAdapter.CATEGORY_UPDATES.equals(currentCategory) && model.categoryOf(currentCategory) == null) {
            currentCategory = model.categoryOf("all") != null ? "all"
                    : (model.categories.isEmpty() ? "all" : model.categories.get(0).id);
        }
        navAdapter.submit(model);
        navAdapter.setSelected(currentCategory);
        lastUpdatableShown = -1;
        renderCategory();
        syncUpdatableTab();
        prefetchVersions();
    }

    /**
     * 加载完成后逐条向官方渠道探测最新版本，探测结果进 VersionProbe 缓存，
     * 列表与详情页只显示在线版本，探测不到时不显示版本号，不做清单兜底。
     */
    private void prefetchVersions() {
        if (model == null || model.apps.isEmpty()) {
            return;
        }
        final java.util.List<StoreModel.AppEntry> snapshot = new java.util.ArrayList<>(model.apps);
        // 本机已安装的条目优先探测：用户最关心的是「这个能不能更新」，先点亮这批；
        // 全部条目并发探测（4 路），避免逐条串行时首屏长时间只显示「下载」
        final java.util.List<StoreModel.AppEntry> installedFirst = new java.util.ArrayList<>();
        final java.util.List<StoreModel.AppEntry> others = new java.util.ArrayList<>();
        for (StoreModel.AppEntry e : snapshot) {
            if (e == null || !Utils.isEmpty(e.action)) {
                continue;
            }
            boolean installedNow = false;
            try {
                InstalledApps.Info info = installed.query(e.packageName);
                installedNow = info != null && info.installed;
            } catch (Exception ignored) {
            }
            if (installedNow) {
                installedFirst.add(e);
            } else {
                others.add(e);
            }
        }
        final java.util.List<StoreModel.AppEntry> ordered = new java.util.ArrayList<>();
        ordered.addAll(installedFirst);
        ordered.addAll(others);
        if (ordered.isEmpty()) {
            return;
        }
        final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(4);
        final java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(ordered.size());
        final java.util.concurrent.atomic.AtomicBoolean updatableNotified =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        for (final StoreModel.AppEntry e : ordered) {
            pool.execute(() -> {
                try {
                    VersionProbe.Result r = VersionProbe.probe(e);
                    if (r != null && r.isOk()) {
                        // 列表与详情统一读该缓存，预取结果必须落缓存，否则列表读不到最新版本
                        VersionProbe.remember(MainActivity.this, e, r);
                        handler.post(() -> {
                            if (appAdapter != null) {
                                appAdapter.refreshVisible(rvApps);
                            }
                            // 探测出可更新就同步侧栏「可更新」页签的计数与列表
                            scheduleUpdatableSync();
                        });
                    }
                } catch (Exception ex) {
                    android.util.Log.w("Prefetch", "probe error " + e.packageName + " " + ex);
                } finally {
                    if (left.decrementAndGet() == 0) {
                        pool.shutdown();
                        if (updatableNotified.compareAndSet(false, true)) {
                            notifyUpdatable(snapshot);
                        }
                    }
                }
            });
        }
    }

    /** 版本预取收尾：统计已安装应用里有多少个能升级，给一次汇总提示 */
    private void notifyUpdatable(final java.util.List<StoreModel.AppEntry> list) {
        int count = 0;
        for (StoreModel.AppEntry e : list) {
            if (e == null || Utils.isEmpty(e.packageName)) {
                continue;
            }
            try {
                InstalledApps.Info info = installed.query(e.packageName);
                if (!info.installed) {
                    continue;
                }
                String latest = Utils.cleanVersion(VersionProbe.probedVersion(this, e));
                String local = Utils.cleanVersion(info.versionName);
                if (!latest.isEmpty() && !local.isEmpty() && Utils.compareVersion(latest, local) > 0) {
                    count++;
                } else if (e.versionCode > 0 && info.versionCode > 0 && info.versionCode < e.versionCode) {
                    count++;
                }
            } catch (Exception ignored) {
            }
        }
        final int total = count;
        if (total > 0) {
            handler.post(() -> Toast.makeText(this, "检测到 " + total + " 个已安装应用有新版本，卡片上点『更新』即可升级", Toast.LENGTH_LONG).show());
        }
    }

    /** 下载完成的安装包就地解出软件自带图标，卡片不再退化成首字母块 */
    private void extractIconsFromDoneApks() {
        if (model == null || model.apps.isEmpty()) {
            return;
        }
        final java.util.List<StoreModel.AppEntry> changed = new java.util.ArrayList<>();
        for (StoreModel.AppEntry e : model.apps) {
            String key = e.key();
            if (iconExtracted.contains(key)) {
                continue;
            }
            long id = downloadCenter.downloadIdOf(key);
            int[] st = downloadCenter.statusOf(id);
            if (st == null || st.length == 0 || st[0] != DownloadCenter.STATE_DONE) {
                continue;
            }
            File apk = downloadCenter.apkFileOf(id);
            if (apk == null || !apk.isFile()) {
                continue;
            }
            iconExtracted.add(key);
            IconStore.get(this).putFromApk(e, apk);
            changed.add(e);
        }
        if (!changed.isEmpty() && appAdapter != null) {
            // 只重绑图标更新过的那几格，其余卡片保持原样
            handler.postDelayed(() -> {
                if (appAdapter == null) {
                    return;
                }
                for (StoreModel.AppEntry one : changed) {
                    appAdapter.refreshIcon(one);
                }
            }, 1200);
        }
    }

    /**
     * 当前存在可用更新的应用：已安装，且线上探测到的版本高于本机版本。
     * 与卡片按钮的状态判定保持一致，避免「可更新」页签与卡片上的「更新」各说各话。
     */
    private java.util.List<StoreModel.AppEntry> updatableApps() {
        java.util.List<StoreModel.AppEntry> result = new java.util.ArrayList<>();
        if (model == null || model.apps.isEmpty()) {
            return result;
        }
        for (StoreModel.AppEntry e : model.apps) {
            if (isUpdatable(e)) {
                result.add(e);
            }
        }
        return result;
    }

    private int countUpdatable() {
        return updatableApps().size();
    }

    private boolean isUpdatable(StoreModel.AppEntry e) {
        if (e == null || !Utils.isEmpty(e.action) || Utils.isEmpty(e.packageName)) {
            return false;
        }
        try {
            InstalledApps.Info info = installed.query(e.packageName);
            if (info == null || !info.installed) {
                return false;
            }
            String latest = Utils.cleanVersion(VersionProbe.probedVersion(this, e));
            String local = Utils.cleanVersion(info.versionName);
            return !latest.isEmpty() && !local.isEmpty() && Utils.compareVersion(latest, local) > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    /** 合并短时间内的多次探测结果，只做一次页签同步 */
    private void scheduleUpdatableSync() {
        handler.removeCallbacks(updatableSync);
        handler.postDelayed(updatableSync, 300);
    }

    /** 版本探测结果变化后同步「可更新」页签：数量实时跟随，停留在该页签时重排列表 */
    private void syncUpdatableTab() {
        if (navAdapter == null || model == null) {
            return;
        }
        int total = countUpdatable();
        navAdapter.setUpdatableCount(total);
        if (NavAdapter.CATEGORY_UPDATES.equals(currentCategory) && total != lastUpdatableShown) {
            renderCategory();
        }
    }

    private void renderCategory() {
        final boolean updatesTab = NavAdapter.CATEGORY_UPDATES.equals(currentCategory);
        String title;
        java.util.List<StoreModel.AppEntry> list;
        if (updatesTab) {
            // 「可更新」是内置页签，数据来自实时版本探测结果而非清单分类
            title = getString(R.string.nav_updates);
            list = updatableApps();
            lastUpdatableShown = list.size();
        } else {
            StoreModel.Category c = model.categoryOf(currentCategory);
            title = c == null ? "全部" : c.name;
            list = model.appsOf(currentCategory);
        }
        if (navAdapter != null) {
            navAdapter.setUpdatableCount(updatesTab ? list.size() : countUpdatable());
        }
        final String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        if (!kw.isEmpty()) {
            java.util.List<StoreModel.AppEntry> filtered = new java.util.ArrayList<>();
            for (StoreModel.AppEntry e : list) {
                if (matchesKeyword(e, kw)) {
                    filtered.add(e);
                }
            }
            list = filtered;
            title = "搜索：" + keyword.trim();
        }
        tvTitle.setText(title);
        tvCount.setText(getString(R.string.count_format, list.size()));
        appAdapter.submit(list);
        boolean empty = list.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        rvApps.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (empty) {
            if (!kw.isEmpty()) {
                tvEmpty.setText(R.string.search_empty);
                tvEmptyHint.setText(R.string.search_empty_hint);
            } else if (updatesTab) {
                tvEmpty.setText(R.string.updates_empty);
                tvEmptyHint.setText(R.string.updates_empty_hint);
            } else {
                tvEmpty.setText(R.string.empty_title);
                tvEmptyHint.setText(R.string.empty_hint);
            }
        }
        rvApps.scrollToPosition(0);
    }

    /** 关键字匹配：应用名、包名、简介、开发者任一命中即可 */
    private boolean matchesKeyword(StoreModel.AppEntry e, String kw) {
        return containsIgnoreCase(e.name, kw)
                || containsIgnoreCase(e.packageName, kw)
                || containsIgnoreCase(e.summary, kw)
                || containsIgnoreCase(e.developer, kw);
    }

    private static boolean containsIgnoreCase(String src, String kw) {
        return src != null && src.toLowerCase().contains(kw);
    }

    @Override
    public void onCategorySelected(StoreModel.Category category) {
        currentCategory = category.id;
        renderCategory();
    }

    @Override
    public void onOpenDetail(StoreModel.AppEntry entry) {
        if (entry != null && !Utils.isEmpty(entry.action)) {
            openBuiltin(entry);
            return;
        }
        // 点条目本体：进软件简介页，页内可看实时版本并直接下载
        AppDetailActivity.open(this, entry);
    }

    /** 内置功能入口：文件互传等不下载的应用 */
    private void openBuiltin(StoreModel.AppEntry entry) {
        String act = entry.action == null ? "" : entry.action.trim();
        if ("file_share".equals(act)) {
            startActivity(new Intent(this, FileShareActivity.class));
            return;
        }
        if ("apk_manager".equals(act) || "clean_cache".equals(act)) {
            startActivity(new Intent(this, ApkManagerActivity.class));
            return;
        }
        if ("tools".equals(act)) {
            startActivity(new Intent(this, ToolsActivity.class));
            return;
        }
        if ("app_manager".equals(act)) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "无法打开应用管理", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        Toast.makeText(this, "该功能暂未开放", Toast.LENGTH_SHORT).show();
    }

    /** 长按下载按钮确认取消 */
    @Override
    public void onCancelConfirm(final StoreModel.AppEntry entry) {
        if (entry == null) {
            return;
        }
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("取消下载")
                .setMessage("确定取消《" + entry.name + "》的下载？已下载的分块会被丢弃。")
                .setNegativeButton("继续下载", null)
                .setPositiveButton("取消下载", (d, w) -> {
                    downloadCenter.cancel(entry.key());
                    Toast.makeText(this, "已取消下载", Toast.LENGTH_SHORT).show();
                    appAdapter.refreshEntry(entry);
                })
                .show();
    }

    @Override
    public void onAction(StoreModel.AppEntry entry, int state) {
        switch (state) {
            case AppAdapter.S_OPEN:
                if (!Utils.isEmpty(entry.action)) {
                    openBuiltin(entry);
                    break;
                }
                InstalledApps.Info info = installed.query(entry.packageName);
                if (info.installed) {
                    ApkInstaller.openApp(this, entry.packageName);
                    Toast.makeText(this, "正在打开 " + entry.name, Toast.LENGTH_SHORT).show();
                } else {
                    installed.invalidate();
                    appAdapter.refreshEntry(entry);
                }
                break;
            case AppAdapter.S_PROGRESS:
                // 下载中再点一次是暂停，取消下载走长按
                if (downloadCenter.pause(entry.key())) {
                    Toast.makeText(this, "已暂停 " + entry.name + "，点击可继续", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "暂停失败，请长按取消后重试", Toast.LENGTH_SHORT).show();
                }
                appAdapter.refreshEntry(entry);
                break;
            case AppAdapter.S_PAUSED:
                if (downloadCenter.resume(entry.key())) {
                    Toast.makeText(this, "继续下载 " + entry.name, Toast.LENGTH_SHORT).show();
                    handler.removeCallbacks(progressTick);
                    handler.postDelayed(progressTick, 500);
                }
                appAdapter.refreshEntry(entry);
                break;
            case AppAdapter.S_INSTALL:
                installApk(entry);
                break;
            case AppAdapter.S_RETRY:
                downloadCenter.cancel(entry.key());
                startDownload(entry);
                break;
            case AppAdapter.S_PAGE:
                if (entry.hasResolver()) {
                    startDownload(entry);
                } else if (!Utils.isEmpty(entry.url)) {
                    ApkInstaller.openUrl(this, entry.url);
                } else if (!Utils.isEmpty(entry.homepage)) {
                    ApkInstaller.openUrl(this, entry.homepage);
                } else {
                    Toast.makeText(this, "该应用暂未配置可用地址", Toast.LENGTH_SHORT).show();
                }
                break;
            case AppAdapter.S_UPDATE:
                // 更新前再核一次版本：线上不高于本机时绝不下载、也绝不弹起已装应用
                if (!updateStillWorthIt(entry)) {
                    break;
                }
                startDownload(entry);
                break;
            case AppAdapter.S_DOWNLOAD:
            default:
                startDownload(entry);
                break;
        }
    }

    /**
     * 「更新」动作的二次校验。
     * 列表按钮可能来自上一轮探测或旧缓存，真点下去时本机版本可能已经更高；
     * 此时既不下发下载，也不做任何跳转（曾经会直接打开车机上已装的同名应用）。
     *
     * @return true 表示线上版本确实高于本机，可以继续走下载安装
     */
    private boolean updateStillWorthIt(StoreModel.AppEntry entry) {
        InstalledApps.Info info = installed.query(entry.packageName);
        if (info == null || !info.installed) {
            return true;
        }
        String local = Utils.cleanVersion(info.versionName);
        if (Utils.isEmpty(local)) {
            return true;
        }
        String latest = Utils.cleanVersion(VersionProbe.probedVersion(this, entry));
        if (Utils.isEmpty(latest)) {
            // 线上版本未知时不能假设可更新，保持「打开」语义
            Toast.makeText(this, "暂未取到官方版本，请稍后重试", Toast.LENGTH_SHORT).show();
            installed.invalidate();
            appAdapter.refreshEntry(entry);
            return false;
        }
        if (Utils.compareVersion(latest, local) > 0) {
            return true;
        }
        Toast.makeText(this,
                "车机已装 v" + local + "，不低于官方发布 v" + latest + "，无需更新",
                Toast.LENGTH_LONG).show();
        installed.invalidate();
        appAdapter.refreshEntry(entry);
        return false;
    }

    /**
     * 发起下载：配置了 resolveUrl 的条目先在后台线程解析官方最新直链，
     * 解析成功用解析结果，失败回退到条目原有 url，两者都无则打开 homepage。
     */
    private void startDownload(final StoreModel.AppEntry entry) {
        if (!entry.hasResolver()) {
            startWithUrl(entry, entry.url);
            return;
        }
        final String key = entry.key();
        if (!resolvingKeys.add(key)) {
            return;
        }
        Toast.makeText(this, "正在获取 " + entry.name + " 官方最新地址…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final LinkResolver.Result result = LinkResolver.resolveDetailed(entry);
            handler.post(() -> {
                resolvingKeys.remove(key);
                String resolved = (result != null && result.isOk()) ? result.url.trim() : "";
                if (!resolved.isEmpty()) {
                    startWithUrl(entry, resolved);
                    return;
                }
                if (entry.isDirectApk()) {
                    startWithUrl(entry, entry.url);
                    return;
                }
                String page = !Utils.isEmpty(entry.homepage) ? entry.homepage : entry.url;
                if (!Utils.isEmpty(page)) {
                    Toast.makeText(this, "未取到最新直链，已打开官方下载页", Toast.LENGTH_SHORT).show();
                    ApkInstaller.openUrl(this, page);
                } else {
                    Toast.makeText(this, "获取官方下载地址失败", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private void startWithUrl(StoreModel.AppEntry entry, String url) {
        if (Utils.isEmpty(url)) {
            Toast.makeText(this, "没有可用的下载地址", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            long dlId = downloadCenter.start(entry, url);
            probeTotalAsync(dlId, url);
            Toast.makeText(this, "开始下载 " + entry.name, Toast.LENGTH_SHORT).show();
            // 只刷发起下载的这一格，别的格子保持静止（只点一个更新不该带动整排动画）
            appAdapter.refreshEntry(entry);
            handler.removeCallbacks(progressTick);
            handler.postDelayed(progressTick, 500);
        } catch (Exception e) {
            Toast.makeText(this, "下载发起失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 后台 HEAD 探测安装包长度，补上 DownloadManager 拿不到的进度分母 */
    private void probeTotalAsync(final long downloadId, final String url) {
        if (downloadId <= 0 || Utils.isEmpty(url)) {
            return;
        }
        new Thread(() -> {
            long len = DownloadCenter.probeLength(url);
            if (len > 0) {
                downloadCenter.setProbedTotal(downloadId, len);
                handler.post(() -> {
                    if (appAdapter != null) {
                        appAdapter.refreshProgress(rvApps);
                    }
                });
            }
        }).start();
    }

    private void installApk(StoreModel.AppEntry entry) {
        long id = downloadCenter.downloadIdOf(entry.key());
        int[] st = downloadCenter.statusOf(id);
        if (st[0] != DownloadCenter.STATE_DONE) {
            Toast.makeText(this, "安装包未就绪", Toast.LENGTH_SHORT).show();
            return;
        }
        File apk = downloadCenter.apkFileOf(id);
        if (apk == null || !apk.isFile()) {
            Toast.makeText(this, "安装包已不存在，请重新下载", Toast.LENGTH_SHORT).show();
            downloadCenter.clear(entry.key());
            appAdapter.refreshEntry(entry);
            return;
        }
        // 落地的安装包可能本来就比车机已装版本旧（官方渠道包滞后）：直接拦下，避免降级安装或跳到已装应用
        InstalledApps.Info before = installed.query(entry.packageName);
        if (before != null && before.installed) {
            String local = Utils.cleanVersion(before.versionName);
            String target = Utils.cleanVersion(VersionProbe.probedVersion(this, entry));
            if (Utils.isEmpty(target)) {
                target = Utils.cleanVersion(entry.version);
            }
            if (!local.isEmpty() && !target.isEmpty() && Utils.compareVersion(target, local) <= 0) {
                Toast.makeText(this,
                        "安装包 v" + target + " 不高于车机已装 v" + local + "，已取消安装",
                        Toast.LENGTH_LONG).show();
                downloadCenter.clear(entry.key());
                appAdapter.refreshEntry(entry);
                return;
            }
        }
        if (!ApkInstaller.canInstall(this)) {
            Toast.makeText(this, "请允许本应用安装未知来源应用", Toast.LENGTH_LONG).show();
            ApkInstaller.requestInstallPermission(this);
            return;
        }
        try {
            ApkInstaller.install(this, apk);
        } catch (Exception e) {
            Toast.makeText(this, "安装失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 任一通道失败时自动切换到下一个加速镜像重试 */
    private void autoRetryMirrors() {
        if (model == null) {
            return;
        }
        java.util.List<StoreModel.AppEntry> changed = new java.util.ArrayList<>();
        for (StoreModel.AppEntry e : model.apps) {
            long id = downloadCenter.downloadIdOf(e.key());
            if (id <= 0) {
                continue;
            }
            int[] st = downloadCenter.statusOf(id);
            if (st[0] == DownloadCenter.STATE_FAILED && downloadCenter.canRetryMirror(e.key())) {
                long next = downloadCenter.retryNextMirror(e);
                if (next > 0) {
                    changed.add(e);
                    Toast.makeText(this, e.name + " 下载失败，已切换加速通道重试",
                            Toast.LENGTH_SHORT).show();
                    handler.removeCallbacks(progressTick);
                    handler.postDelayed(progressTick, 800);
                }
            }
        }
        // 只重绑被重试的那几格，其余卡片不跟着刷新
        if (appAdapter != null) {
            for (StoreModel.AppEntry one : changed) {
                appAdapter.refreshEntry(one);
            }
        }
    }

    private boolean hasActiveDownload() {
        if (model == null) {
            return false;
        }
        for (StoreModel.AppEntry e : model.apps) {
            long id = downloadCenter.downloadIdOf(e.key());
            if (id > 0) {
                int[] st = downloadCenter.statusOf(id);
                if (st[0] == DownloadCenter.STATE_RUNNING
                        || (st[0] == DownloadCenter.STATE_FAILED && downloadCenter.canRetryMirror(e.key()))) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (installed != null) {
            installed.invalidate();
        }
        if (appAdapter != null) {
            appAdapter.notifyDataSetChanged();
            // 装完回来自动刷新，「可更新」页签的数量要跟着降下来
            syncUpdatableTab();
            handler.removeCallbacks(progressTick);
            if (hasActiveDownload()) {
                handler.postDelayed(progressTick, 500);
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(progressTick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
    }
}
