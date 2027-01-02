package com.carstore.market;

import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 安装包管理：列出车机公共下载目录里的安装包（名称 / 大小 / 时间），
 * 点击条目可直接安装，勾选多个后可一键批量安装。
 */
public class ApkManagerActivity extends AppCompatActivity {

    private TextView tvSummary;
    private TextView tvResult;
    private TextView tvEmpty;
    private LinearLayout listBox;
    private Button btnInstall;

    private final List<File> checked = new ArrayList<>();
    private final List<File> queue = new ArrayList<>();
    private boolean awaitingInstall;
    private int apkCount;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_apk_manager);
        tvSummary = findViewById(R.id.tvSummary);
        tvResult = findViewById(R.id.tvResult);
        tvEmpty = findViewById(R.id.tvEmpty);
        listBox = findViewById(R.id.llList);
        btnInstall = findViewById(R.id.btnInstall);
        Button btnSelectAll = findViewById(R.id.btnSelectAll);
        Button btnScan = findViewById(R.id.btnScan);
        Button btnTools = findViewById(R.id.btnTools);

        findViewById(R.id.btnBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnInstall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                installChecked();
            }
        });
        btnSelectAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSelectAll();
            }
        });
        btnScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scan();
            }
        });
        btnTools.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ApkManagerActivity.this, ToolsActivity.class));
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (awaitingInstall) {
            // 从系统安装界面返回：继续执行批量安装队列里的下一个
            awaitingInstall = false;
            if (queue.isEmpty()) {
                tvResult.setText("批量安装已全部执行");
            } else {
                tvResult.setText("继续安装队列，剩余 " + queue.size() + " 个");
                listBox.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        installNext();
                    }
                }, 500);
            }
            return;
        }
        scan();
    }

    /** 扫描下载目录里的安装包：先把旧私有目录的历史安装包迁到公共目录，再列表 */
    private void scan() {
        tvSummary.setText("正在扫描下载目录…");
        final File dir = DownloadPaths.dir(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                DownloadPaths.migrate(ApkManagerActivity.this);
                final File scanDir = DownloadPaths.dir(ApkManagerActivity.this);
                List<File> found = new ArrayList<>();
                File[] files;
                try {
                    files = scanDir.listFiles();
                } catch (Exception e) {
                    files = null;
                }
                if (files != null) {
                    for (File f : files) {
                        if (f != null && f.isFile()
                                && f.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
                            found.add(f);
                        }
                    }
                }
                Collections.sort(found, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return Long.compare(b.lastModified(), a.lastModified());
                    }
                });
                long total = 0;
                for (File f : found) {
                    total += f.length();
                }
                final List<File> list = found;
                final long totalSize = total;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        renderList(scanDir, list, totalSize);
                    }
                });
            }
        }).start();
        if (dir == null) {
            tvSummary.setText("未找到可用的下载目录");
        }
    }

    private void renderList(File dir, List<File> files, long totalSize) {
        apkCount = files.size();
        checked.clear();
        listBox.removeAllViews();
        StringBuilder sb = new StringBuilder();
        sb.append("下载目录：").append(dir.getAbsolutePath()).append('\n');
        sb.append("安装包：").append(files.size()).append(" 个 · ").append(Utils.fileSize(totalSize));
        if (!DownloadPaths.isPublicDir(dir)) {
            sb.append('\n').append("未授予存储访问权限，当前显示的是应用私有目录；授权后重新扫描即可管理公共下载目录里的安装包");
        }
        tvSummary.setText(sb.toString());
        tvEmpty.setVisibility(files.isEmpty() ? View.VISIBLE : View.GONE);
        for (File f : files) {
            listBox.addView(buildRow(f));
        }
        updateInstallButton();
    }

    private View buildRow(final File apk) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.color.card_bg);
        int pad = Utils.dp(this, 14);
        row.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = Utils.dp(this, 8);
        row.setLayoutParams(rowLp);

        final CheckBox box = new CheckBox(this);
        box.setTag(apk);
        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (isChecked) {
                    if (!checked.contains(apk)) {
                        checked.add(apk);
                    }
                } else {
                    checked.remove(apk);
                }
                updateInstallButton();
            }
        });
        row.addView(box);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);
        textBox.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = new TextView(this);
        name.setText(apk.getName());
        name.setTextColor(getResources().getColor(R.color.text_primary));
        name.setTextSize(15f);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        textBox.addView(name);

        TextView meta = new TextView(this);
        meta.setText(Utils.fileSize(apk.length()) + " · " + timeOf(apk.lastModified()));
        meta.setTextColor(getResources().getColor(R.color.text_secondary));
        meta.setTextSize(12f);
        textBox.addView(meta);
        row.addView(textBox);

        TextView action = new TextView(this);
        action.setText("安装");
        action.setTextColor(getResources().getColor(R.color.accent));
        action.setTextSize(14f);
        action.setTypeface(Typeface.DEFAULT_BOLD);
        action.setPadding(Utils.dp(this, 12), Utils.dp(this, 6), Utils.dp(this, 4), Utils.dp(this, 6));
        row.addView(action);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                queue.clear();
                queue.add(apk);
                installNext();
            }
        });
        return row;
    }

    private static String timeOf(long ts) {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(ts));
        } catch (Exception e) {
            return "";
        }
    }

    private void toggleSelectAll() {
        boolean allChecked = apkCount > 0 && checked.size() >= apkCount;
        for (int i = 0; i < listBox.getChildCount(); i++) {
            View child = listBox.getChildAt(i);
            if (child instanceof ViewGroup && ((ViewGroup) child).getChildCount() > 0) {
                View first = ((ViewGroup) child).getChildAt(0);
                if (first instanceof CheckBox) {
                    ((CheckBox) first).setChecked(!allChecked);
                }
            }
        }
    }

    private void updateInstallButton() {
        btnInstall.setText("一键安装（已选 " + checked.size() + "）");
        btnInstall.setEnabled(!checked.isEmpty() && !awaitingInstall);
    }

    private void installChecked() {
        if (checked.isEmpty()) {
            Toast.makeText(this, "请先勾选要安装的安装包", Toast.LENGTH_SHORT).show();
            return;
        }
        queue.clear();
        queue.addAll(checked);
        tvResult.setText("开始安装 " + queue.size() + " 个安装包，逐个确认即可");
        installNext();
    }

    /** 逐个发起安装：系统安装界面返回后由 onResume 继续下一个 */
    private void installNext() {
        if (queue.isEmpty()) {
            updateInstallButton();
            return;
        }
        final File apk = queue.remove(0);
        if (!apk.isFile()) {
            installNext();
            return;
        }
        if (!ApkInstaller.canInstall(this)) {
            queue.clear();
            updateInstallButton();
            ApkInstaller.requestInstallPermission(this);
            Toast.makeText(this, "请先允许本应用安装应用，再点击一键安装", Toast.LENGTH_LONG).show();
            return;
        }
        awaitingInstall = true;
        updateInstallButton();
        tvResult.setText("正在安装：" + apk.getName()
                + (queue.isEmpty() ? "" : "（队列剩余 " + queue.size() + " 个）"));
        try {
            ApkInstaller.install(this, apk);
        } catch (Exception e) {
            awaitingInstall = false;
            tvResult.setText("安装失败：" + apk.getName() + "，" + (e.getMessage() == null ? e.toString() : e.getMessage()));
            installNext();
        }
    }
}