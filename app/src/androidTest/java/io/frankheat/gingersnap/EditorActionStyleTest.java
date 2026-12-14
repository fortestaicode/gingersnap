package io.frankheat.gingersnap;

import android.view.View;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.Rule;
import androidx.test.core.app.ActivityScenario;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EditorActionStyleTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    @Test
    public void everyFloatingActionSharesElevationAcrossStatesAndInlineRestoration()
            throws Exception {
        var views = new java.util.concurrent.atomic.AtomicReference<View[]>();
        var host = new java.util.concurrent.atomic.AtomicReference<android.app.Dialog>();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    context -> {
                        View[] actions = {
                            EditorActions.primary(
                                    context,
                                    View.NO_ID,
                                    R.string.ui_send,
                                    R.drawable.ic_send,
                                    () -> {}),
                            EditorActions.secondary(
                                    context,
                                    View.NO_ID,
                                    R.string.ui_drop,
                                    R.drawable.ic_close,
                                    () -> {}),
                            EditorActions.options(
                                    context, View.NO_ID, R.string.repeater_tab_options, () -> {})
                        };
                        var layout = new android.widget.LinearLayout(context);
                        for (View action : actions) {
                            action.setFocusable(false);
                            layout.addView(action);
                        }
                        var dialog = new android.app.Dialog(context);
                        dialog.setContentView(layout);
                        dialog.show();
                        views.set(actions);
                        host.set(dialog);
                    });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            try {
                scenario.onActivity(
                        context -> {
                            View[] actions = views.get();
                            float density = context.getResources().getDisplayMetrics().density;
                            for (View action : actions) {
                                assertZ(action, 2 * density, 0);
                                action.setPressed(true);
                                assertZ(action, 2 * density, 2 * density);
                                action.setPressed(false);
                                assertZ(action, 2 * density, 0);
                                action.setEnabled(false);
                                assertZ(action, 0, 0);
                                action.setEnabled(true);
                                assertZ(action, 2 * density, 0);
                                EditorActions.floating(action, false);
                                assertZ(action, 0, 0);
                                action.setPressed(true);
                                assertZ(action, 0, 0);
                                action.setPressed(false);
                                EditorActions.floating(action, true);
                                assertZ(action, 2 * density, 0);
                            }
                        });
            } finally {
                scenario.onActivity(a -> host.get().dismiss());
            }
        }
    }

    private void assertZ(View view, float elevation, float translation) {
        view.jumpDrawablesToCurrentState();
        assertEquals(elevation, view.getElevation(), .01f);
        assertEquals(translation, view.getTranslationZ(), .01f);
    }
}
