package com.carstore.market;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 应用详情页：从列表点条目进入，展示自带图标、官方实时版本号与软件简介，
 * 并且在这个页面里就能直接下载 / 安装 / 打开，不用退回列表。
 */
public class AppDetailActivity extends Activity implements AppActions.Callback {

    public static final String EXTRA_ENTRY = "entry";

    private StoreModel.AppEntry entry;
    private DownloadCenter downloadCenter;
    private InstalledApps installed;
    /** 已经提示过失败原因的 downloadId，避免 800ms 轮询反复弹 Toast */
    private long lastFailedShown = -1L;

    private ImageView ivIcon;
    private TextView tvLetter;
    private TextView tvName;
    private TextView tvTag;
    private TextView tvDeveloper;
    private TextView tvPackage;
    private TextView tvVersion;
    private TextView tvVersionState;
    private TextView tvSize;
    private TextView tvSource;
    private TextView tvSummary;
    private TextView tvDesc;
    private Button btnAction;
    private Button btnPage;
    /** 下载中铺在按钮底层的进度条 */
    private ProgressBar pbAction;
    /** 当前按钮是否处于进度条形态，避免 800ms 轮询反复重建背景 */
    private boolean progressMode = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean probing = false;

    /** 定时刷新下载进度 */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshAction();
            handler.postDelayed(this, 800);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_app_detail);

        Object extra = getIntent() == null ? null : getIntent().getSerializableExtra(EXTRA_ENTRY);
        if (extra instanceof StoreModel.AppEntry) {
            entry = (StoreModel.AppEntry) extra;
        }
        if (entry == null) {
            Toast.makeText(this, "应用信息缺失", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        downloadCenter = new DownloadCenter(this);
        installed = new InstalledApps(this);

        ivIcon = findViewById(R.id.ivIcon);
        tvLetter = findViewById(R.id.tvLetter);
        tvName = findViewById(R.id.tvName);
        tvTag = findViewById(R.id.tvTag);
        tvDeveloper = findViewById(R.id.tvDeveloper);
        tvPackage = findViewById(R.id.tvPackage);
        tvVersion = findViewById(R.id.tvVersion);
        tvVersionState = findViewById(R.id.tvVersionState);
        tvSize = findViewById(R.id.tvSize);
        tvSource = findViewById(R.id.tvSource);
        tvSummary = findViewById(R.id.tvSummary);
        tvDesc = findViewById(R.id.tvDesc);
        btnAction = findViewById(R.id.btnAction);
        btnPage = findViewById(R.id.btnPage);
        pbAction = findViewById(R.id.pbAction);

        ImageButton back = findViewById(R.id.btnBack);
        back.setOnClickListener(v -> finish());

        bindHeader();
        bindInfo();

        btnAction.setOnClickListener(v -> onActionClick());
        btnAction.setOnLongClickListener(v -> {
            long id = entry == null ? -1L : downloadCenter.downloadIdOf(entry.key());
            int[] st = id > 0 ? downloadCenter.statusOf(id) : null;
            if (st != null && (st[0] == DownloadCenter.STATE_RUNNING
                    || st[0] == DownloadCenter.STATE_PAUSED)) {
                confirmCancel();
                return true;
            }
            return false;
        });
        btnPage.setOnClickListener(v -> {
            String page = !Utils.isEmpty(entry.homepage) ? entry.homepage : entry.url;
            if (Utils.isEmpty(page)) {
                Toast.makeText(this, "该应用没有配置官方地址", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                ApkInstaller.openUrl(this, page);
            } catch (Exception e) {
                Toast.makeText(this, "打不开官方页面：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        refreshAction();
        probeVersion();
    }

    @Override
    protected void onResume() {
        super.onResume();
        installed.invalidate();
        refreshAction();
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 800);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    // ------------------------------------------------------------ 界面

    private void bindHeader() {
        tvName.setText(entry.name == null ? "" : entry.name);

        if (!Utils.isEmpty(entry.tag)) {
            tvTag.setText(entry.tag.trim());
            tvTag.setVisibility(View.VISIBLE);
        } else {
            tvTag.setVisibility(View.GONE);
        }

        if (!Utils.isEmpty(entry.developer)) {
            tvDeveloper.setText(entry.developer.trim());
            tvDeveloper.setVisibility(View.VISIBLE);
        } else {
            tvDeveloper.setVisibility(View.GONE);
        }

        if (!Utils.isEmpty(entry.packageName)) {
            tvPackage.setText(entry.packageName.trim());
            tvPackage.setVisibility(View.VISIBLE);
        } else {
            tvPackage.setVisibility(View.GONE);
        }

        // 图标：已安装取系统图标，其次随包内置图标，最后网络图与品牌渐变首字母
        tvLetter.setVisibility(View.GONE);
        ivIcon.setVisibility(View.VISIBLE);
        BrandBadge.apply(tvLetter, entry);
        IconStore.get(this).bind(entry, ivIcon, () -> {
            ivIcon.setVisibility(View.GONE);
            tvLetter.setVisibility(View.VISIBLE);
        });
    }

    private void bindInfo() {
        // 版本号只展示真实数据：先用本机已装版本占位，探测到线上版本后再刷新
        String installedVer = Utils.cleanVersion(AppActions.installedVersion(this, entry.packageName));
        tvVersion.setText(installedVer.isEmpty() ? "—" : "v" + installedVer);
        tvSize.setText(Utils.isEmpty(entry.size) ? "—" : entry.size);

        String source;
        if (entry.hasResolver()) {
            boolean github = entry.resolveUrl != null && entry.resolveUrl.toLowerCase().contains("github");
            source = github ? "官方发布页（实时解析）" : "官方渠道（实时解析）";
        } else if (entry.isDirectApk()) {
            source = "官方直链";
        } else {
            source = "官方下载页";
        }
        tvSource.setText(source);

        if (!Utils.isEmpty(entry.summary)) {
            tvSummary.setText(entry.summary.trim());
            tvSummary.setVisibility(View.VISIBLE);
        } else {
            tvSummary.setVisibility(View.GONE);
        }

        if (!Utils.isEmpty(entry.desc)) {
            tvDesc.setText(entry.desc.trim().replace("\\n", "\n"));
            tvDesc.setVisibility(View.VISIBLE);
        } else {
            tvDesc.setVisibility(View.GONE);
        }

        String page = !Utils.isEmpty(entry.homepage) ? entry.homepage : entry.url;
        btnPage.setVisibility(Utils.isEmpty(page) ? View.GONE : View.VISIBLE);
    }

    /** 去官方渠道取最新版本号，取到后覆盖显示 */
    private void probeVersion() {
        if (probing) {
            return;
        }
        VersionProbe.Result cached = VersionProbe.cached(this, entry);
        if (cached != null && cached.isOk()) {
            applyVersion(cached);
            return;
        }
        // 静态直链：版本号直接从当前下载地址里解析，链接一更新版本立刻跟着变
        if (!entry.hasResolver()) {
            String fromUrl = Utils.cleanVersion(VersionProbe.versionFromUrl(entry.url));
            if (!fromUrl.isEmpty()) {
                applyVersion(new VersionProbe.Result(fromUrl, "官方直链", entry.url));
                return;
            }
        }
        probing = true;
        tvVersionState.setText("检测中…");
        VersionProbe.probeAsync(this, entry, result -> {
            probing = false;
            if (isFinishing()) {
                return;
            }
            if (result != null && result.isOk()) {
                applyVersion(result);
            } else {
                String localVer = Utils.cleanVersion(AppActions.installedVersion(this, entry.packageName));
                tvVersion.setText(localVer.isEmpty() ? "—" : "v" + localVer);
                tvVersionState.setText(localVer.isEmpty() ? "暂未取到" : "本机版本 · 线上版本暂未取到");
                refreshAction();
            }
        });
    }

    private void applyVersion(VersionProbe.Result result) {
        String probed = Utils.cleanVersion(result.version);
        if (probed.isEmpty()) {
            String localVer = Utils.cleanVersion(AppActions.installedVersion(this, entry.packageName));
            tvVersion.setText(localVer.isEmpty() ? "—" : "v" + localVer);
            tvVersionState.setText(localVer.isEmpty() ? "暂未取到" : "本机版本 · 线上版本暂未取到");
            return;
        }
        tvVersion.setText("v" + probed);
        String label;
        // 本机已装版本与线上最新版本分开呈现：低于最新时明确标出旧版本，按钮转「更新」
        String local = Utils.cleanVersion(AppActions.installedVersion(this, entry.packageName));
        String sourceLabel = Utils.isEmpty(result.source) ? "官方" : result.source;
        if (!local.isEmpty() && Utils.compareVersion(probed, local) > 0) {
            label = "可更新 · 本机 v" + local + " · 线上 v" + probed;
        } else if (!local.isEmpty() && Utils.compareVersion(probed, local) < 0) {
            label = "本机 v" + local + " · " + sourceLabel + "发布 v" + probed + "（低于本机）";
        } else if (!local.isEmpty()) {
            label = "本机 v" + local + " · 已是最新（" + sourceLabel + "）";
        } else {
            label = sourceLabel + "发布 v" + probed;
        }
        tvVersionState.setText(label);
        // 版本确认后同步刷新操作按钮，本机低于线上时按钮转「更新」
        refreshAction();
    }

    /** 下载中：按钮变进度条形态——进度铺在底层，按钮仍整块可点，点击逻辑不变 */
    private void showProgress(int percent) {
        if (pbAction == null || btnAction == null) {
            return;
        }
        if (pbAction.getVisibility() != View.VISIBLE) {
            pbAction.setVisibility(View.VISIBLE);
        }
        pbAction.setProgress(Math.max(0, Math.min(100, percent)));
        if (!progressMode) {
            progressMode = true;
            // 透明底让进度条透出来；文字改深色，保证在浅色轨道与主色填充上都看得清
            btnAction.setBackgroundResource(R.drawable.bg_btn_plain);
            btnAction.setTextColor(getResources().getColor(R.color.text_primary));
        }
    }

    /** 非下载态：恢复主色实心按钮 */
    private void hideProgress() {
        if (pbAction == null || btnAction == null) {
            return;
        }
        if (!progressMode) {
            return;
        }
        progressMode = false;
        pbAction.setProgress(0);
        pbAction.setVisibility(View.GONE);
        btnAction.setBackgroundResource(R.drawable.bg_btn_primary);
        btnAction.setTextColor(getResources().getColor(R.color.text_on_accent));
    }

    /** 根据下载 / 安装状态刷新主按钮 */
    private void refreshAction() {
        if (entry == null || btnAction == null) {
            return;
        }
        long id = downloadCenter.downloadIdOf(entry.key());
        int[] st = id > 0 ? downloadCenter.statusOf(id) : null;

        if (st != null && st[0] == DownloadCenter.STATE_RUNNING) {
            btnAction.setEnabled(true);
            // 服务器不给 Content-Length 时算不出百分比，改成展示已下载体积，避免出现 -1%
            int ch = downloadCenter.idmChannels(id);
            String suffix = ch > 1 ? (" · " + ch + " 通道") : "";
            showProgress(st[1]);
            btnAction.setText(st[1] >= 0 ? ("下载中 " + st[1] + "%" + suffix)
                    : ("下载中 " + Utils.fileSize(st[2])));
            return;
        }
        if (st != null && st[0] == DownloadCenter.STATE_PAUSED) {
            btnAction.setEnabled(true);
            showProgress(st[1]);
            btnAction.setText(st[1] >= 0 ? ("已暂停 " + st[1] + "% · 点击继续") : "已暂停 · 点击继续");
            return;
        }
        if (st != null && st[0] == DownloadCenter.STATE_DONE) {
            btnAction.setEnabled(true);
            hideProgress();
            btnAction.setText("安装");
            return;
        }
        if (st != null && st[0] == DownloadCenter.STATE_FAILED) {
            btnAction.setEnabled(true);
            hideProgress();
            btnAction.setText("重新下载");
            // 失败时把系统下载器给出的原因说清楚，避免只看到 0% 后跳到「重新下载」
            if (id != lastFailedShown) {
                lastFailedShown = id;
                String why = downloadCenter.failureReason(id);
                if (!Utils.isEmpty(why)) {
                    Toast.makeText(this, "下载失败：" + why, Toast.LENGTH_LONG).show();
                }
            }
            return;
        }

        hideProgress();
        InstalledApps.Info info = installed.query(entry.packageName);
        if (info != null && info.installed) {
            String local = info.versionName == null ? "" : info.versionName;
            // 版本比较同样只以在线检测结果为准，取不到时按「打开」处理
            String latest = Utils.cleanVersion(VersionProbe.probedVersion(this, entry));
            if (!latest.isEmpty() && !Utils.isEmpty(local)
                    && Utils.compareVersion(latest, local) > 0) {
                btnAction.setText("更新");
            } else {
                btnAction.setText("打开");
            }
            btnAction.setEnabled(true);
            return;
        }

        btnAction.setEnabled(entry.canDownload());
        btnAction.setText(entry.canDownload() ? "下载" : "前往官网");
    }

    /** 长按下载按钮确认取消下载 */
    private void confirmCancel() {
        if (entry == null) {
            return;
        }
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("取消下载")
                .setMessage("确定取消《" + entry.name + "》的下载？已下载的分块会被丢弃。")
                .setNegativeButton("继续下载", null)
                .setPositiveButton("取消下载", (d, w) -> {
                    AppActions.cancel(this, downloadCenter, entry, this);
                    refreshAction();
                })
                .show();
    }

    private void onActionClick() {
        if (entry == null) {
            return;
        }
        long id = downloadCenter.downloadIdOf(entry.key());
        int[] st = id > 0 ? downloadCenter.statusOf(id) : null;

        if (st != null && st[0] == DownloadCenter.STATE_RUNNING) {
            if (downloadCenter.pause(entry.key())) {
                Toast.makeText(this, "已暂停，点击可继续", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "暂停失败，请长按取消后重试", Toast.LENGTH_SHORT).show();
            }
            refreshAction();
            return;
        }
        if (st != null && st[0] == DownloadCenter.STATE_PAUSED) {
            if (downloadCenter.resume(entry.key())) {
                Toast.makeText(this, "继续下载", Toast.LENGTH_SHORT).show();
                handler.removeCallbacks(tick);
                handler.postDelayed(tick, 300);
            } else {
                Toast.makeText(this, "继续失败，请重新下载", Toast.LENGTH_SHORT).show();
            }
            refreshAction();
            return;
        }
        if (st != null && st[0] == DownloadCenter.STATE_DONE) {
            AppActions.install(this, downloadCenter, entry, this);
            return;
        }
        InstalledApps.Info info = installed.query(entry.packageName);
        if (info != null && info.installed && (st == null || st[0] == DownloadCenter.STATE_NONE)) {
            // 按钮此刻可能是「更新」也可能是「打开」，点击行为必须与文案一致：
            // 线上版本不高于本机只允许打开，绝不能把「更新」点成「打开已装应用」
            String local = Utils.cleanVersion(info.versionName);
            String latest = Utils.cleanVersion(VersionProbe.probedVersion(this, entry));
            boolean updatable = !Utils.isEmpty(local) && !Utils.isEmpty(latest)
                    && Utils.compareVersion(latest, local) > 0;
            if (!updatable) {
                AppActions.open(this, entry, this);
                return;
            }
            if (!entry.canDownload()) {
                Toast.makeText(this,
                        "车机已装 v" + local + "，官方未发布更高版本，当前无可下载安装包",
                        Toast.LENGTH_LONG).show();
                refreshAction();
                return;
            }
        }
        if (!entry.canDownload()) {
            String page = !Utils.isEmpty(entry.homepage) ? entry.homepage : entry.url;
            if (!Utils.isEmpty(page)) {
                ApkInstaller.openUrl(this, page);
            }
            return;
        }
        AppActions.download(this, downloadCenter, entry, this);
    }

    // ------------------------------------------------------------ 回调用

    @Override
    public void onChanged() {
        refreshAction();
        installed.invalidate();
    }

    @Override
    public void onMessage(String message) {
        if (!isFinishing() && !Utils.isEmpty(message)) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    /** 供列表页统一跳转 */
    public static void open(Activity from, StoreModel.AppEntry entry) {
        if (from == null || entry == null) {
            return;
        }
        Intent it = new Intent(from, AppDetailActivity.class);
        it.putExtra(EXTRA_ENTRY, entry);
        from.startActivity(it);
    }
}
