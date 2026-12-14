package io.frankheat.gingersnap;

import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;

/** Persistent, non-dismissable feedback while disk-backed operations are suspended. */
@android.annotation.SuppressLint("ViewConstructor")
final class StorageNotice extends LinearLayout {
    StorageNotice(Context context, Runnable check) {
        super(context);
        setId(R.id.storage_notice);
        setGravity(Gravity.CENTER_VERTICAL);
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        setPadding(pad, pad / 2, pad, pad / 2);
        setBackgroundColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorErrorContainer));
        var message = new MaterialTextView(context);
        message.setText(R.string.storage_paused);
        message.setTextSize(14);
        message.setTextColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnErrorContainer));
        message.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(message, new LayoutParams(0, -2, 1));
        var retry =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        retry.setId(R.id.storage_check);
        retry.setText(R.string.storage_check);
        retry.setTextColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnErrorContainer));
        retry.setAllCaps(false);
        retry.setOnClickListener(v -> check.run());
        addView(retry, new LayoutParams(-2, -2));
        setVisibility(GONE);
    }
}
