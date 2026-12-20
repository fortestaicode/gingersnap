package io.frankheat.gingersnap;

import android.content.Context;
import android.widget.*;
import androidx.recyclerview.widget.*;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.*;
import com.google.android.material.color.MaterialColors;

/** Common window sizing, toolbar, list spacing and initial selection reveal. */
final class OrderedSheetPanel extends LinearLayout {
    final MaterialToolbar toolbar;
    final RecyclerView list;

    OrderedSheetPanel(Context context, String title, String close, Runnable dismiss, int listId) {
        super(context);
        setOrientation(VERTICAL);
        toolbar = new MaterialToolbar(context);
        toolbar.setTitle(title);
        toolbar.setNavigationIcon(R.drawable.ic_close);
        toolbar.setNavigationIconTint(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(close);
        toolbar.setNavigationOnClickListener(v -> dismiss.run());
        addView(toolbar, new LayoutParams(-1, dp(56)));
        list = new RecyclerView(context);
        list.setId(listId);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setPadding(dp(12), 0, dp(12), dp(20));
        list.setClipToPadding(false);
        if (list.getItemAnimator() instanceof SimpleItemAnimator animator)
            animator.setSupportsChangeAnimations(false);
        addView(list, new LayoutParams(-1, 0, 1));
    }

    void install(BottomSheetDialog dialog) {
        install(dialog, maxHeight());
    }

    private int maxHeight() {
        return (int) (getResources().getDisplayMetrics().heightPixels * .70);
    }

    void install(BottomSheetDialog dialog, int height) {
        dialog.setContentView(this);
        setLayoutParams(new FrameLayout.LayoutParams(-1, height));
        if (height == LayoutParams.WRAP_CONTENT) dialog.getBehavior().setMaxHeight(maxHeight());
        dialog.getBehavior().setSkipCollapsed(true);
    }

    void expand(BottomSheetDialog dialog) {
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
    }

    void revealSelection(int index) {
        if (index >= 0) list.scrollToPosition(index);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
