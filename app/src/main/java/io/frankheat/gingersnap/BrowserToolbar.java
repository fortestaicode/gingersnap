package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import androidx.core.view.ViewCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textview.MaterialTextView;

/** Browser chrome with state supplied by the browser and interception owners. */
final class BrowserToolbar {
    private final Context context;
    private final ScreenWidgets widgets;
    final MaterialCardView pendingBanner;
    private final MaterialButton newTabButton, tabsButton, browserIntercept;
    private final FrameLayout tabsControl, browserInterceptControl;
    private final MaterialTextView tabsCount, browserInterceptCount, pendingText;
    private final View browserMore;
    private int pending;

    BrowserToolbar(
            Context context,
            ScreenWidgets widgets,
            LinearLayout urlRow,
            Runnable newTab,
            Runnable overview,
            Runnable toggleIntercept,
            Runnable openIntercept,
            Runnable menu) {
        this.context = context;
        this.widgets = widgets;
        newTabButton =
                widgets.browserIconButton(getString(R.string.tabs_new), R.drawable.ic_add, newTab);
        newTabButton.setId(R.id.browser_new_tab);
        urlRow.addView(newTabButton);
        tabsButton =
                widgets.browserIconButton(
                        getString(R.string.tabs_title), R.drawable.ic_tabs, overview);
        tabsButton.setId(R.id.browser_tabs);
        tabsButton.setIconTint(
                ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        FrameLayout tabsFrame = new FrameLayout(context);
        tabsControl = tabsFrame;
        tabsFrame.addView(tabsButton, new FrameLayout.LayoutParams(-1, -1));
        tabsCount = widgets.text("1", 10, false);
        tabsCount.setGravity(Gravity.CENTER);
        tabsCount.setIncludeFontPadding(false);
        tabsCount.setLineSpacing(0, 1);
        tabsCount.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tabsFrame.addView(tabsCount, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams tabsParams = new LinearLayout.LayoutParams(dp(40), dp(48));
        urlRow.addView(tabsControl, tabsParams);
        MaterialButton more =
                widgets.browserIconButton(
                        getString(R.string.browser_menu), R.drawable.ic_more, menu);
        more.setId(R.id.browser_menu);
        browserInterceptControl = new FrameLayout(context);
        browserIntercept =
                widgets.browserIconButton(
                        getString(R.string.browser_intercept_enable),
                        R.drawable.ic_play,
                        toggleIntercept);
        browserIntercept.setId(R.id.browser_intercept);
        browserIntercept.setCornerRadius(dp(20));
        browserIntercept.setOnLongClickListener(
                v -> {
                    openIntercept.run();
                    return true;
                });
        browserInterceptControl.addView(
                browserIntercept, new FrameLayout.LayoutParams(dp(40), dp(48)));
        browserInterceptCount = widgets.text("", 10, true);
        browserInterceptCount.setId(R.id.browser_intercept_count);
        browserInterceptCount.setGravity(Gravity.CENTER);
        browserInterceptCount.setIncludeFontPadding(false);
        browserInterceptCount.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var badgeBackground = new android.graphics.drawable.GradientDrawable();
        badgeBackground.setCornerRadius(dp(10));
        badgeBackground.setColor(color(com.google.android.material.R.attr.colorSecondaryContainer));
        browserInterceptCount.setBackground(badgeBackground);
        browserInterceptCount.setTextColor(
                color(com.google.android.material.R.attr.colorOnSecondaryContainer));
        var badgeParams = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP | Gravity.END);
        browserInterceptControl.addView(browserInterceptCount, badgeParams);
        browserInterceptCount.setVisibility(View.GONE);
        urlRow.addView(browserInterceptControl, new LinearLayout.LayoutParams(dp(40), dp(48)));
        browserMore = more;
        urlRow.addView(more);
        pendingBanner = widgets.card();
        LinearLayout notice = widgets.row();
        notice.setPadding(dp(16), dp(8), dp(8), dp(8));
        pendingText = widgets.text("", 14, true);
        notice.addView(pendingText, new LinearLayout.LayoutParams(0, -2, 1));
        notice.addView(widgets.button(getString(R.string.ui_open), true, openIntercept));
        pendingBanner.addView(notice);
        LinearLayout.LayoutParams noticeParams = new LinearLayout.LayoutParams(-1, -2);
        noticeParams.setMargins(dp(12), dp(6), dp(12), dp(6));
        pendingBanner.setLayoutParams(noticeParams);
        pendingBanner.setVisibility(View.GONE);
    }

    void renderTabs(int count) {
        newTabButton.setEnabled(count < BrowserState.MAX_TABS);
        tabsCount.setText(Integer.toString(count));
        tabsButton.setContentDescription(
                context.getResources().getQuantityString(R.plurals.tabs_open_count, count, count));
    }

    void renderInterception(boolean enabled, int count, boolean searching) {
        pending = count;
        String pendingLabel =
                context.getResources()
                        .getQuantityString(R.plurals.browser_intercept_pending, count, count);
        pendingText.setText(pendingLabel);
        browserIntercept.setSelected(enabled);
        browserIntercept.setIconResource(enabled ? R.drawable.ic_pause : R.drawable.ic_play);
        ViewCompat.setStateDescription(
                browserIntercept,
                getString(
                        enabled ? R.string.browser_intercept_on : R.string.browser_intercept_off));
        browserIntercept.setBackgroundTintList(
                ColorStateList.valueOf(android.graphics.Color.TRANSPARENT));
        browserIntercept.setIconTint(
                ColorStateList.valueOf(
                        color(
                                enabled
                                        ? androidx.appcompat.R.attr.colorPrimary
                                        : com.google.android.material.R.attr
                                                .colorOnSurfaceVariant)));
        String description =
                getString(
                        enabled
                                ? R.string.browser_intercept_disable
                                : R.string.browser_intercept_enable);
        if (count > 0) description += " · " + pendingLabel;
        browserIntercept.setContentDescription(description);
        browserIntercept.setTooltipText(description);
        browserInterceptCount.setText(count > 99 ? "99+" : String.valueOf(count));
        browserInterceptCount.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        showPending(searching);
    }

    void setSearching(boolean searching) {
        int visibility = searching ? View.GONE : View.VISIBLE;
        newTabButton.setVisibility(visibility);
        tabsControl.setVisibility(visibility);
        browserInterceptControl.setVisibility(visibility);
        browserMore.setVisibility(visibility);
        showPending(searching);
    }

    private void showPending(boolean searching) {
        pendingBanner.setVisibility(pending > 0 && !searching ? View.VISIBLE : View.GONE);
    }

    private int dp(int size) {
        return widgets.dp(size);
    }

    private int color(int attr) {
        return widgets.color(attr);
    }

    private String getString(int id, Object... arguments) {
        return context.getString(id, arguments);
    }
}
