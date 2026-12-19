package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.color.MaterialColors;

/** One compact reading toolbar; adaptive panes keep their existing message instances. */
@android.annotation.SuppressLint("ViewConstructor")
final class MessagePaneLayout extends LinearLayout {
    final TabLayout tabs;
    private final View requestOptions, responseOptions, requestContent;
    private View empty;
    private final LinearLayout panes,
            readBar,
            requestPane,
            responsePane,
            requestHeading,
            responseHeading;
    private final View divider;
    private final MessageTabSwipe swipe;
    private View contextLabel;
    private final java.util.List<View> trailing = new java.util.ArrayList<>();
    private Runnable requestTop = () -> {}, responseTop = () -> {};
    private java.util.function.Consumer<Boolean> activePane = value -> {};
    private boolean optionsVisible = true;
    private View inlineActions, leading;
    private boolean wide, response, available = true, singleVersions;
    private LinearLayout externalOptions;

    MessagePaneLayout(
            Context context,
            View request,
            View reply,
            View requestOptions,
            View responseOptions,
            ViewGroup previousControls,
            int tabsId,
            int requestId,
            int responseId) {
        super(context);
        setOrientation(VERTICAL);
        requestContent = request;
        this.requestOptions = requestOptions;
        this.responseOptions = responseOptions;
        readBar = new LinearLayout(context);
        readBar.setId(R.id.message_read_controls);
        readBar.setGravity(Gravity.CENTER_VERTICAL);
        int inset = getResources().getDimensionPixelSize(R.dimen.tool_content_inset);
        readBar.setPadding(inset, 0, inset, 0);
        readBar.setBackgroundColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorSurfaceContainerLow));
        addView(readBar, new LayoutParams(-1, dp(48)));
        if (reply != null) {
            tabs =
                    new TabLayout(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    context, R.style.ThemeOverlay_Gingersnap_ToolSelector));
            tabs.setId(tabsId);
            tabs.setTabMode(TabLayout.MODE_FIXED);
            tabs.setTabGravity(TabLayout.GRAVITY_FILL);
            ExpressiveUi.selector(tabs, false, 4);
            tabs.addTab(tabs.newTab().setText(R.string.ui_request));
            tabs.addTab(tabs.newTab().setText(R.string.ui_response));
            swipe = new MessageTabSwipe(tabs);
            readBar.addView(tabs, new LayoutParams(0, -1, 1));
            tabs.addOnTabSelectedListener(
                    new TabLayout.OnTabSelectedListener() {
                        public void onTabSelected(TabLayout.Tab tab) {
                            showResponse(tab.getPosition() == 1);
                        }

                        public void onTabUnselected(TabLayout.Tab tab) {}

                        public void onTabReselected(TabLayout.Tab tab) {
                            if (tab.getPosition() == 0) requestTop.run();
                            else responseTop.run();
                        }
                    });
        } else {
            tabs = null;
            swipe = null;
            contextLabel = new View(context);
            readBar.addView(contextLabel, new LayoutParams(0, -1, 1));
        }
        move(requestOptions, readBar);
        if (responseOptions != null) move(responseOptions, readBar);
        panes = new LinearLayout(context);
        panes.setOrientation(HORIZONTAL);
        addView(panes, new LayoutParams(-1, 0, 1));
        requestHeading = heading(R.string.ui_request);
        requestPane = pane(request, requestHeading, requestId);
        panes.addView(requestPane, new LayoutParams(-1, -1));
        divider = new View(context);
        divider.setBackgroundColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOutlineVariant));
        panes.addView(divider, new LayoutParams(dp(1), -1));
        if (reply != null) {
            responseHeading = heading(R.string.ui_response);
            responsePane = pane(reply, responseHeading, responseId);
            panes.addView(responsePane, new LayoutParams(-1, -1));
        } else {
            responseHeading = null;
            responsePane = null;
        }
        render();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        return swipe != null && !wide && swipe.intercept(event, readBar, panes);
    }

    @Override
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    public boolean onTouchEvent(MotionEvent event) {
        // Empty space in the editor may have no child touch target.
        return swipe != null && !wide && swipe.touch(event) || super.onTouchEvent(event);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (swipe != null) swipe.cancel();
        super.onDetachedFromWindow();
    }

    void singleVersions(View picker, boolean visible) {
        singleVersions = visible;
        picker.setVisibility(visible ? VISIBLE : GONE);
        if (visible && contextLabel != picker) context(picker);
        render();
    }

    void versions(
            boolean reply,
            boolean changed,
            boolean original,
            java.util.function.Consumer<Boolean> selected) {
        if (tabs == null) return;
        TabLayout.Tab tab = tabs.getTabAt(reply ? 1 : 0);
        LinearLayout heading = reply ? responseHeading : requestHeading;
        var title =
                (android.widget.TextView)
                        heading.getChildAt(
                                leading != null && leading.getParent() == heading ? 1 : 0);
        String label =
                changed
                        ? MessageVersionPicker.label(getContext(), reply, original)
                        : getContext()
                                .getString(reply ? R.string.ui_response : R.string.ui_request);
        title.setText(label);
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, changed ? R.drawable.ic_down : 0, 0);
        title.setCompoundDrawablePadding(dp(4));
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
                title, title.getTextColors());
        title.setOnClickListener(
                changed ? v -> MessageVersionPicker.show(v, reply, original, selected) : null);
        if (!changed) {
            tab.setCustomView(null);
            tab.setText(label);
            return;
        }
        com.google.android.material.textview.MaterialTextView text =
                tab.getCustomView()
                                instanceof
                                com.google.android.material.textview.MaterialTextView view
                        ? view
                        : new com.google.android.material.textview.MaterialTextView(getContext());
        text.setText(label);
        text.setTextSize(14);
        text.setGravity(Gravity.CENTER);
        text.setSingleLine(false);
        text.setMaxLines(2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        var arrow =
                androidx.appcompat.content.res.AppCompatResources.getDrawable(
                        getContext(), R.drawable.ic_down);
        arrow.setBounds(0, 0, dp(16), dp(16));
        text.setCompoundDrawablesRelative(null, null, arrow, null);
        text.setCompoundDrawablePadding(dp(4));
        text.setPadding(dp(4), 0, dp(4), 0);
        text.setMinHeight(dp(48));
        text.setTextColor(tabs.getTabTextColors());
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
                text, tabs.getTabTextColors());
        text.setOnClickListener(
                v -> {
                    if (!tab.isSelected()) tab.select();
                    MessageVersionPicker.show(v, reply, original, selected);
                });
        tab.setText(label);
        tab.setContentDescription(label);
        tab.setCustomView(text);
        View tabView = ((android.view.ViewGroup) tabs.getChildAt(0)).getChildAt(tab.getPosition());
        tabView.setPaddingRelative(
                dp(4), tabView.getPaddingTop(), dp(4), tabView.getPaddingBottom());
    }

    private void move(View view, LinearLayout parent) {
        if (view.getParent() == parent) return;
        if (view.getParent() instanceof ViewGroup old) old.removeView(view);
        parent.addView(view, new LayoutParams(-2, dp(48)));
    }

    void optionsVisible(boolean value) {
        optionsVisible = value;
        render();
    }

    void inlineActions(View view, boolean value) {
        if (value) {
            inlineActions = view;
            move(view, wide ? requestHeading : readBar);
        } else if (inlineActions == view) inlineActions = null;
        render();
    }

    void leading(View view) {
        leading = view;
        moveLeading();
    }

    private void moveLeading() {
        if (leading == null) return;
        var host = wide ? requestHeading : readBar;
        if (leading.getParent() instanceof ViewGroup old) old.removeView(leading);
        host.addView(leading, 0, new LayoutParams(dp(48), dp(48)));
    }

    View readingBar() {
        return readBar;
    }

    int readingChromeHeight() {
        View heading = wide ? requestHeading : readBar;
        return heading.getVisibility() == VISIBLE ? heading.getHeight() : 0;
    }

    void singleOptionsHost(LinearLayout host) {
        if (tabs != null) return;
        externalOptions = host;
        move(requestOptions, host == null ? readBar : host);
        if (host != null) {
            host.removeView(requestOptions);
            host.addView(requestOptions, 0, new LayoutParams(-2, dp(48)));
        }
        render();
    }

    void empty(View view) {
        empty = view;
        requestPane.addView(view, new LayoutParams(-1, 0, 1));
        render();
    }

    void context(View label) {
        if (tabs != null) return;
        if (contextLabel != null) readBar.removeView(contextLabel);
        contextLabel = label;
        if (label.getParent() instanceof ViewGroup old) old.removeView(label);
        readBar.addView(label, 0, new LayoutParams(0, -1, 1));
    }

    void trailing(View view) {
        trailing.add(view);
        move(view, wide ? requestHeading : readBar);
        render();
    }

    private LinearLayout pane(View content, View heading, int id) {
        var pane = new LinearLayout(getContext());
        pane.setOrientation(VERTICAL);
        if (id != View.NO_ID) pane.setId(id);
        pane.addView(heading, new LayoutParams(-1, dp(48)));
        pane.addView(content, new LayoutParams(-1, 0, 1));
        return pane;
    }

    private LinearLayout heading(int title) {
        var heading = new LinearLayout(getContext());
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(dp(16), 0, dp(8), 0);
        var label = new com.google.android.material.textview.MaterialTextView(getContext());
        label.setText(title);
        label.setTextSize(14);
        heading.addView(label, new LayoutParams(0, -2, 1));
        return heading;
    }

    void onScrollToTop(Runnable request, Runnable reply) {
        requestTop = request;
        responseTop = reply;
        requestHeading.setOnClickListener(
                v -> {
                    showResponse(false);
                    requestTop.run();
                });
        requestHeading.setContentDescription(getContext().getString(R.string.shortcut_request_top));
        if (responseHeading != null) {
            responseHeading.setOnClickListener(
                    v -> {
                        showResponse(true);
                        responseTop.run();
                    });
            responseHeading.setContentDescription(
                    getContext().getString(R.string.shortcut_response_top));
        }
    }

    void select(boolean reply) {
        if (tabs != null && tabs.getSelectedTabPosition() != (reply ? 1 : 0))
            tabs.getTabAt(reply ? 1 : 0).select();
        showResponse(reply);
    }

    boolean wide() {
        return wide;
    }

    void requestAvailable(boolean value) {
        available = value;
        render();
    }

    void onActivePaneChanged(java.util.function.Consumer<Boolean> listener) {
        activePane = listener;
    }

    void showResponse(boolean value) {
        response = value;
        activePane.accept(value);
        render();
    }

    private void render() {
        if (wide) {
            styleHeading(requestHeading, !response);
            if (responseHeading != null) styleHeading(responseHeading, response);
        }

        if (empty != null) {
            empty.setVisibility(available ? GONE : VISIBLE);
            requestContent.setVisibility(available ? VISIBLE : GONE);
        }
        readBar.setVisibility(
                wide
                                || externalOptions != null
                                || tabs == null
                                        && !optionsVisible
                                        && inlineActions == null
                                        && !singleVersions
                        ? GONE
                        : VISIBLE);
        requestPane.setVisibility(wide || !response ? VISIBLE : GONE);
        requestHeading.setVisibility(wide ? VISIBLE : GONE);
        divider.setVisibility(wide ? VISIBLE : GONE);
        if (responsePane != null) {
            responsePane.setVisibility(wide || response ? VISIBLE : GONE);
            responseHeading.setVisibility(wide ? VISIBLE : GONE);
            tabs.setVisibility(wide ? GONE : VISIBLE);
        }
        requestOptions.setVisibility(
                optionsVisible && (wide || !response) && available ? VISIBLE : GONE);
        if (responseOptions != null)
            responseOptions.setVisibility(optionsVisible && (wide || response) ? VISIBLE : GONE);
    }

    private void styleHeading(LinearLayout heading, boolean active) {
        heading.setBackgroundColor(
                MaterialColors.getColor(
                        this,
                        active
                                ? com.google.android.material.R.attr.colorSurfaceContainer
                                : com.google.android.material.R.attr.colorSurface));
        ((android.widget.TextView)
                        heading.getChildAt(
                                leading != null && leading.getParent() == heading ? 1 : 0))
                .setTextColor(
                        MaterialColors.getColor(
                                this,
                                active
                                        ? com.google.android.material.R.attr.colorOnPrimaryContainer
                                        : com.google.android.material.R.attr
                                                .colorOnSurfaceVariant));
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        adapt(MeasureSpec.getSize(widthSpec));
        super.onMeasure(widthSpec, heightSpec);
    }

    private void adapt(int width) {
        boolean next =
                responsePane != null && AdaptiveLayout.expanded(getContext()) && width >= dp(900);
        if (wide == next) return;
        swipe.cancel();
        wide = next;
        move(requestOptions, wide ? requestHeading : readBar);
        move(responseOptions, wide ? responseHeading : readBar);
        for (View view : trailing) move(view, wide ? requestHeading : readBar);
        if (inlineActions != null) move(inlineActions, wide ? requestHeading : readBar);
        moveLeading();
        requestPane.setLayoutParams(new LayoutParams(wide ? 0 : -1, -1, wide ? 1 : 0));
        responsePane.setLayoutParams(new LayoutParams(wide ? 0 : -1, -1, wide ? 1 : 0));
        if (!wide && tabs.getSelectedTabPosition() != (response ? 1 : 0))
            tabs.getTabAt(response ? 1 : 0).select();
        render();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
