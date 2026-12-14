package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;

/** Project-owned traffic rules, reached through the customizable Tools navigation. */
@android.annotation.SuppressLint("ViewConstructor")
final class RulesView extends ScrollView {
    RulesView(Context context, Runnable scope, Runnable matchReplace) {
        super(context);
        setId(R.id.rules_screen);
        setFillViewport(true);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = getResources().getDimensionPixelSize(R.dimen.tool_content_inset);
        content.setPadding(inset, dp(12), inset, dp(24));
        addView(content, new ScrollView.LayoutParams(-1, -2));
        LinearLayout entries = new LinearLayout(context);
        entries.setOrientation(LinearLayout.VERTICAL);
        content.addView(entries, new LinearLayout.LayoutParams(-1, -2));
        AdaptiveLayout.readable(content, entries);
        entry(
                entries,
                R.id.rules_scope,
                R.string.scope_title,
                R.string.scope_summary,
                R.drawable.ic_filter,
                scope);
        entry(
                entries,
                R.id.rules_match_replace,
                R.string.match_replace_title,
                R.string.match_replace_summary,
                R.drawable.ic_tools,
                matchReplace);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private void entry(
            LinearLayout parent, int id, int title, int summary, int icon, Runnable open) {
        MaterialCardView card = new MaterialCardView(getContext());
        card.setId(id);
        card.setRadius(dp(24));
        card.setCardElevation(0);
        card.setStrokeWidth(0);
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> open.run());
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(20), dp(20), dp(20));
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        ImageView image = new ImageView(getContext());
        image.setImageResource(icon);
        image.setImageTintList(
                android.content.res.ColorStateList.valueOf(
                        color(androidx.appcompat.R.attr.colorPrimary)));
        row.addView(image, new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout text = new LinearLayout(getContext());
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams labels = new LinearLayout.LayoutParams(0, -2, 1);
        labels.setMargins(dp(20), 0, dp(12), 0);
        row.addView(text, labels);
        MaterialTextView heading = new MaterialTextView(getContext());
        heading.setText(title);
        heading.setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
        heading.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        text.addView(heading);
        MaterialTextView detail = new MaterialTextView(getContext());
        detail.setText(summary);
        detail.setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        detail.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        detail.setPadding(0, dp(4), 0, 0);
        text.addView(detail);
        ImageView arrow = new ImageView(getContext());
        arrow.setImageResource(R.drawable.ic_forward);
        arrow.setImageTintList(
                android.content.res.ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        row.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        card.addView(row);
        card.setContentDescription(
                getContext().getString(title) + ". " + getContext().getString(summary));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        parent.addView(card, params);
    }
}
