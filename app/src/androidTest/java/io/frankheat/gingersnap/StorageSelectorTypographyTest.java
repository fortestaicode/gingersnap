package io.frankheat.gingersnap;

import android.content.res.Configuration;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class StorageSelectorTypographyTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void storageLabelsKeepTheSameSizeAcrossWidthsFontScalesAndSelection() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        for (float scale : new float[] {1f, 1.5f}) {
                            Configuration config =
                                    new Configuration(a.getResources().getConfiguration());
                            config.fontScale = scale;
                            var context =
                                    new ContextThemeWrapper(
                                            a.createConfigurationContext(config),
                                            R.style.Theme_Gingersnap);
                            var storage = new BrowserStorageView(context, null);
                            try {
                                TabLayout tabs = storage.findViewById(R.id.browser_storage_tabs);
                                float density = context.getResources().getDisplayMetrics().density;
                                for (int width : new int[] {240, 350, 700, 350}) {
                                    int px = Math.round(width * density),
                                            height = Math.round(600 * density);
                                    for (int i = 0; i < 4; i++) {
                                        storage.measure(
                                                View.MeasureSpec.makeMeasureSpec(
                                                        px, View.MeasureSpec.EXACTLY),
                                                View.MeasureSpec.makeMeasureSpec(
                                                        height, View.MeasureSpec.EXACTLY));
                                        storage.layout(0, 0, px, height);
                                    }
                                    for (int selected = 0;
                                            selected < tabs.getTabCount();
                                            selected++) {
                                        tabs.getTabAt(selected).select();
                                        for (int i = 0; i < tabs.getTabCount(); i++) {
                                            TextView label =
                                                    (TextView) tabs.getTabAt(i).getCustomView();
                                            assertNotNull(label);
                                            assertEquals(
                                                    TypedValue.applyDimension(
                                                            TypedValue.COMPLEX_UNIT_SP,
                                                            14,
                                                            context.getResources()
                                                                    .getDisplayMetrics()),
                                                    label.getTextSize(),
                                                    .01f);
                                            assertEquals(1, label.getMaxLines());
                                            assertEquals(i == selected, label.isSelected());
                                        }
                                    }
                                    if (width == 240)
                                        assertEquals(TabLayout.MODE_SCROLLABLE, tabs.getTabMode());
                                }
                            } finally {
                                storage.dispose();
                            }
                        }
                    });
        }
    }
}
