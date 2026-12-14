package io.frankheat.gingersnap;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.chip.Chip;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class UxClarityFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private AppSettings settings;
    private int mode, font, size;
    private Set<HistoryCardLayout.Field> fields;

    @Before
    public void setup() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        settings = new AppSettings(context);
        mode = settings.themeMode();
        font = settings.uiFontPercent();
        size = settings.editorFontSize();
        fields = settings.historyFields();
        settings.setHistoryFields(HistoryCardLayout.defaults());
        for (int i = 0; i < 4; i++) {
            String host =
                    i == 3
                            ? "very.long.subdomain.with.many.components.for.a.traffic.capture.example.test"
                            : "api.example.test";
            session.exchange(
                    new ProxyEngine.Exchange(
                            "ux-row-" + i,
                            1000 + i,
                            "Browser",
                            new Request(
                                    "GET",
                                    uri(
                                            "https://"
                                                    + host
                                                    + "/api/items/"
                                                    + i
                                                    + ".json?token=example"),
                                    List.of(),
                                    new byte[0]),
                            new Response(i == 3 ? 404 : 200, "OK", List.of(), "sample".getBytes()),
                            "Completed",
                            42,
                            ""));
        }
        session.flush().get(10, TimeUnit.SECONDS);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        settings.setThemeMode(mode);
        settings.setFontSizes(font, size);
        settings.setHistoryFields(fields);
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(mode));
    }

    private void launch() {
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(0).select();
                });
    }

    private void await(Predicate<MainActivity> condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        var ready = new AtomicBoolean();
        do {
            scenario.onActivity(a -> ready.set(condition.test(a)));
            if (ready.get()) return;
            Thread.sleep(40);
        } while (System.currentTimeMillis() < end);
        fail("UX screen did not settle");
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(200);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            bitmap.recycle();
        }
    }

    @Test
    public void criteriaAreVisibleRemovableAndNoResultsHasAWorkingRecoveryAction()
            throws Exception {
        settings.setHistoryQuery(
                HistoryQuery.builder()
                        .order(HistoryQuery.Sort.HOST, true)
                        .statusClasses(Set.of(2))
                        .sources(Set.of("Browser"))
                        .build());
        launch();
        await(a -> session.historySnapshot().total() == 3 && !session.loadingHistory);
        scenario.onActivity(
                a -> {
                    assertTrue(a.findViewById(R.id.history_query_bar).isShown());
                    assertTrue(
                            a.findViewById(R.id.history_filters)
                                    .getContentDescription()
                                    .toString()
                                    .contains("2 active"));
                    ((EditText) a.findViewById(R.id.history_filter)).setText("missing-needle");
                });
        await(
                a ->
                        !session.loadingHistory
                                && session.historySnapshot().items().isEmpty()
                                && a.findViewById(R.id.ux_empty_action).isShown());
        screenshot("ux-no-results.png");
        scenario.onActivity(a -> a.findViewById(R.id.ux_empty_action).performClick());
        await(a -> !session.loadingHistory && session.historySnapshot().total() == 4);
        scenario.onActivity(
                a -> {
                    assertEquals(
                            "",
                            ((EditText) a.findViewById(R.id.history_filter)).getText().toString());
                    assertTrue(
                            HistoryQueryPresentation.active(session.historySnapshot().query())
                                    .isEmpty());
                    assertEquals(HistoryQuery.Sort.HOST, session.historySnapshot().query().sort);
                    assertTrue(session.historySnapshot().query().ascending);
                    HorizontalScrollView bar = a.findViewById(R.id.history_query_bar);
                    Chip sort = (Chip) ((LinearLayout) bar.getChildAt(0)).getChildAt(0);
                    assertTrue(sort.getText().toString().contains("Host"));
                    sort.performCloseIconClick();
                });
        await(
                a ->
                        session.historySnapshot().query().sort == HistoryQuery.Sort.TIME
                                && !session.loadingHistory);
        scenario.onActivity(
                a -> {
                    assertEquals(View.GONE, a.findViewById(R.id.history_query_bar).getVisibility());
                    ((EditText) a.findViewById(R.id.history_filter)).setText("token");
                    a.findViewById(R.id.history_search_clear).performClick();
                    assertEquals(
                            "",
                            ((EditText) a.findViewById(R.id.history_filter)).getText().toString());
                });
    }

    @Test
    public void longHostsKeepStatusVisibleWithLargeFontsBothThemesAndRotation() throws Exception {
        settings.setFontSizes(125, size);
        settings.setThemeMode(AppCompatDelegate.MODE_NIGHT_NO);
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () ->
                                AppCompatDelegate.setDefaultNightMode(
                                        AppCompatDelegate.MODE_NIGHT_NO));
        launch();
        await(
                a ->
                        !session.loadingHistory
                                && ((RecyclerView) a.findViewById(R.id.history_list))
                                                .getChildCount()
                                        > 0);
        checkCard();
        screenshot("ux-history-light.png");
        settings.setThemeMode(AppCompatDelegate.MODE_NIGHT_YES);
        scenario.onActivity(
                a -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES));
        await(
                a ->
                        (a.getResources().getConfiguration().uiMode
                                                & android.content.res.Configuration
                                                        .UI_MODE_NIGHT_MASK)
                                        == android.content.res.Configuration.UI_MODE_NIGHT_YES
                                && ((RecyclerView) a.findViewById(R.id.history_list))
                                                .getChildCount()
                                        > 0);
        checkCard();
        screenshot("ux-history-dark.png");
        scenario.onActivity(
                a -> a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        await(
                a ->
                        a.getResources().getConfiguration().orientation
                                == android.content.res.Configuration.ORIENTATION_LANDSCAPE);
        Thread.sleep(900);
        checkCard();
        screenshot("ux-history-landscape.png");
        scenario.onActivity(
                a -> a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED));
    }

    private void checkCard() {
        scenario.onActivity(
                a -> {
                    View card = ((RecyclerView) a.findViewById(R.id.history_list)).getChildAt(0);
                    TextView host = card.findViewById(R.id.history_card_host),
                            status = card.findViewById(R.id.history_card_status);
                    assertEquals(1, host.getLineCount());
                    assertEquals("404", status.getText().toString());
                    Rect h = new Rect(), s = new Rect();
                    assertTrue(host.getGlobalVisibleRect(h));
                    assertTrue(status.getGlobalVisibleRect(s));
                    assertTrue("Host overlaps status", h.right <= s.left);
                    assertTrue(status.getWidth() > 0);
                });
    }
}
