package com.carstore.market;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** 左侧分类导航：分类列表与各项数量都来自最新提交的模型快照 */
public class NavAdapter extends RecyclerView.Adapter<NavAdapter.Holder> {

    /** 内置页签：集中列出所有「有更新」的应用（数据不来自清单分类，由 Activity 实时计算） */
    public static final String CATEGORY_UPDATES = "updates";

    public interface Callback {
        void onCategorySelected(StoreModel.Category category);
    }

    private final List<StoreModel.Category> items = new ArrayList<>();
    /** 可更新应用数量：随版本探测结果实时变化 */
    private int updatableCount = 0;
    /** 每次 submit 都换成最新的模型引用，避免持有过期模型导致数量恒为 0 */
    private StoreModel model = new StoreModel();
    private final Callback callback;
    private String selectedId = "all";

    public NavAdapter(Callback callback) {
        this.callback = callback;
    }

    /** 提交新的清单模型：分类与数量同时刷新，空分类（除“全部应用”）不占位 */
    public void submit(StoreModel source) {
        if (source != null) {
            model = source;
        }
        items.clear();
        boolean insertedUpdates = false;
        for (StoreModel.Category c : model.categories) {
            if (CATEGORY_UPDATES.equals(c.id)) {
                // 「可更新」由商店自己维护，清单里若写了同名分类一律忽略，避免出现两个同名页签
                continue;
            }
            if ("all".equals(c.id) || model.countOf(c.id) > 0) {
                items.add(c);
            }
            if ("all".equals(c.id)) {
                items.add(updatesCategory());
                insertedUpdates = true;
            }
        }
        if (!insertedUpdates) {
            items.add(0, updatesCategory());
        }
        notifyDataSetChanged();
    }

    /** 实时统计的可更新数量，由 Activity 在版本探测结果变化后提交 */
    public void setUpdatableCount(int count) {
        if (updatableCount == count) {
            return;
        }
        updatableCount = count;
        notifyDataSetChanged();
    }

    private StoreModel.Category updatesCategory() {
        StoreModel.Category c = new StoreModel.Category();
        c.id = CATEGORY_UPDATES;
        c.name = "可更新";
        c.icon = "updates";
        return c;
    }

    private int countOf(String id) {
        return CATEGORY_UPDATES.equals(id) ? updatableCount : model.countOf(id);
    }

    public void setSelected(String id) {
        selectedId = id;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_nav, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        StoreModel.Category c = items.get(position);
        boolean updates = CATEGORY_UPDATES.equals(c.id);
        h.name.setText(updates ? h.itemView.getContext().getString(R.string.nav_updates) : c.name);
        h.count.setText(String.valueOf(countOf(c.id)));
        boolean selected = c.id.equals(selectedId);
        h.itemView.setSelected(selected);
        h.icon.setImageResource(IconRes.of(c.icon));
        h.icon.setSelected(selected);
        h.name.setSelected(selected);
        h.count.setSelected(selected);
        h.itemView.setOnClickListener(v -> {
            if (!c.id.equals(selectedId)) {
                selectedId = c.id;
                notifyDataSetChanged();
                callback.onCategorySelected(c);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final TextView count;

        Holder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.ivNavIcon);
            name = itemView.findViewById(R.id.tvNavName);
            count = itemView.findViewById(R.id.tvNavCount);
        }
    }
}
