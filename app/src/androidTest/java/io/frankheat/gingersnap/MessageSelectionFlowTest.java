package io.frankheat.gingersnap;

import android.view.*;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.tabs.TabLayout;
import java.net.URI;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class MessageSelectionFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private ExchangeDetailsDialog details;

    @Before
    public void open() {
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void close() {
        if (details != null) scenario.onActivity(a -> details.dismiss());
        scenario.close();
    }

    private TextView text(int id) throws Exception {
        return text(id, "selectiontoken");
    }

    private TextView text(int id, String token) throws Exception {
        var result = new AtomicReference<TextView>();
        long end = System.currentTimeMillis() + 10000;
        do {
            scenario.onActivity(
                    a -> {
                        TextView view =
                                details == null ? a.findViewById(id) : details.findViewById(id);
                        if (view != null
                                && view.isShown()
                                && view.getLayout() != null
                                && view.getText().toString().contains(token)) result.set(view);
                    });
            if (result.get() != null) return result.get();
            Thread.sleep(40);
        } while (System.currentTimeMillis() < end);
        throw new AssertionError("Message not ready");
    }

    private void hold(TextView view) throws Exception {
        hold(view, "selectiontoken");
    }

    private void hold(TextView view, String token) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(350);
        var selected = new java.util.concurrent.atomic.AtomicBoolean();
        scenario.onActivity(a -> selected.set(view.getSelectionEnd() > view.getSelectionStart()));
        if (selected.get()) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Thread.sleep(250);
        }
        float[] point = new float[2];
        scenario.onActivity(
                a -> {
                    int offset =
                            view.getText().toString().indexOf(token)
                                    + Math.min(4, token.length() - 1);
                    int line = view.getLayout().getLineForOffset(offset);
                    int[] location = new int[2];
                    view.getLocationOnScreen(location);
                    point[0] =
                            location[0]
                                    + view.getTotalPaddingLeft()
                                    + view.getLayout().getPrimaryHorizontal(offset)
                                    - view.getScrollX();
                    point[1] =
                            location[1]
                                    + view.getTotalPaddingTop()
                                    + (view.getLayout().getLineTop(line)
                                                    + view.getLayout().getLineBottom(line))
                                            / 2f
                                    - view.getScrollY();
                });
        long down = android.os.SystemClock.uptimeMillis();
        touch(down, MotionEvent.ACTION_DOWN, point);
        Thread.sleep(ViewConfiguration.getLongPressTimeout() + 300);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                "message-selection-audit.png"))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
        touch(down, MotionEvent.ACTION_UP, point);
        Thread.sleep(150);
        scenario.onActivity(
                a ->
                        assertTrue(
                                "Long press must select message text; longClickable="
                                        + view.isLongClickable()
                                        + ", movement="
                                        + view.getMovementMethod()
                                        + ", focus="
                                        + view.hasFocus()
                                        + ", selectable="
                                        + view.isTextSelectable()
                                        + ", selection="
                                        + view.getSelectionStart()
                                        + ":"
                                        + view.getSelectionEnd(),
                                view.getSelectionStart() >= 0
                                        && view.getSelectionEnd() > view.getSelectionStart()));
    }

    private void touch(long down, int action, float[] point) {
        var event =
                MotionEvent.obtain(
                        down, android.os.SystemClock.uptimeMillis(), action, point[0], point[1], 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    @Test
    public void historyRequestAndResponseAllowNativeSelection() throws Exception {
        var request =
                new Request(
                        "GET",
                        URI.create("https://example.test/selectiontoken"),
                        List.of(new Header("Host", "example.test")),
                        new byte[0]);
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "text/plain")),
                        "selectiontoken response"
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        scenario.onActivity(
                a -> {
                    details =
                            new ExchangeDetailsDialog(
                                    a,
                                    new ProxyEngine.Exchange(
                                            "select",
                                            1,
                                            "Browser",
                                            request,
                                            response,
                                            "Completed",
                                            1,
                                            ""),
                                    Map.of());
                    details.show();
                });
        hold(text(R.id.exchange_raw));
        scenario.onActivity(
                a -> ((TabLayout) details.findViewById(R.id.exchange_tabs)).getTabAt(1).select());
        hold(text(R.id.exchange_response));
    }

    @Test
    public void repeaterRequestAndResponseAllowNativeSelection() throws Exception {
        scenario.onActivity(
                a -> {
                    ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                    a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                            tabs.getTabAt(i).select();
                    ((android.widget.EditText) a.findViewById(R.id.repeater_raw))
                            .setText("GET /selectiontoken HTTP/1.1\nHost: example.test\n\n");
                });
        hold(text(R.id.repeater_raw));
        scenario.onActivity(
                a -> {
                    var workspace = RepeaterUi.workspace(a);
                    workspace.finishEditing();
                    workspace.responseView.response(
                            new Response(
                                    200,
                                    "OK",
                                    List.of(),
                                    "selectiontoken"
                                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                    workspace.selectResponse();
                });
        hold(text(R.id.repeater_response));
    }

    @Test
    public void interceptedRequestAllowsNativeSelection() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        scenario.onActivity(
                a -> {
                    ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                    a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.INTERCEPT)
                            tabs.getTabAt(i).select();
                });
        try (var origin = new UploadFixture()) {
            session.engine.setInterceptionPolicy(new InterceptPolicy(true, false, ""));
            session.engine.setIntercept(true);
            try (var socket = new java.net.Socket("127.0.0.1", session.engine.port())) {
                socket.getOutputStream()
                        .write(
                                ("GET "
                                                + origin.url()
                                                + "/selectiontoken HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                hold(text(R.id.intercept_raw));
            } finally {
                session.engine.setIntercept(false);
            }
        }
    }

    @Test
    public void intruderTemplateAllowsNativeSelection() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        session.intruder
                .create(
                        session.projectId(),
                        new Request(
                                "GET",
                                URI.create("https://example.test/selectiontoken"),
                                List.of(),
                                new byte[0]))
                .get();
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                    a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.INTRUDER)
                            tabs.getTabAt(i).select();
                });
        hold(text(R.id.intruder_raw));
    }

    @Test
    public void historyModesAndRecycledRowsRemainSelectable() throws Exception {
        var request =
                new Request(
                        "GET",
                        URI.create("https://example.test/selectiontoken"),
                        List.of(),
                        new byte[0]);
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "text/plain")),
                        ("selectiontoken\n" + "response line\n".repeat(3000))
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        scenario.onActivity(
                a -> {
                    details =
                            new ExchangeDetailsDialog(
                                    a,
                                    new ProxyEngine.Exchange(
                                            "select-large",
                                            1,
                                            "Browser",
                                            request,
                                            response,
                                            "Completed",
                                            1,
                                            ""),
                                    Map.of());
                    details.show();
                    ((TabLayout) details.findViewById(R.id.exchange_tabs)).getTabAt(1).select();
                });
        for (var mode : HttpMessageDocument.Mode.values()) {
            scenario.onActivity(
                    a -> {
                        var list =
                                (androidx.recyclerview.widget.RecyclerView)
                                        details.findViewById(R.id.exchange_response_message_list);
                        ((HttpMessageView) list.getParent()).chooseMode(mode);
                    });
            String token = mode == HttpMessageDocument.Mode.HEX ? "00000000" : "selectiontoken";
            hold(text(R.id.exchange_response, token), token);
            scenario.onActivity(
                    a -> {
                        var list =
                                (androidx.recyclerview.widget.RecyclerView)
                                        details.findViewById(R.id.exchange_response_message_list);
                        list.scrollToPosition(list.getAdapter().getItemCount() - 1);
                    });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Thread.sleep(200);
            scenario.onActivity(
                    a ->
                            ((androidx.recyclerview.widget.LinearLayoutManager)
                                            ((androidx.recyclerview.widget.RecyclerView)
                                                            details.findViewById(
                                                                    R.id
                                                                            .exchange_response_message_list))
                                                    .getLayoutManager())
                                    .scrollToPositionWithOffset(0, 0));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Thread.sleep(200);
            hold(text(R.id.exchange_response, token), token);
        }
    }
}
