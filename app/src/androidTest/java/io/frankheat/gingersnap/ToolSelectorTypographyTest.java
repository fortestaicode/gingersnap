package io.frankheat.gingersnap;

import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ToolSelectorTypographyTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    private void assertTypography(TabLayout tabs) {
        float expected =
                android.util.TypedValue.applyDimension(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        14,
                        tabs.getResources().getDisplayMetrics());
        for (int i = 0; i < tabs.getTabCount(); i++) {
            TextView label = (TextView) tabs.getTabAt(i).getCustomView();
            assertNotNull(label);
            assertEquals(expected, label.getTextSize(), .01f);
            assertEquals(1, label.getMaxLines());
            assertTrue(label.getLineCount() <= 1);
            assertEquals(tabs.getTabAt(i).isSelected(), label.isSelected());
        }
    }

    @Test
    public void labelsKeepTheirSizeAcrossFirstOpeningSwitchesAndRecreation() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a ->
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .setSelectedItemId(R.id.nav_tools));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a -> {
                        TabLayout tabs = a.findViewById(R.id.tool_tabs);
                        assertTypography(tabs);
                        for (int i = 0; i < tabs.getTabCount(); i++) {
                            tabs.getTabAt(i).select();
                            assertTypography(tabs);
                        }
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser);
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        assertTypography(tabs);
                    });
            scenario.recreate();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a -> assertTypography(a.findViewById(R.id.tool_tabs)));
        }
    }

    @Test
    public void narrowFirstMeasurementAndModeChangesNeverShrinkLabels() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        var tabs =
                                new TabLayout(
                                        new androidx.appcompat.view.ContextThemeWrapper(
                                                a, R.style.ThemeOverlay_Gingersnap_ToolSelector));
                        ExpressiveUi.selector(tabs);
                        for (var tool : ToolLayout.defaults().order()) {
                            var tab = tabs.newTab().setText(tool.label);
                            ExpressiveUi.selectorLabel(tabs, tab);
                            tabs.addTab(tab);
                        }
                        for (int width : new int[] {240, 1200, 280, 1000}) {
                            tabs.setTabMode(TabLayout.MODE_FIXED);
                            int px =
                                    Math.round(
                                            width * a.getResources().getDisplayMetrics().density);
                            tabs.measure(
                                    View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(
                                            160, View.MeasureSpec.EXACTLY));
                            tabs.layout(0, 0, px, 160);
                            ExpressiveUi.fitSelector(tabs);
                            tabs.measure(
                                    View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(
                                            160, View.MeasureSpec.EXACTLY));
                            tabs.layout(0, 0, px, 160);
                            assertTypography(tabs);
                            if (width == 240)
                                assertEquals(TabLayout.MODE_SCROLLABLE, tabs.getTabMode());
                            if (width == 1200)
                                assertEquals(TabLayout.MODE_FIXED, tabs.getTabMode());
                        }
                    });
        }
    }
}
