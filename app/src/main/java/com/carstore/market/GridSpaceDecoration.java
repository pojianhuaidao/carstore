package com.carstore.market;

import android.graphics.Rect;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/** 网格等间距装饰 */
public class GridSpaceDecoration extends RecyclerView.ItemDecoration {

    private final int space;

    public GridSpaceDecoration(int spacePx) {
        this.space = spacePx;
    }

    @Override
    public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                               @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        int position = parent.getChildAdapterPosition(view);
        if (position < 0) {
            return;
        }
        int span = 1;
        int index = position;
        RecyclerView.LayoutManager lm = parent.getLayoutManager();
        if (lm instanceof GridLayoutManager) {
            GridLayoutManager glm = (GridLayoutManager) lm;
            span = Math.max(1, glm.getSpanCount());
            index = position % span;
        }
        outRect.left = index == 0 ? 0 : space / 2;
        outRect.right = index == span - 1 ? 0 : space / 2;
        outRect.top = position < span ? 0 : space;
        outRect.bottom = 0;
    }
}
