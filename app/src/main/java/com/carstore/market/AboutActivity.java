package com.carstore.market;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import java.io.File;

/** 关于页：项目地址、版本信息、检查更新与自动检查更新开关 */
public class AboutActivity extends AppCompatActivity {

    private TextView tvVersion;
    private TextView tvProject;
    private TextView tvUpdateStatus;
    private TextView tvLicense;
    private Button btnCheckUpdate;
    private SwitchCompat swAuto;
    private ImageView btnBack;

    private SharedPreferences prefs;

    /** 应用内更新：复用商店自己的下载中心（含 GitHub 加速通道），不再跳浏览器下载 */
    private DownloadCenter downloadCenter;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private long updateDownloadId = -1L;
    private String updateKey = "";
    private String updateVersion = "";

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            pollUpdateProgress();
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);
        prefs = getSharedPreferences(UpdateChecker.PREFS, MODE_PRIVATE);
        downloadCenter = new DownloadCenter(this);

        btnBack = findViewById(R.id.btnAboutBack);
        tvVersion = findViewById(R.id.tvAboutVersion);
        tvProject = findViewById(R.id.tvAboutProject);
        tvUpdateStatus = findViewById(R.id.tvAboutUpdateStatus);
        tvLicense = findViewById(R.id.tvAboutLicense);
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate);
        swAuto = findViewById(R.id.swAutoUpdate);

        btnBack.setOnClickListener(v -> finish());

        tvVersion.setText("本机版本 " + UpdateChecker.versionName(this)
                + "（" + UpdateChecker.versionCode(this) + "）\n" + githubLatestText());
        tvProject.setText(UpdateChecker.PROJECT_URL);
        tvProject.setOnClickListener(v ->
                ApkInstaller.openUrl(this, UpdateChecker.PROJECT_URL));
        tvLicense.setText("本应用为开源项目，源码与安装包均发布在上述地址。\n"
                + "应用内所有软件均来自各官方渠道或官方发布页，GitHub 资源自动走加速通道下载。");

        boolean auto = prefs.getBoolean(UpdateChecker.KEY_AUTO, true);
        swAuto.setChecked(auto);
        swAuto.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit().putBoolean(UpdateChecker.KEY_AUTO, isChecked).apply();
            tvUpdateStatus.setText(isChecked ? "已开启：启动时自动检查新版本" : "已关闭自动检查更新");
        });

        btnCheckUpdate.setOnClickListener(v -> doCheck());
    }

    private void doCheck() {
        btnCheckUpdate.setEnabled(false);
        tvUpdateStatus.setText("正在检查…");
        UpdateChecker.checkAsync(this, result -> {
            if (isFinishing()) {
                return;
            }
            btnCheckUpdate.setEnabled(true);
            tvVersion.setText("本机版本 " + UpdateChecker.versionName(this) + "（"
                    + UpdateChecker.versionCode(this) + "）\n" + githubLatestText());
            if (!result.success) {
                // 拉取失败时给可点的重试入口，不再跳浏览器
                tvUpdateStatus.setText(result.message + "\n点此处重试检查更新");
                tvUpdateStatus.setOnClickListener(v -> doCheck());
                return;
            }
            prefs.edit().putLong(UpdateChecker.KEY_LAST, System.currentTimeMillis()).apply();
            if (result.hasUpdate) {
                final String apkUrl = Utils.isEmpty(result.downloadUrl) ? "" : result.downloadUrl;
                tvUpdateStatus.setText("发现新版本 " + result.latestVersion + "，点击此处直接更新");
                tvUpdateStatus.setOnClickListener(v -> startUpdateDownload(apkUrl, result.latestVersion));
                // 拿到直链就直接在应用内开始下载，全程不跳浏览器
                if (!Utils.isEmpty(apkUrl)) {
                    startUpdateDownload(apkUrl, result.latestVersion);
                }
                Toast.makeText(this, "发现新版本 " + result.latestVersion, Toast.LENGTH_SHORT).show();
            } else {
                tvUpdateStatus.setOnClickListener(null);
                tvUpdateStatus.setText("GitHub 最新 v" + result.latestVersion + " · " + result.message);
            }
        });
    }

    // ------------------------------------------------------------ 应用内更新

    /**
     * 在应用内下载更新包：走商店自己的下载链路（GitHub 加速通道 + 分片断点），
     * 下载完成后直接拉起系统安装器，不需要跳出应用去浏览器下载。
     */
    private void startUpdateDownload(String url, String version) {
        if (Utils.isEmpty(url)) {
            tvUpdateStatus.setText("未取到安装包直链，点此处重新检查");
            tvUpdateStatus.setOnClickListener(v -> doCheck());
            return;
        }
        if (downloadCenter != null && updateDownloadId > 0) {
            int[] st = downloadCenter.statusOf(updateDownloadId);
            if (st != null && st.length > 0) {
                if (st[0] == DownloadCenter.STATE_RUNNING || st[0] == DownloadCenter.STATE_PAUSED) {
                    Toast.makeText(this, "更新包正在下载中", Toast.LENGTH_SHORT).show();
                    pollUpdateProgress();
                    return;
                }
                if (st[0] == DownloadCenter.STATE_DONE) {
                    installUpdate();
                    return;
                }
            }
        }
        StoreModel.AppEntry self = new StoreModel.AppEntry();
        self.name = "车机应用商店";
        self.packageName = getPackageName();
        self.url = url;
        self.versionName = version == null ? "" : version;
        self.version = self.versionName;
        try {
            updateDownloadId = downloadCenter.start(self, url);
            updateKey = self.key();
            updateVersion = self.versionName;
            tvUpdateStatus.setOnClickListener(null);
            tvUpdateStatus.setText("正在应用内下载更新包 0%");
            uiHandler.removeCallbacks(progressTick);
            uiHandler.postDelayed(progressTick, 400);
        } catch (Exception e) {
            updateDownloadId = -1L;
            tvUpdateStatus.setText("启动下载失败：" + e.getMessage() + "\n点此处重试");
            tvUpdateStatus.setOnClickListener(v -> doCheck());
        }
    }

    /** 轮询更新包下载进度，完成后直接安装 */
    private void pollUpdateProgress() {
        if (isFinishing() || downloadCenter == null || updateDownloadId <= 0) {
            return;
        }
        int[] st = downloadCenter.statusOf(updateDownloadId);
        if (st == null || st.length == 0) {
            uiHandler.postDelayed(progressTick, 800);
            return;
        }
        switch (st[0]) {
            case DownloadCenter.STATE_RUNNING:
                if (st[1] >= 0) {
                    tvUpdateStatus.setText("正在应用内下载更新包 " + st[1] + "%");
                } else {
                    long done = st.length > 2 ? st[2] : 0L;
                    tvUpdateStatus.setText("正在应用内下载更新包 " + Utils.fileSize(done));
                }
                uiHandler.postDelayed(progressTick, 800);
                break;
            case DownloadCenter.STATE_PAUSED:
                tvUpdateStatus.setText("更新包下载已暂停，点此处继续");
                tvUpdateStatus.setOnClickListener(v -> {
                    if (!Utils.isEmpty(updateKey)) {
                        downloadCenter.resume(updateKey);
                    }
                    pollUpdateProgress();
                });
                break;
            case DownloadCenter.STATE_DONE:
                tvUpdateStatus.setText("更新包下载完成，正在安装…");
                installUpdate();
                break;
            case DownloadCenter.STATE_FAILED: {
                String why = downloadCenter.failureReason(updateDownloadId);
                tvUpdateStatus.setText("更新包下载失败" + (Utils.isEmpty(why) ? "" : "：" + why)
                        + "\n点此处重试");
                tvUpdateStatus.setOnClickListener(v -> doCheck());
                break;
            }
            default:
                uiHandler.postDelayed(progressTick, 800);
                break;
        }
    }

    /** 下载完成后调用系统安装器安装更新包 */
    private void installUpdate() {
        File apk = downloadCenter == null ? null : downloadCenter.apkFileOf(updateDownloadId);
        if (apk == null || !apk.isFile()) {
            tvUpdateStatus.setText("安装包不存在，点此处重新检查更新");
            tvUpdateStatus.setOnClickListener(v -> doCheck());
            return;
        }
        if (!ApkInstaller.canInstall(this)) {
            ApkInstaller.requestInstallPermission(this);
            tvUpdateStatus.setText("请先允许安装未知来源应用，再返回此处继续安装");
            return;
        }
        try {
            ApkInstaller.install(this, apk);
            tvUpdateStatus.setText("更新包已下载（" + Utils.fileSize(apk.length()) + "），正在安装 "
                    + (Utils.isEmpty(updateVersion) ? "" : "v" + updateVersion));
        } catch (Exception e) {
            tvUpdateStatus.setText("安装失败：" + e.getMessage() + "\n点此处重试");
            tvUpdateStatus.setOnClickListener(v -> installUpdate());
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        uiHandler.removeCallbacks(progressTick);
    }

    /** GitHub 上的最新版本；网络不通时退回上次成功拉取的缓存 */
    private String githubLatestText() {
        String v = UpdateChecker.cachedLatestVersion(this);
        if (Utils.isEmpty(v)) {
            return "GitHub 最新：尚未获取，点「检查更新」拉取";
        }
        String t = UpdateChecker.cachedLatestTime(this);
        return "GitHub 最新 v" + v + (Utils.isEmpty(t) ? "" : "（拉取于 " + t + "）");
    }
}
