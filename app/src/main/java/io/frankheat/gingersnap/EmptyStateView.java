package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;

/** A state explains what happened and offers the next useful action. */
@android.annotation.SuppressLint("ViewConstructor")
final class EmptyStateView extends ScrollView {
    private final MaterialTextView title, description;
    private final MaterialButton action;

    EmptyStateView(Context context) {
        super(context);
        setFillViewport(true);
        setClipToPadding(false);
        var content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(24), dp(24), dp(24), dp(24));
        addView(content, new ScrollView.LayoutParams(-1, -1));
        title = new MaterialTextView(context);
        title.setTextSize(20);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setTextColor(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface));
        content.addView(title, new LinearLayout.LayoutParams(-1, -2));
        description = new MaterialTextView(context);
        description.setTextSize(14);
        description.setGravity(Gravity.CENTER);
        description.setTextColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnSurfaceVariant));
        description.setLineSpacing(dp(3), 1);
        var body = new LinearLayout.LayoutParams(-1, -2);
        body.topMargin = dp(8);
        content.addView(description, body);
        action =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TonalButton));
        action.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(
                        MaterialColors.getColor(
                                this, com.google.android.material.R.attr.colorPrimaryContainer)));
        action.setTextColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnPrimaryContainer));
        action.setId(R.id.ux_empty_action);
        action.setAllCaps(false);
        action.setMinHeight(dp(48));
        var params = new LinearLayout.LayoutParams(-2, -2);
        params.topMargin = dp(16);
        content.addView(action, params);
    }

    void show(int heading, int body, int label, Runnable next) {
        title.setText(heading);
        description.setText(body);
        description.setVisibility(body == 0 ? GONE : VISIBLE);
        action.setVisibility(label == 0 ? GONE : VISIBLE);
        if (label != 0) action.setText(label);
        action.setOnClickListener(next == null ? null : v -> next.run());
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
