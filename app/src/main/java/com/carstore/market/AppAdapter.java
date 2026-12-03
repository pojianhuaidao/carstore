package com.carstore.market;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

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

    public interface Callback {
        void onAction(StoreModel.AppEntry entry, int state);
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

    /** 仅刷新可见项的下载进度 */
    public void refreshVisible(RecyclerView rv) {
        if (rv == null || items.isEmpty()) {
            return;
        }
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            int pos = rv.getChildAdapterPosition(child);
            if (pos >= 0 && pos < items.size()) {
                bindAction(child, items.get(pos));
            }
        }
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
        h.name.setText(e.name);
        h.summary.setText(Utils.isEmpty(e.summary) ? (Utils.isEmpty(e.version) ? "官方渠道应用" : "版本 " + e.version)
                : e.summary);
        String sub = "";
        if (!Utils.isEmpty(e.version)) {
            sub = "v" + e.version;
        }
        if (!Utils.isEmpty(e.size)) {
            sub = sub.isEmpty() ? e.size : sub + " · " + e.size;
        }
        h.version.setText(sub);
        h.version.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);

        bindIcon(h, e);
        bindAction(h.itemView, e);

        h.itemView.setOnClickListener(v -> {
            int state = stateOf(e);
            callback.onAction(e, state);
        });
        h.itemView.setOnLongClickListener(v -> {
            if (!Utils.isEmpty(e.homepage)) {
                ApkInstaller.openUrl(ctx, e.homepage);
                return true;
            }
            return false;
        });
    }

    private void bindIcon(Holder h, StoreModel.AppEntry e) {
        boolean hasRemote = !Utils.isEmpty(e.iconUrl);
        h.letter.setText(firstLetter(e.name));
        int color = PALETTE[Math.abs(e.key().hashCode()) % PALETTE.length];
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(Utils.dp(ctx, ctx.getResources().getInteger(R.integer.icon_corner_radius)));
        h.letter.setBackground(bg);
        if (hasRemote) {
            h.letter.setVisibility(View.GONE);
            h.icon.setVisibility(View.VISIBLE);
            h.icon.setImageDrawable(null);
            ImageLoader.get().load(e.iconUrl, h.icon);
        } else {
            h.icon.setVisibility(View.GONE);
            h.letter.setVisibility(View.VISIBLE);
        }
    }

    private String firstLetter(String name) {
        if (Utils.isEmpty(name)) {
            return "?";
        }
        String t = name.trim();
        return t.substring(0, 1).toUpperCase();
    }

    private void bindAction(View itemView, StoreModel.AppEntry e) {
        TextView btn = itemView.findViewById(R.id.tvAction);
        int state = stateOf(e);
        String text;
        int bgRes;
        switch (state) {
            case S_PROGRESS: {
                long id = downloadCenter.downloadIdOf(e.key());
                int[] st = downloadCenter.statusOf(id);
                text = st[1] >= 0 ? st[1] + "%" : "下载中";
                bgRes = R.drawable.bg_btn_ghost;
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
        btn.setText(text);
        btn.setBackgroundResource(bgRes);
        btn.setTextColor(androidx.core.content.ContextCompat.getColor(ctx,
                bgRes == R.drawable.bg_btn_ghost ? R.color.accent : R.color.text_on_accent));
    }

    /** 计算条目状态 */
    public int stateOf(StoreModel.AppEntry e) {
        long id = downloadCenter.downloadIdOf(e.key());
        if (id > 0) {
            int[] st = downloadCenter.statusOf(id);
            if (st[0] == DownloadCenter.STATE_RUNNING) {
                return S_PROGRESS;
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
            if (e.versionCode > 0 && info.versionCode > 0 && info.versionCode < e.versionCode) {
                return S_UPDATE;
            }
            return S_OPEN;
        }
        if (!e.canDownload()) {
            return S_PAGE;
        }
        return S_DOWNLOAD;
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
