package com.carstore.market;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import java.io.File;
import java.util.List;

/**
 * 文件互传：把车机“下载”目录共享到局域网，手机 / 电脑浏览器直接操作。
 */
public class FileShareActivity extends AppCompatActivity {

    private static final int REQ_WRITE = 1001;
    private static final String PREF = "file_share";
    private static final String KEY_DIR = "share_dir";

    private final Handler handler = new Handler(Looper.getMainLooper());

    private TextView tvState;
    private TextView tvDir;
    private TextView tvAddress;
    private Button btnToggle;
    private Button btnOpenDir;
    private Button btnPermission;

    public static void open(Context context) {
        context.startActivity(new Intent(context, FileShareActivity.class));
    }

    /**
     * 默认共享本应用下载目录（商店下载的安装包都在这里），
     * 保证在浏览器里能直接看到刚下载的 APK；公共“下载”目录作为可切换目标。
     */
    public static File appDownloadDir(Context context) {
        Context app = context.getApplicationContext();
        File dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) {
            dir = new File(app.getFilesDir(), "Download");
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /** 车机公共“下载”目录，部分车机浏览器下载的文件在这里 */
    public static File publicDownloadDir(Context context) {
        Context app = context.getApplicationContext();
        try {
            File pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (pub != null) {
                if (!pub.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    pub.mkdirs();
                }
                return pub;
            }
        } catch (Exception ignored) {
        }
        return new File(app.getFilesDir(), "share");
    }

    public static File defaultShareDir(Context context) {
        File appDir = appDownloadDir(context);
        if (appDir.isDirectory() && appDir.canWrite()) {
            return appDir;
        }
        File pub = publicDownloadDir(context);
        if (pub.isDirectory() && pub.canWrite()) {
            return pub;
        }
        File fallback = new File(context.getApplicationContext().getFilesDir(), "share");
        if (!fallback.exists()) {
            //noinspection ResultOfMethodCallIgnored
            fallback.mkdirs();
        }
        return fallback;
    }

    private File shareDir() {
        String running = FileShareService.shareDirPath();
        if (FileShareService.isRunning() && running != null && !running.isEmpty()) {
            return new File(running);
        }
        String ov = overridePath();
        if (!ov.isEmpty()) {
            File f = new File(ov);
            if (f.isDirectory()) {
                return f;
            }
        }
        return defaultShareDir(this);
    }

    private String overridePath() {
        return getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_DIR, "");
    }

    private void setOverridePath(String path) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_DIR, path).apply();
    }

    /** 在“应用下载目录”和“公共下载目录”之间切换，服务运行中则重启指向新目录 */
    private void switchDir() {
        File cur = shareDir();
        File app = appDownloadDir(this);
        File pub = publicDownloadDir(this);
        File target = cur.getAbsolutePath().equals(app.getAbsolutePath()) ? pub : app;
        if (!writable(target)) {
            Toast.makeText(this, "该目录不可写：" + target.getAbsolutePath(), Toast.LENGTH_SHORT).show();
            return;
        }
        boolean wasRunning = FileShareService.isRunning();
        if (wasRunning) {
            FileShareService.stop(this);
        }
        setOverridePath(target.getAbsolutePath());
        Toast.makeText(this, "共享目录已切换为 " + target.getAbsolutePath(), Toast.LENGTH_SHORT).show();
        if (wasRunning) {
            FileShareService.start(this, target);
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 800);
    }

    private boolean writable(File dir) {
        return dir != null && dir.isDirectory() && dir.canWrite();
    }

    private boolean heldStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        if (Build.VERSION.SDK_INT >= 23) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_share);

        tvState = findViewById(R.id.tvState);
        tvDir = findViewById(R.id.tvDir);
        tvAddress = findViewById(R.id.tvAddress);
        btnToggle = findViewById(R.id.btnToggle);
        btnOpenDir = findViewById(R.id.btnOpenDir);
        btnPermission = findViewById(R.id.btnPermission);

        findViewById(R.id.btnBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle();
            }
        });
        tvDir.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchDir();
            }
        });
        btnOpenDir.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDir();
            }
        });
        btnPermission.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestStorage();
            }
        });
        tvAddress.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyAddress();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        File dir = shareDir();
        boolean ok = writable(dir);
        tvDir.setText("共享目录：" + dir.getAbsolutePath()
                + "\n（点击可切换：应用下载目录 ↔ 车机公共下载目录）"
                + (ok ? "" : "\n（当前不可写，需授予存储访问权限后才能上传 / 删除）"));
        btnPermission.setVisibility(ok ? View.GONE : View.VISIBLE);

        boolean running = FileShareService.isRunning();
        btnToggle.setText(running ? "停止共享" : "开启共享");
        tvState.setText(running ? "共享中 · 端口 " + FileShareServer.PORT + " · 保持本页面或通知栏常驻"
                : "未开启，点击“开启共享”后在手机 / 电脑浏览器访问");

        StringBuilder sb = new StringBuilder();
        List<String> ips = running ? FileShareServer.localAddresses() : null;
        if (ips == null || ips.isEmpty()) {
            sb.append(running ? "未发现局域网地址，请确认车机已连网或已开启热点"
                    : "开启共享后这里会显示访问地址");
        } else {
            for (int i = 0; i < ips.size(); i++) {
                sb.append("http://").append(ips.get(i)).append(':').append(FileShareServer.PORT);
                if (i < ips.size() - 1) {
                    sb.append('\n');
                }
            }
            sb.append("\n（点击可复制地址）");
        }
        tvAddress.setText(sb.toString());
    }

    private void toggle() {
        File dir = shareDir();
        if (!writable(dir)) {
            Toast.makeText(this, "请先授予存储访问权限", Toast.LENGTH_SHORT).show();
            requestStorage();
            return;
        }
        if (FileShareService.isRunning()) {
            FileShareService.stop(this);
            Toast.makeText(this, "共享已停止", Toast.LENGTH_SHORT).show();
        } else {
            FileShareService.start(this, dir);
            Toast.makeText(this, "共享已开启", Toast.LENGTH_SHORT).show();
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 800);
    }

    private void copyAddress() {
        List<String> ips = FileShareServer.localAddresses();
        if (ips.isEmpty()) {
            Toast.makeText(this, "暂无可复制的地址", Toast.LENGTH_SHORT).show();
            return;
        }
        String url = "http://" + ips.get(0) + ":" + FileShareServer.PORT;
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("url", url));
        }
        Toast.makeText(this, "已复制 " + url, Toast.LENGTH_SHORT).show();
    }

    private void openDir() {
        File dir = shareDir();
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", dir);
        } catch (Exception e) {
            Toast.makeText(this, "目录路径：" + dir.getAbsolutePath(), Toast.LENGTH_LONG).show();
            return;
        }
        String[] types = new String[]{"resource/folder", "vnd.android.document/directory", "*/*"};
        for (String type : types) {
            try {
                Intent it = new Intent(Intent.ACTION_VIEW);
                it.setDataAndType(uri, type);
                it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(it);
                return;
            } catch (Exception ignored) {
            }
        }
        Toast.makeText(this, "车机未安装文件管理器，路径：" + dir.getAbsolutePath(),
                Toast.LENGTH_LONG).show();
    }

    private void requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent it = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(it);
                return;
            } catch (Exception ignored) {
            }
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            } catch (Exception ignored) {
            }
            Toast.makeText(this, "请在系统设置中为本应用开启文件访问权限", Toast.LENGTH_LONG).show();
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE);
        } else {
            Toast.makeText(this, "系统版本无需额外授权", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_WRITE) {
            if (!heldStoragePermission()) {
                Toast.makeText(this, "未授予存储权限，将使用应用专属目录共享", Toast.LENGTH_LONG).show();
            }
            refresh();
        }
    }
}
