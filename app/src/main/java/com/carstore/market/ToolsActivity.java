package com.carstore.market;

import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;

/**
 * 系统工具：清理下载缓存、清理安装包等实用功能（参考沙发管家的工具箱）。
 */
public class ToolsActivity extends AppCompatActivity {

    private TextView tvSummary;
    private TextView tvResult;

    private File downloadDir() {
        File d = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (d == null) {
            d = new File(getFilesDir(), "download");
        }
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_tools);

        tvSummary = findViewById(R.id.tvSummary);
        tvResult = findViewById(R.id.tvResult);

        Button btnCleanCache = findViewById(R.id.btnCleanCache);
        Button btnCleanApk = findViewById(R.id.btnCleanApk);
        Button btnScan = findViewById(R.id.btnScan);
        Button btnAppManager = findViewById(R.id.btnAppManager);
        Button btnShare = findViewById(R.id.btnShare);

        findViewById(R.id.btnBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        btnCleanCache.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cleanCache();
            }
        });
        btnCleanApk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cleanApk();
            }
        });
        btnScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scan();
            }
        });
        btnAppManager.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS));
                } catch (Exception e) {
                    Toast.makeText(ToolsActivity.this, "无法打开应用管理", Toast.LENGTH_SHORT).show();
                }
            }
        });
        btnShare.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FileShareActivity.open(ToolsActivity.this);
            }
        });

        scan();
    }

    @Override
    protected void onResume() {
        super.onResume();
        scan();
    }

    private void scan() {
        tvSummary.setText("正在统计…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                File dl = downloadDir();
                long partSize = 0;
                int partCount = 0;
                long apkSize = 0;
                int apkCount = 0;
                File[] files = dl.listFiles();
                if (files != null) {
                    for (File f : files) {
                        String n = f.getName().toLowerCase();
                        if (n.endsWith(".part") || n.endsWith(".part.meta") || n.endsWith(".uploading")) {
                            partSize += sizeOf(f);
                            partCount++;
                        } else if (n.endsWith(".apk")) {
                            apkSize += sizeOf(f);
                            apkCount++;
                        }
                    }
                }
                long cacheSize = sizeOf(getCacheDir());
                File ext = getExternalCacheDir();
                if (ext != null) {
                    cacheSize += sizeOf(ext);
                }
                final StringBuilder sb = new StringBuilder();
                sb.append("下载目录：").append(dl.getAbsolutePath()).append('\n');
                sb.append("缓存占用：").append(Utils.fileSize(cacheSize)).append('\n');
                sb.append("下载分片残留：").append(partCount).append(" 个 · ").append(Utils.fileSize(partSize)).append('\n');
                sb.append("已下载安装包：").append(apkCount).append(" 个 · ").append(Utils.fileSize(apkSize));
                final long fp = partSize;
                final long fc = cacheSize;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        tvSummary.setText(sb.toString());
                        tvResult.setText("可清理约 " + Utils.fileSize(fp + fc) + "（分片残留与缓存）");
                    }
                });
            }
        }).start();
    }

    private void cleanCache() {
        tvResult.setText("正在清理…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                File dl = downloadDir();
                long freed = 0;
                File[] files = dl.listFiles();
                if (files != null) {
                    for (File f : files) {
                        String n = f.getName().toLowerCase();
                        if (n.endsWith(".part") || n.endsWith(".part.meta") || n.endsWith(".uploading")) {
                            long s = sizeOf(f);
                            if (deleteQuietly(f)) {
                                freed += s;
                            }
                        }
                    }
                }
                freed += clearDir(getCacheDir());
                File ext = getExternalCacheDir();
                if (ext != null) {
                    freed += clearDir(ext);
                }
                final long total = freed;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        tvResult.setText("已清理 " + Utils.fileSize(total));
                        scan();
                    }
                });
            }
        }).start();
    }

    private void cleanApk() {
        tvResult.setText("正在删除安装包…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                File dl = downloadDir();
                long freed = 0;
                int count = 0;
                File[] files = dl.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f.isFile() && f.getName().toLowerCase().endsWith(".apk")) {
                            long s = f.length();
                            if (deleteQuietly(f)) {
                                freed += s;
                                count++;
                            }
                        }
                    }
                }
                final long total = freed;
                final int n = count;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        tvResult.setText("已删除 " + n + " 个安装包，释放 " + Utils.fileSize(total));
                        scan();
                    }
                });
            }
        }).start();
    }

    private static long sizeOf(File f) {
        if (f == null || !f.exists()) {
            return 0;
        }
        if (f.isFile()) {
            return f.length();
        }
        long sum = 0;
        File[] children = f.listFiles();
        if (children == null) {
            return 0;
        }
        for (File c : children) {
            sum += sizeOf(c);
        }
        return sum;
    }

    private static long clearDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return 0;
        }
        long freed = 0;
        File[] children = dir.listFiles();
        if (children == null) {
            return 0;
        }
        for (File c : children) {
            long s = sizeOf(c);
            if (deleteQuietly(c)) {
                freed += s;
            }
        }
        return freed;
    }

    private static boolean deleteQuietly(File f) {
        if (f == null || !f.exists()) {
            return false;
        }
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteQuietly(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        return f.delete();
    }
}
