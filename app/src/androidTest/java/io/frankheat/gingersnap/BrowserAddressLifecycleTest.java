package io.frankheat.gingersnap;

import android.content.ClipboardManager;
import android.widget.EditText;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserAddressLifecycleTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    @Test
    public void cancelBeforeTheKeyboardCallbackKeepsSearchAndImeClosed() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        a.findViewById(R.id.browser_new_tab).performClick();
                        assertTrue(a.findViewById(R.id.browser_suggestions).isShown());
                        a.findViewById(R.id.browser_search_back).performClick();
                        assertFalse(a.findViewById(R.id.address).hasFocus());
                        assertFalse(a.findViewById(R.id.browser_suggestions).isShown());
                    });
            var settled = new AtomicBoolean();
            long end = System.currentTimeMillis() + 6000;
            while (!settled.get() && System.currentTimeMillis() < end) {
                scenario.onActivity(
                        a -> {
                            var insets =
                                    ViewCompat.getRootWindowInsets(a.findViewById(R.id.address));
                            settled.set(
                                    insets != null
                                            && !insets.isVisible(WindowInsetsCompat.Type.ime()));
                        });
                Thread.sleep(40);
            }
            assertTrue("A cancelled address focus reopened the keyboard", settled.get());
            scenario.onActivity(
                    a -> {
                        assertTrue(a.findViewById(R.id.navigation).isShown());
                        assertFalse(a.findViewById(R.id.browser_suggestions).isShown());
                    });
        }
    }

    @Test
    public void copyAndClearUseTheFullEditableAddressWithoutNavigating() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        String page = a.browserTabs.active().url;
                        EditText field = a.findViewById(R.id.address);
                        field.requestFocus();
                        String value = "https://example.test/path?key=value#fragment";
                        field.setText(value);
                        a.findViewById(R.id.browser_search_copy).performClick();
                        assertEquals(
                                value,
                                a.getSystemService(ClipboardManager.class)
                                        .getPrimaryClip()
                                        .getItemAt(0)
                                        .getText()
                                        .toString());
                        a.findViewById(R.id.browser_search_clear).performClick();
                        assertEquals("", field.getText().toString());
                        assertFalse(a.findViewById(R.id.browser_search_copy).isEnabled());
                        assertTrue(field.hasFocus());
                        assertEquals(page, a.browserTabs.active().url);
                        a.findViewById(R.id.browser_search_back).performClick();
                        assertFalse(field.hasFocus());
                    });
        }
    }
}
