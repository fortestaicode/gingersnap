package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.textview.MaterialTextView;

/** Shared selection, spacing and actions for reorderable request and note sheets. */
final class OrderedSheetRow extends LinearLayout {
    final MaterialRadioButton radio;
    final MaterialTextView title, subtitle;
    final MaterialButton more, handle;

    OrderedSheetRow(Context context) {
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(4), dp(4), dp(4), dp(4));
        setMinimumHeight(dp(72));
        var params = new RecyclerView.LayoutParams(-1, -2);
        params.bottomMargin = dp(4);
        setLayoutParams(params);
        radio = new MaterialRadioButton(context);
        radio.setClickable(false);
        radio.setFocusable(false);
        radio.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(radio, new LayoutParams(dp(48), dp(48)));
        var labels = new LinearLayout(context);
        labels.setOrientation(VERTICAL);
        title = new MaterialTextView(context);
        title.setTextSize(16);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        subtitle = new MaterialTextView(context);
        subtitle.setTextSize(12);
        subtitle.setTextColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnSurfaceVariant));
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(title);
        labels.addView(subtitle);
        addView(labels, new LayoutParams(0, -2, 1));
        more = icon(R.drawable.ic_more);
        handle = icon(R.drawable.ic_drag_handle);
        // Keep taps off the row. Assistive technologies reorder via actions on the row.
        handle.setClickable(true);
        handle.setFocusable(false);
        handle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(more, new LayoutParams(dp(48), dp(48)));
        addView(handle, new LayoutParams(dp(48), dp(48)));
    }

    void bind(String label, String detail, boolean selected) {
        title.setText(label);
        subtitle.setText(detail);
        subtitle.setVisibility(detail == null ? GONE : VISIBLE);
        radio.setChecked(selected);
        var background = new GradientDrawable();
        background.setCornerRadius(dp(12));
        background.setColor(
                MaterialColors.getColor(
                        this,
                        selected
                                ? com.google.android.material.R.attr.colorPrimaryContainer
                                : com.google.android.material.R.attr.colorSurfaceContainerLow));
        setBackground(
                new RippleDrawable(
                        ColorStateList.valueOf(
                                MaterialColors.getColor(
                                        this, androidx.appcompat.R.attr.colorControlHighlight)),
                        background,
                        null));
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
