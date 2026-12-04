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

    public interface Callback {
        void onCategorySelected(StoreModel.Category category);
    }

    private final List<StoreModel.Category> items = new ArrayList<>();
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
        for (StoreModel.Category c : model.categories) {
            if ("all".equals(c.id) || model.countOf(c.id) > 0) {
                items.add(c);
            }
        }
        notifyDataSetChanged();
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
        h.name.setText(c.name);
        h.count.setText(String.valueOf(model.countOf(c.id)));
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
