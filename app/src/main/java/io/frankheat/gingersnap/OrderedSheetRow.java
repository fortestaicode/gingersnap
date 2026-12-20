package io.frankheat.gingersnap;

import android.content.Context;
import android.view.MotionEvent;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;

/** A selectable row with item actions and a drag handle. */
final class OrderedSheetRow extends SheetChoiceRow {
    final MaterialButton more, handle;

    OrderedSheetRow(Context context) {
        super(context);
        more = addIcon(R.drawable.ic_more);
        handle = addIcon(R.drawable.ic_drag_handle);
        // Keep taps off the row. Assistive technologies reorder via actions on the row.
        handle.setClickable(true);
        handle.setFocusable(false);
        handle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    // This handle starts a drag only. The row exposes separate accessible move actions.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    void bindDrag(
            RecyclerView list,
            RecyclerView.ViewHolder holder,
            ItemTouchHelper drag,
            int id,
            int description) {
        handle.setId(id);
        handle.setContentDescription(getContext().getString(description));
        handle.setTooltipText(handle.getContentDescription());
        handle.setOnTouchListener(
                (v, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        list.getParent().requestDisallowInterceptTouchEvent(true);
                        drag.startDrag(holder);
                    }
                    return false;
                });
    }
}
