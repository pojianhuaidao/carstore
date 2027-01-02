package com.carstore.market;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Environment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 应用网格适配器 */
public class AppAdapter extends RecyclerView.Adapter<AppAdapter.Holder> {

    public static final int S_DOWNLOAD = 0;
    public static final int S_UPDATE = 1;
    public static final int S_OPEN = 2;
    public static final int S_PROGRESS = 3;
    public static final int S_INSTALL = 4;
    public static final int S_RETRY = 5;
    public static final int S_PAGE = 6;
    /** 下载已暂停，点击继续 */
    public static final int S_PAUSED = 7;

    public interface Callback {
        /** 点右侧操作按钮：下载 / 安装 / 打开 / 重试 / 前往 */
        void onAction(StoreModel.AppEntry entry, int state);

        /** 点条目本体：进入软件简介页 */
        void onOpenDetail(StoreModel.AppEntry entry);

        /** 长按下载按钮：确认取消下载 */
        void onCancelConfirm(StoreModel.AppEntry entry);
    }

    private static final int[] PALETTE = {
            0xFF3B6EF6, 0xFF00A6A6, 0xFFF2994A, 0xFF9B51E0,
            0xFFEB5757, 0xFF2D9CDB, 0xFF27AE60, 0xFFB45F06
    };

    private final Context ctx;
    private final List<StoreModel.AppEntry> items = new ArrayList<>();
    private final DownloadCenter downloadCenter;
    private final InstalledApps installed;
    private final Callback callback;
    /** 需要强制重新取图的条目（图标刚被重新解析过） */
    private final java.util.Set<String> iconForceReload = new java.util.HashSet<>();

    public AppAdapter(Context context, DownloadCenter dc, InstalledApps installed, Callback callback) {
        this.ctx = context;
        this.downloadCenter = dc;
        this.installed = installed;
        this.callback = callback;
    }

    public void submit(List<StoreModel.AppEntry> list) {
        items.clear();
        if (list != null) {
            items.addAll(list);
        }
        notifyDataSetChanged();
    }

    /** 刷新可见项：版本行要跟探测结果一起更新，不能只刷按钮 */
    public void refreshVisible(RecyclerView rv) {
        if (rv == null || items.isEmpty()) {
            return;
        }
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (child == null) {
                continue;
            }
            int pos = rv.getChildAdapterPosition(child);
            if (pos >= 0 && pos < items.size()) {
                RecyclerView.ViewHolder vh = rv.getChildViewHolder(child);
                if (vh instanceof Holder) {
                    // 完整重绑：本机版本 + 在线最新版本 + 按钮状态一致
                    onBindViewHolder((Holder) vh, pos);
                } else {
                    bindAction(child, items.get(pos));
                }
            }
        }
    }

    /**
     * 只刷新真正处于下载中 / 暂停状态的可见条目。
     * 下载进度不能再走整屏重绑：只点了一个应用的「更新」，其余格子（尤其百度地图那格）
     * 会被带着一起重新绑定、清空重设图标与按钮背景，看起来就像整排卡片都在跑动画。
     */
    public void refreshProgress(RecyclerView rv) {
        if (rv == null || items.isEmpty()) {
            return;
        }
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (child == null) {
                continue;
            }
            int pos = rv.getChildAdapterPosition(child);
            if (pos < 0 || pos >= items.size()) {
                continue;
            }
            TextView btn = child.findViewById(R.id.tvAction);
            if (btn == null) {
                continue;
            }
            StoreModel.AppEntry e = items.get(pos);
            int state = stateOf(e);
            // 上一轮还是进度态的格子即使已经下完也要刷回静止文案，其余静止格子一律不碰
            if (state != S_PROGRESS && state != S_PAUSED
                    && !isProgressSignature(btn.getTag(R.id.tvAction))) {
                continue;
            }
            applyActionText(btn, e, state);
        }
    }

    /** 按钮 tag 里记录的状态是否属于「下载中 / 已暂停」 */
    private static boolean isProgressSignature(Object tag) {
        if (!(tag instanceof String)) {
            return false;
        }
        String sig = (String) tag;
        return sig.startsWith(S_PROGRESS + "|") || sig.startsWith(S_PAUSED + "|");
    }

    /** 只刷新指定条目所在的那一格 */
    public void refreshEntry(StoreModel.AppEntry entry) {
        int pos = indexOf(entry);
        if (pos >= 0) {
            notifyItemChanged(pos);
        }
    }

    /** 图标刚重新解析过：只重绑这一格，并允许重新取图 */
    public void refreshIcon(StoreModel.AppEntry entry) {
        if (entry == null) {
            return;
        }
        iconForceReload.add(entry.key());
        int pos = indexOf(entry);
        if (pos >= 0) {
            notifyItemChanged(pos);
        }
    }

    private int indexOf(StoreModel.AppEntry entry) {
        if (entry == null || items.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) == entry) {
                return i;
            }
        }
        // 兜底：条目对象可能来自不同快照，按 key 定位
        String key = entry.key();
        for (int i = 0; i < items.size(); i++) {
            StoreModel.AppEntry it = items.get(i);
            if (it != null && key.equals(it.key())) {
                return i;
            }
        }
        return -1;
    }

    /** 文本没变就不重设：TextView.setText 相同内容也会触发一次重绘 */
    private static void setTextIfChanged(TextView tv, String text) {
        if (tv == null) {
            return;
        }
        String next = text == null ? "" : text;
        CharSequence old = tv.getText();
        if (old != null && next.contentEquals(old)) {
            return;
        }
        tv.setText(next);
    }

    public StoreModel.AppEntry itemAt(int position) {
        return items.get(position);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        StoreModel.AppEntry e = items.get(position);
        setTextIfChanged(h.name, e.name);
        // 版本行：本机已装版本与线上最新版本分开呈现，能升级时明确标出「可更新」
        String online = Utils.cleanVersion(VersionProbe.probedVersion(ctx, e));
        InstalledApps.Info info = installed.query(e.packageName);
        String local = (info != null && info.installed) ? Utils.cleanVersion(info.versionName) : "";
        boolean updatable = !online.isEmpty() && !local.isEmpty()
                && Utils.compareVersion(online, local) > 0;
        String verText;
        if (updatable) {
            verText = "可更新 · 本机 v" + local + " · 线上 v" + online;
        } else if (!local.isEmpty()) {
            // 线上版本低于本机时不能说成「最新」，否则会让人误以为车机装的是旧版
            if (online.isEmpty()) {
                verText = "本机 v" + local;
            } else if (Utils.compareVersion(online, local) < 0) {
                verText = "本机 v" + local + " · 官方发布 v" + online + "（低于本机）";
            } else {
                verText = "本机 v" + local + " · 已是最新 v" + online;
            }
        } else {
            verText = online.isEmpty() ? "" : "官方发布 v" + online;
        }
        setTextIfChanged(h.summary, Utils.isEmpty(e.summary)
                ? (verText.isEmpty() ? "官方渠道应用" : verText)
                : e.summary);
        String sub = verText;
        if (!Utils.isEmpty(e.size)) {
            sub = sub.isEmpty() ? e.size : sub + " · " + e.size;
        }
        setTextIfChanged(h.version, sub);
        h.version.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);

        bindIcon(h, e);
        bindAction(h.itemView, e);

        // 条目本体：进简介页
        h.itemView.setOnClickListener(v -> callback.onOpenDetail(e));
        h.itemView.setOnLongClickListener(v -> {
            if (!Utils.isEmpty(e.homepage)) {
                ApkInstaller.openUrl(ctx, e.homepage);
                return true;
            }
            return false;
        });
    }

    private void bindIcon(Holder h, StoreModel.AppEntry e) {
        final String key = e.key();
        boolean force = iconForceReload.remove(key);
        if (!force && key.equals(h.iconKey)) {
            // 同一条目的重复绑定（版本刷新、进度轮询）不再清空重设图标，
            // 否则每轮都会闪一下，看起来像整格在跑动画
            return;
        }
        h.iconKey = key;

        // 首字母徽标作为兜底：品牌渐变底 + 首字母，风格统一且不再是一块纯色
        BrandBadge.apply(h.letter, e);

        // 统一走软件自带图标：已安装取系统图标 → 随包内置图标 → 本地缓存 → 清单网络图标
        h.icon.setImageDrawable(null);
        h.icon.setVisibility(View.VISIBLE);
        h.letter.setVisibility(View.GONE);
        IconStore.get(ctx).bind(e, h.icon, () -> {
            h.icon.setVisibility(View.GONE);
            h.letter.setVisibility(View.VISIBLE);
        });
    }

    private void bindAction(View itemView, StoreModel.AppEntry e) {
        TextView btn = itemView.findViewById(R.id.tvAction);
        applyActionText(btn, e, stateOf(e));
        // 按钮自己消费点击，避免冒泡到条目本体而误进详情页
        btn.setOnClickListener(v -> callback.onAction(e, stateOf(e)));
        // 下载中/已暂停时长按才走取消下载，点击只做暂停与继续
        btn.setOnLongClickListener(v -> {
            int s = stateOf(e);
            if (s == S_PROGRESS || s == S_PAUSED) {
                callback.onCancelConfirm(e);
                return true;
            }
            return false;
        });
    }

    /**
     * 按钮文案与配色。状态、文案、背景都没变化时直接跳过，
     * 保证进度轮询不会把静止的格子也刷一遍（重设背景会重置按压态并触发重绘）。
     */
    private void applyActionText(TextView btn, StoreModel.AppEntry e, int state) {
        if (btn == null) {
            return;
        }
        String text;
        int bgRes;
        switch (state) {
            case S_PROGRESS: {
                long id = downloadCenter.downloadIdOf(e.key());
                int[] st = downloadCenter.statusOf(id);
                text = st[1] >= 0 ? st[1] + "%" : Utils.fileSize(st[2]);
                bgRes = R.drawable.bg_btn_ghost;
                break;
            }
            case S_PAUSED: {
                long id = downloadCenter.downloadIdOf(e.key());
                int[] st = downloadCenter.statusOf(id);
                String pct = st[1] >= 0 ? st[1] + "%" : Utils.fileSize(st[2]);
                text = "继续 " + pct;
                bgRes = R.drawable.bg_btn_primary;
                break;
            }
            case S_INSTALL:
                text = "安装";
                bgRes = R.drawable.bg_btn_primary;
                break;
            case S_OPEN:
                text = "打开";
                bgRes = R.drawable.bg_btn_ghost;
                break;
            case S_UPDATE:
                text = "更新";
                bgRes = R.drawable.bg_btn_primary;
                break;
            case S_RETRY:
                text = "重试";
                bgRes = R.drawable.bg_btn_primary;
                break;
            case S_PAGE:
                text = "前往";
                bgRes = R.drawable.bg_btn_ghost;
                break;
            case S_DOWNLOAD:
            default:
                text = "下载";
                bgRes = R.drawable.bg_btn_primary;
                break;
        }
        String sig = state + "|" + text + "|" + bgRes;
        if (sig.equals(btn.getTag(R.id.tvAction))) {
            return;
        }
        btn.setTag(R.id.tvAction, sig);
        btn.setText(text);
        btn.setBackgroundResource(bgRes);
        btn.setTextColor(androidx.core.content.ContextCompat.getColor(ctx,
                bgRes == R.drawable.bg_btn_ghost ? R.color.accent : R.color.text_on_accent));
    }

    /** 计算条目状态 */
    public int stateOf(StoreModel.AppEntry e) {
        // 内置功能入口（文件互传等）不是可下载应用，直接作为打开态
        if (!Utils.isEmpty(e.action)) {
            return S_OPEN;
        }
        long id = downloadCenter.downloadIdOf(e.key());
        if (id > 0) {
            int[] st = downloadCenter.statusOf(id);
            if (st[0] == DownloadCenter.STATE_RUNNING) {
                return S_PROGRESS;
            }
            if (st[0] == DownloadCenter.STATE_PAUSED) {
                return S_PAUSED;
            }
            if (st[0] == DownloadCenter.STATE_DONE) {
                return S_INSTALL;
            }
            if (st[0] == DownloadCenter.STATE_FAILED) {
                return S_RETRY;
            }
        }
        InstalledApps.Info info = installed.query(e.packageName);
        if (info.installed) {
            // 只认实时探测到的官方版本：线上不高于本机一律按「打开」处理。
            // 清单里的 versionCode 是商店侧维护值，与车机渠道包版本体系不一定同源
            // （百度地图车机版即如此），拿它兜底会把「本机更高」误判成可更新，故不再参与比较。
            String latest = Utils.cleanVersion(VersionProbe.probedVersion(ctx, e));
            String local = Utils.cleanVersion(info.versionName);
            if (!latest.isEmpty() && !local.isEmpty() && Utils.compareVersion(latest, local) > 0) {
                return S_UPDATE;
            }
            return S_OPEN;
        }
        // 下载记录缺失（如升级后键变化）时，用磁盘上已完成的安装包兜底
        if (hasLocalApk(e)) {
            return S_INSTALL;
        }
        if (!e.canDownload()) {
            return S_PAGE;
        }
        return S_DOWNLOAD;
    }

    /** 下载目录里是否已有该条目的完整安装包 */
    private boolean hasLocalApk(StoreModel.AppEntry e) {
        try {
            // 统一下载目录为车机公共下载目录；旧私有目录里的历史安装包同样视为已下载
            File f = new File(DownloadPaths.dir(ctx), e.fileName());
            if (f.isFile() && f.length() > 0) {
                return true;
            }
            File legacy = DownloadPaths.legacyDir(ctx);
            if (legacy != null) {
                File old = new File(legacy, e.fileName());
                return old.isFile() && old.length() > 0;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView letter;
        final TextView name;
        final TextView summary;
        final TextView version;
        /** 当前已绑定的图标键：相同则不重复解析与重设，避免图标闪烁 */
        String iconKey = "";

        Holder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.ivIcon);
            letter = itemView.findViewById(R.id.tvLetter);
            name = itemView.findViewById(R.id.tvName);
            summary = itemView.findViewById(R.id.tvSummary);
            version = itemView.findViewById(R.id.tvVersion);
        }
    }
}
