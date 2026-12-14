package io.frankheat.gingersnap;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.appcompat.view.ContextThemeWrapper;
import com.google.android.material.tabs.TabLayout;
import java.util.function.BiConsumer;
import static io.frankheat.gingersnap.ToolLayout.Tool;

/** Owns the configured tool order, selected tab and adaptive selector geometry. */
final class ToolSelector {
    final ScrollChromeBar bar;
    private final Context context;
    private final ScreenWidgets widgets;
    private final AppSettings preferences;
    private final BiConsumer<Tool, Boolean> display;
    private final TabLayout toolTabs;
    private boolean rebuildingTools;

    ToolSelector(
            Context context,
            ScreenWidgets widgets,
            AppSettings preferences,
            BiConsumer<Tool, Boolean> display,
            Runnable reselect) {
        this.context = context;
        this.widgets = widgets;
        this.preferences = preferences;
        this.display = display;
        toolTabs =
                new TabLayout(
                        new ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_ToolSelector));
        toolTabs.setId(R.id.tool_tabs);
        toolTabs.setTabMode(TabLayout.MODE_FIXED);
        toolTabs.setTabGravity(TabLayout.GRAVITY_FILL);
        ExpressiveUi.selector(toolTabs);
        toolTabs.setSaveFromParentEnabled(false);
        // Switching selector modes can resize the strip after its parent has already laid out.
        toolTabs.getChildAt(0)
                .addOnLayoutChangeListener(
                        (v, l, t, r, b, ol, ot, or, ob) -> {
                            if (r - l != or - ol) revealSelectedTool();
                        });
        var toolTabParams = new FrameLayout.LayoutParams(-1, widgets.dp(56));
        int toolInset = context.getResources().getDimensionPixelSize(R.dimen.tool_content_inset);
        toolTabParams.setMargins(toolInset, widgets.dp(4), toolInset, widgets.dp(4));
        bar = new ScrollChromeBar(context, toolTabs, true, toolTabParams);
        bar.setId(R.id.tools_scroll_chrome);
        toolTabs.addOnTabSelectedListener(
                new TabLayout.OnTabSelectedListener() {
                    @Override
                    public void onTabSelected(TabLayout.Tab tab) {
                        if (!rebuildingTools) {
                            display.accept((Tool) tab.getTag(), true);
                            revealSelectedTool();
                        }
                    }

                    @Override
                    public void onTabUnselected(TabLayout.Tab tab) {}

                    @Override
                    public void onTabReselected(TabLayout.Tab tab) {
                        if (!rebuildingTools) reselect.run();
                    }
                });
    }

    private void revealSelectedTool() {
        toolTabs.post(
                () -> {
                    int position = toolTabs.getSelectedTabPosition();
                    ViewGroup strip = (ViewGroup) toolTabs.getChildAt(0);
                    if (position < 0 || position >= strip.getChildCount()) return;
                    View selected = strip.getChildAt(position);
                    toolTabs.setScrollPosition(position, 0, true);
                    int start = toolTabs.getScrollX(), end = start + toolTabs.getWidth();
                    if (selected.getRight() > end)
                        toolTabs.scrollTo(selected.getRight() - toolTabs.getWidth(), 0);
                    else if (selected.getLeft() < start) toolTabs.scrollTo(selected.getLeft(), 0);
                });
    }

    Tool selected() {
        TabLayout.Tab tab =
                toolTabs == null ? null : toolTabs.getTabAt(toolTabs.getSelectedTabPosition());
        return tab != null && tab.getTag() instanceof Tool tool ? tool : Tool.HISTORY;
    }

    void rebuild(Tool requested, boolean reveal) {
        ToolLayout layout = preferences.toolLayout();
        Tool selected = layout.visible().contains(requested) || reveal ? requested : Tool.HISTORY;
        rebuildingTools = true;
        toolTabs.removeAllTabs();
        TabLayout.Tab active = null;
        for (Tool tool : layout.order())
            if (layout.visible().contains(tool) || tool == selected) {
                TabLayout.Tab tab = toolTabs.newTab().setText(tool.label).setTag(tool);
                ExpressiveUi.selectorLabel(toolTabs, tab);
                toolTabs.addTab(tab, false);
                if (tool == selected) active = tab;
            }
        if (active != null) active.select();
        toolTabs.post(
                () -> {
                    ExpressiveUi.fitSelector(toolTabs);
                    revealSelectedTool();
                });
        rebuildingTools = false;
        display.accept(selected, false);
    }

    void show(Tool tool) {
        for (int i = 0; i < toolTabs.getTabCount(); i++) {
            TabLayout.Tab tab = toolTabs.getTabAt(i);
            if (tab != null && tab.getTag() == tool) {
                if (toolTabs.getSelectedTabPosition() != i) tab.select();
                return;
            }
        }
        rebuild(tool, true);
    }

    void updateGeometry(boolean compactKeyboard) {
        toolTabs.setVisibility(compactKeyboard ? View.GONE : View.VISIBLE);
        var params = toolTabs.getLayoutParams();
        int height = widgets.dp(AdaptiveLayout.expanded(context) ? 64 : 56);
        if (params.height != height) {
            params.height = height;
            toolTabs.setLayoutParams(params);
        }
    }
}
