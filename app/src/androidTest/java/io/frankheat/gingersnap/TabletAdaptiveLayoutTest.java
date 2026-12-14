package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.*;
import com.google.android.material.navigationrail.NavigationRailView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class TabletAdaptiveLayoutTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Context context;
    private Session session;

    @Before
    public void setup() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Assume.assumeTrue(context.getResources().getConfiguration().smallestScreenWidthDp >= 600);
        session = Session.get(context);
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        assertTrue(automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0));
        Request request =
                new Request(
                        "POST",
                        java.net.URI.create("https://api.example.test/v1/items"),
                        List.of(new Header("Content-Type", "application/json")),
                        "{\"name\":\"Tablet sample\",\"enabled\":true}"
                                .getBytes(StandardCharsets.UTF_8));
        Response response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/json")),
                        "{\"id\":42,\"status\":\"ready\",\"items\":[\"first\",\"second\"]}"
                                .getBytes(StandardCharsets.UTF_8));
        session.exchange(
                new ProxyEngine.Exchange(
                        "tablet-response", 1, "Repeater", request, response, "Completed", 12, ""));
        var model = session.repeaterTabs();
        var tab = model.selected();
        tab.url = request.uri().toString();
        tab.raw = RequestDraft.display(request, HttpMessageDocument.Mode.PRETTY);
        tab.original = request;
        tab.response = response.preview();
        tab.responseId = "tablet-response";
        session.saveRepeaterResult(session.projectId(), model, tab, response);
        for (int i = 0; i < 20; i++)
            session.exchange(
                    new ProxyEngine.Exchange(
                            "tablet-history-" + i,
                            10 + i,
                            "Browser",
                            new Request(
                                    "GET",
                                    java.net.URI.create("https://api.example.test/items/" + i),
                                    List.of(),
                                    new byte[0]),
                            response,
                            "Completed",
                            i + 10,
                            ""));
        session.flush().get(15, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> read(a -> AdaptiveLayout.expanded(a)));
        Thread.sleep(300);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .setRotation(android.app.UiAutomation.ROTATION_UNFREEZE);
    }

    private <T> T read(Function<MainActivity, T> f) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(f.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(30);
        assertTrue(condition.getAsBoolean());
    }

    private void tool(ToolLayout.Tool tool) {
        scenario.onActivity(
                a -> {
                    ((NavigationRailView) a.findViewById(R.id.navigation_rail))
                            .setSelectedItemId(R.id.rail_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == tool) tabs.getTabAt(i).select();
                });
    }

    private Rect bounds(View view) {
        Rect r = new Rect();
        view.getGlobalVisibleRect(r);
        return r;
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(500);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out = new FileOutputStream(new File(context.getCacheDir(), name))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
    }

    @Test
    public void landscapeUsesRailAndHistoryCardsHaveTwoColumns() throws Exception {
        tool(ToolLayout.Tool.HISTORY);
        await(
                () ->
                        read(
                                a ->
                                        ((GridLayoutManager)
                                                                ((RecyclerView)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .history_list))
                                                                        .getLayoutManager())
                                                        .getSpanCount()
                                                == 2));
        scenario.onActivity(
                a -> {
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    assertEquals(
                            Math.round(64 * a.getResources().getDisplayMetrics().density),
                            tabs.getHeight());
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        assertTrue(
                                "Tool tabs should fill the bar",
                                tabs.getTabAt(i).view.getWidth()
                                        >= tabs.getWidth() / tabs.getTabCount() - 2);
                });
        scenario.onActivity(
                a -> {
                    assertTrue(a.findViewById(R.id.navigation_rail).isShown());
                    assertEquals(View.GONE, a.findViewById(R.id.navigation).getVisibility());
                    RecyclerView list = a.findViewById(R.id.history_list);
                    assertNotNull(list.findViewHolderForAdapterPosition(1));
                    Rect first = bounds(list.findViewHolderForAdapterPosition(0).itemView),
                            second = bounds(list.findViewHolderForAdapterPosition(1).itemView);
                    assertEquals(first.top, second.top);
                    assertTrue(first.right < second.left);
                });
        screenshot("tablet-history-adaptive.png");
    }

    @Test
    public void repeaterShowsBothMessagesAndKeepsDraftWhenRotated() throws Exception {
        tool(ToolLayout.Tool.REPEATER);
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.tool_request_pane).isShown()
                                                && a.findViewById(R.id.tool_response_pane)
                                                        .isShown()));
        scenario.onActivity(
                a -> {
                    Rect request = bounds(a.findViewById(R.id.tool_request_pane)),
                            response = bounds(a.findViewById(R.id.tool_response_pane));
                    assertTrue(request.right < response.left);
                    assertEquals(request.top, response.top);
                    assertFalse(a.findViewById(R.id.repeater_tabs).isShown());
                    ((EditText) a.findViewById(R.id.repeater_raw)).append(" ");
                });
        String draft =
                read(a -> ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
        screenshot("tablet-repeater-adaptive.png");
        assertTrue(
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .setRotation(android.app.UiAutomation.ROTATION_FREEZE_90));
        await(() -> read(a -> !AdaptiveLayout.expanded(a)));
        await(() -> read(a -> a.findViewById(R.id.repeater_tabs).isShown()));
        scenario.onActivity(
                a -> {
                    assertEquals(
                            draft,
                            ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
                    assertTrue(a.findViewById(R.id.navigation).isShown());
                    assertFalse(a.findViewById(R.id.navigation_rail).isShown());
                    ((TabLayout) a.findViewById(R.id.repeater_tabs)).getTabAt(1).select();
                    assertFalse(a.findViewById(R.id.tool_request_pane).isShown());
                    assertTrue(a.findViewById(R.id.tool_response_pane).isShown());
                });
        assertTrue(
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .setRotation(android.app.UiAutomation.ROTATION_FREEZE_0));
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.tool_request_pane).isShown()
                                                && a.findViewById(R.id.tool_response_pane)
                                                        .isShown()));
        assertEquals(
                draft,
                read(a -> ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString()));
    }

    @Test
    public void settingsAreCenteredAndDoNotStretchAcrossTheTablet() throws Exception {
        scenario.onActivity(
                a ->
                        ((NavigationRailView) a.findViewById(R.id.navigation_rail))
                                .setSelectedItemId(R.id.rail_settings));
        await(() -> read(a -> a.findViewById(R.id.settings_screen).isShown()));
        scenario.onActivity(
                a -> {
                    View settings = a.findViewById(R.id.settings_screen);
                    assertTrue(
                            settings.getWidth()
                                    <= 840 * a.getResources().getDisplayMetrics().density + 1);
                    assertTrue(
                            bounds(settings).left
                                    > bounds(a.findViewById(R.id.navigation_rail)).right);
                });
        screenshot("tablet-settings-adaptive.png");
    }

    @Test
    public void historyUsesTheSamePanesAndRetainsModesWhenRotated() throws Exception {
        AtomicReference<ExchangeDetailsDialog> details = new AtomicReference<>();
        var exchange =
                session.exchange(session.projectId(), "tablet-response").get(10, TimeUnit.SECONDS);
        scenario.onActivity(
                a -> {
                    var dialog = new ExchangeDetailsDialog(a, exchange, Map.of());
                    details.set(dialog);
                    dialog.show();
                });
        try {
            await(() -> read(a -> !details.get().findViewById(R.id.exchange_tabs).isShown()));
            scenario.onActivity(
                    a -> {
                        var dialog = details.get();
                        Rect request = bounds(dialog.findViewById(R.id.exchange_request_pane)),
                                response = bounds(dialog.findViewById(R.id.exchange_response_pane));
                        assertTrue(request.right < response.left);
                        assertEquals(request.top, response.top);
                        assertFalse(dialog.findViewById(R.id.exchange_display_options).isShown());
                        assertFalse(
                                dialog.findViewById(R.id.exchange_response_display_options)
                                        .isShown());
                        assertTrue(dialog.findViewById(R.id.exchange_send_to).isShown());
                        ((HttpMessageView)
                                        dialog.findViewById(R.id.exchange_response_message_list)
                                                .getParent())
                                .restoreMode(HttpMessageDocument.Mode.HEX, null);
                    });
            screenshot("tablet-history-message-panes.png");
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .setRotation(android.app.UiAutomation.ROTATION_FREEZE_90));
            await(() -> read(a -> details.get().findViewById(R.id.exchange_tabs).isShown()));
            scenario.onActivity(
                    a -> {
                        var dialog = details.get();
                        assertFalse(dialog.findViewById(R.id.exchange_response_pane).isShown());
                        ((TabLayout) dialog.findViewById(R.id.exchange_tabs)).getTabAt(1).select();
                        assertTrue(dialog.findViewById(R.id.exchange_response_pane).isShown());
                        assertFalse(dialog.findViewById(R.id.exchange_request_pane).isShown());
                        assertEquals(
                                HttpMessageDocument.Mode.HEX,
                                ((HttpMessageView)
                                                dialog.findViewById(
                                                                R.id.exchange_response_message_list)
                                                        .getParent())
                                        .mode());
                    });
            screenshot("tablet-portrait-history-message.png");
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .setRotation(android.app.UiAutomation.ROTATION_FREEZE_0));
            await(
                    () ->
                            read(
                                    a ->
                                            details.get()
                                                            .findViewById(
                                                                    R.id.exchange_request_pane)
                                                            .isShown()
                                                    && details.get()
                                                            .findViewById(
                                                                    R.id.exchange_response_pane)
                                                            .isShown()));
            scenario.onActivity(
                    a ->
                            assertEquals(
                                    HttpMessageDocument.Mode.HEX,
                                    ((HttpMessageView)
                                                    details.get()
                                                            .findViewById(
                                                                    R.id
                                                                            .exchange_response_message_list)
                                                            .getParent())
                                            .mode()));
        } finally {
            scenario.onActivity(a -> details.get().dismiss());
        }
    }
}
