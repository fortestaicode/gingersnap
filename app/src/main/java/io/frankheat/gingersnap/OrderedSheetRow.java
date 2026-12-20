package io.frankheat.gingersnap;

import android.content.Context;
import com.google.android.material.button.MaterialButton;

/** A selectable row with item actions and a drag handle. */
final class OrderedSheetRow extends SheetChoiceRow {
    final MaterialButton more, handle;

    OrderedSheetRow(Context context) {
        super(context);
        more = icon(R.drawable.ic_more);
        handle = icon(R.drawable.ic_drag_handle);
        // Keep taps off the row. Assistive technologies reorder via actions on the row.
        handle.setClickable(true);
        handle.setFocusable(false);
        handle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(more, new LayoutParams(dp(48), dp(48)));
        addView(handle, new LayoutParams(dp(48), dp(48)));
    }

    private MaterialButton icon(int resource) {
        var button =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
        button.setIconResource(resource);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setIconPadding(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setInsetTop(0);
        button.setInsetBottom(0);
        return button;
    }
}
