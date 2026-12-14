package io.frankheat.gingersnap;

import android.view.View;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserInterceptToolbarTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    private Session session() {
        return Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
    }

    private android.graphics.Bitmap iconShape(
            com.google.android.material.button.MaterialButton button) {
        var icon = button.getIcon().getConstantState().newDrawable().mutate();
        icon.setTint(android.graphics.Color.BLACK);
        icon.setBounds(0, 0, 32, 32);
        var bitmap =
                android.graphics.Bitmap.createBitmap(
                        32, 32, android.graphics.Bitmap.Config.ARGB_8888);
        icon.draw(new android.graphics.Canvas(bitmap));
        return bitmap;
    }

    private void awaitProxy() throws Exception {
        long until = android.os.SystemClock.uptimeMillis() + 10000;
        while ((session().engine == null || !session().engine.running())
                && android.os.SystemClock.uptimeMillis() < until) Thread.sleep(50);
        assertTrue(session().engine != null && session().engine.running());
    }

    @Test
    public void toolbarTogglesTheSameInterceptionStateAndLongPressOpensTheQueue() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            awaitProxy();
            scenario.onActivity(
                    a -> {
                        session().engine.setIntercept(false);
                        var control =
                                (com.google.android.material.button.MaterialButton)
                                        a.findViewById(R.id.browser_intercept);
                        a.findViewById(R.id.browser_intercept).performClick();
                        var onIcon = iconShape(control);
                        assertTrue(session().engine.intercepting());
                        assertTrue(a.findViewById(R.id.browser_intercept).isSelected());
                        a.findViewById(R.id.browser_intercept).performClick();
                        assertFalse(session().engine.intercepting());
                        assertFalse(a.findViewById(R.id.browser_intercept).isSelected());
                        var offIcon = iconShape(control);
                        assertFalse(onIcon.sameAs(offIcon));
                        onIcon.recycle();
                        offIcon.recycle();
                        a.findViewById(R.id.browser_intercept).performLongClick();
                        assertEquals(
                                R.id.nav_tools,
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .getSelectedItemId());
                        assertTrue(a.findViewById(R.id.intercept_switch).isShown());
                    });
        }
    }

    @Test
    public void pendingBadgeTracksTheRealProxyQueue() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            awaitProxy();
            var engine = session().engine;
            engine.setInterceptionPolicy(InterceptPolicy.defaults());
            scenario.onActivity(
                    a -> {
                        engine.setIntercept(false);
                        a.findViewById(R.id.browser_intercept).performClick();
                    });
            try (var socket = new java.net.Socket("127.0.0.1", engine.port())) {
                socket.getOutputStream()
                        .write(
                                "GET http://127.0.0.1:9/toolbar-fixture HTTP/1.1\r\nHost: 127.0.0.1:9\r\n\r\n"
                                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                socket.getOutputStream().flush();
                long until = android.os.SystemClock.uptimeMillis() + 5000;
                while (engine.pending().isEmpty() && android.os.SystemClock.uptimeMillis() < until)
                    Thread.sleep(50);
                assertEquals(1, engine.pending().size());
                var badgeVisible = new java.util.concurrent.atomic.AtomicBoolean();
                until = android.os.SystemClock.uptimeMillis() + 5000;
                while (!badgeVisible.get() && android.os.SystemClock.uptimeMillis() < until) {
                    scenario.onActivity(
                            a ->
                                    badgeVisible.set(
                                            a.findViewById(R.id.browser_intercept_count)
                                                    .isShown()));
                    Thread.sleep(50);
                }
                scenario.onActivity(
                        a -> {
                            assertTrue(a.findViewById(R.id.browser_intercept_count).isShown());
                            assertTrue(
                                    a.findViewById(R.id.browser_intercept)
                                            .getContentDescription()
                                            .toString()
                                            .endsWith(
                                                    a.getResources()
                                                            .getQuantityString(
                                                                    R.plurals
                                                                            .browser_intercept_pending,
                                                                    1,
                                                                    1)));
                            assertEquals(
                                    "1",
                                    ((android.widget.TextView)
                                                    a.findViewById(R.id.browser_intercept_count))
                                            .getText()
                                            .toString());
                            float density = a.getResources().getDisplayMetrics().density;
                            for (int id :
                                    new int[] {
                                        R.id.browser_new_tab,
                                        R.id.browser_tabs,
                                        R.id.browser_intercept,
                                        R.id.browser_menu
                                    }) {
                                View button = a.findViewById(id);
                                assertEquals(Math.round(40 * density), button.getWidth());
                                assertEquals(Math.round(48 * density), button.getHeight());
                            }
                            int available =
                                    a.findViewById(R.id.browser_address_bar).getWidth()
                                            - Math.round(172 * density);
                            assertTrue(
                                    a.findViewById(R.id.browser_address_gestures).getWidth()
                                            >= available - 2);
                        });
                var bitmap =
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .takeScreenshot();
                if (bitmap != null) {
                    try (var out =
                            new java.io.FileOutputStream(
                                    new java.io.File(
                                            InstrumentationRegistry.getInstrumentation()
                                                    .getTargetContext()
                                                    .getCacheDir(),
                                            "browser-intercept-preview.png"))) {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                    } finally {
                        bitmap.recycle();
                    }
                }
                engine.decide(engine.pending().get(0).key(), null);
            } finally {
                engine.setIntercept(false);
            }
        }
    }

    @Test
    public void proxyOffDoesNotEnableInterception() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            awaitProxy();
            session().changeProxyEnabled(false).get(10, TimeUnit.SECONDS);
            scenario.onActivity(
                    a -> {
                        a.findViewById(R.id.browser_intercept).performClick();
                        assertFalse(session().engine.intercepting());
                        assertFalse(a.findViewById(R.id.browser_intercept).isSelected());
                    });
        }
    }

    @Test
    public void editingRestoresTheWholeUrlAndHidesToolbarActions() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        EditText field = a.findViewById(R.id.address);
                        field.clearFocus();
                        String url = "https://example.test/path?next=http%3A%2F%2Fother.test";
                        field.setText(url);
                        BrowserAddressPresentation.update(field, false);
                        assertEquals(url, field.getText().toString());
                        assertEquals(
                                1,
                                field.getText()
                                        .getSpans(
                                                0,
                                                field.length(),
                                                BrowserAddressPresentation.SchemeSpan.class)
                                        .length);
                        field.requestFocus();
                        assertEquals(url, field.getText().toString());
                        assertEquals(
                                0,
                                field.getText()
                                        .getSpans(
                                                0,
                                                field.length(),
                                                BrowserAddressPresentation.SchemeSpan.class)
                                        .length);
                        assertFalse(a.findViewById(R.id.browser_intercept).isShown());
                        a.getOnBackPressedDispatcher().onBackPressed();
                        assertTrue(a.findViewById(R.id.browser_intercept).isShown());
                    });
        }
    }

    @Test
    public void httpIndicatorAndVisualSchemeRemovalNeverChangeNavigationText() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        EditText field = a.findViewById(R.id.address);
                        for (String url :
                                new String[] {
                                    "http://example.test/path",
                                    "https://example.test/path",
                                    "about:blank",
                                    "example query"
                                }) {
                            field.setText(url);
                            BrowserAddressPresentation.update(field, false);
                            assertEquals(url, field.getText().toString());
                            var spans =
                                    field.getText()
                                            .getSpans(
                                                    0,
                                                    field.length(),
                                                    BrowserAddressPresentation.SchemeSpan.class);
                            assertEquals(url.startsWith("http") ? 1 : 0, spans.length);
                            if (spans.length > 0)
                                assertEquals(
                                        0,
                                        spans[0].getSize(
                                                field.getPaint(),
                                                field.getText(),
                                                0,
                                                field.getText().getSpanEnd(spans[0]),
                                                null));
                            BrowserAddressPresentation.update(field, true);
                            assertEquals(url, field.getText().toString());
                        }
                    });
        }
    }
}
