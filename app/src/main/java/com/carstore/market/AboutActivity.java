package com.carstore.market;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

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

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);
        prefs = getSharedPreferences(UpdateChecker.PREFS, MODE_PRIVATE);

        btnBack = findViewById(R.id.btnAboutBack);
        tvVersion = findViewById(R.id.tvAboutVersion);
        tvProject = findViewById(R.id.tvAboutProject);
        tvUpdateStatus = findViewById(R.id.tvAboutUpdateStatus);
        tvLicense = findViewById(R.id.tvAboutLicense);
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate);
        swAuto = findViewById(R.id.swAutoUpdate);

        btnBack.setOnClickListener(v -> finish());

        tvVersion.setText("版本 " + UpdateChecker.versionName(this)
                + "（" + UpdateChecker.versionCode(this) + "）");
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
            if (!result.success) {
                tvUpdateStatus.setText(result.message);
                return;
            }
            prefs.edit().putLong(UpdateChecker.KEY_LAST, System.currentTimeMillis()).apply();
            if (result.hasUpdate) {
                tvUpdateStatus.setText("发现新版本 " + result.latestVersion + "，点击此处下载");
                tvUpdateStatus.setOnClickListener(v -> {
                    String url = !Utils.isEmpty(result.downloadUrl)
                            ? result.downloadUrl
                            : (!Utils.isEmpty(result.releasePage) ? result.releasePage : UpdateChecker.RELEASES_URL);
                    ApkInstaller.openUrl(this, url);
                });
                Toast.makeText(this, "发现新版本 " + result.latestVersion, Toast.LENGTH_SHORT).show();
            } else {
                tvUpdateStatus.setOnClickListener(null);
                tvUpdateStatus.setText(result.message);
            }
        });
    }
}
