package io.frankheat.gingersnap;

import android.content.*;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

public class BehaviorSettingsFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private Context context;
    private ActivityScenario<MainActivity> scenario;
    private final Map<String, Object> saved = new HashMap<>();
    private SharedPreferences preferences;
    private final String[] keys = {
        "network_proxy_connect",
        "network_proxy_read",
        "network_tools_override",
        "network_tools_connect",
        "network_tools_read",
        "editor_wrap",
        "editor_numbers",
        "editor_json",
        "editor_indent"
    };

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        preferences = context.getSharedPreferences("settings", 0);
        for (String key : keys)
            if (preferences.contains(key)) saved.put(key, preferences.getAll().get(key));
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        var edit = preferences.edit();
        for (String key : keys) {
            Object value = saved.get(key);
            if (value instanceof Boolean b) edit.putBoolean(key, b);
            else if (value instanceof Integer i) edit.putInt(key, i);
            else edit.remove(key);
        }
        edit.commit();
        new AppSettings(context).applyNetworkTimeouts();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(30);
        assertTrue(condition.getAsBoolean());
    }

    private void open(int id) {
        if (scenario == null) scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsTestNavigation.click(a, id);
                });
    }

    private View tag(MainActivity a, String tag) {
        return a.getWindow().getDecorView().findViewWithTag(tag);
    }

    private void awaitTag(String name) throws Exception {
        await(
                () -> {
                    boolean[] found = {false};
                    scenario.onActivity(a -> found[0] = tag(a, name) != null);
                    return found[0];
                });
    }

    @Test
    public void capturePageSavesWithoutRebuildingSwitchesAndPersistsAcrossReopen()
            throws Exception {
        open(R.id.settings_capture);
        awaitTag("capture_limit:1");
        View[] choice = {null};
        scenario.onActivity(
                a -> {
                    choice[0] = tag(a, "capture_limit:1");
                    choice[0].performClick();
                    a.findViewById(R.id.behavior_save).performClick();
                });
        await(
                () -> {
                    try {
                        return session.capturePolicy(session.projectId()).get().limit()
                                == 64 * 1024;
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                });
        scenario.onActivity(a -> assertSame(choice[0], tag(a, "capture_limit:1")));
        String owner = session.projectId();
        scenario.close();
        scenario = null;
        session.closeProject().get();
        session.openProject(owner).get();
        assertEquals(64 * 1024, session.capturePolicy(owner).get().limit());
    }

    @Test
    public void networkPageRejectsInvalidValuesAndSeparatesTools() throws Exception {
        open(R.id.settings_network);
        NetworkTimeouts original = new AppSettings(context).networkTimeouts(false);
        scenario.onActivity(
                a -> {
                    ((EditText) tag(a, "network_connect")).setText("0");
                    a.findViewById(R.id.behavior_save).performClick();
                });
        assertEquals(original, new AppSettings(context).networkTimeouts(false));
        scenario.onActivity(
                a -> {
                    ((EditText) tag(a, "network_connect")).setText("12");
                    ((EditText) tag(a, "network_read")).setText("45");
                    ((CompoundButton) tag(a, "network_override")).setChecked(true);
                    ((EditText) tag(a, "network_tools_connect")).setText("8");
                    ((EditText) tag(a, "network_tools_read")).setText("90");
                    a.findViewById(R.id.behavior_save).performClick();
                });
        assertEquals(new NetworkTimeouts(12, 45), NetworkTimeouts.current(false));
        assertEquals(new NetworkTimeouts(8, 90), NetworkTimeouts.current(true));
        scenario.onActivity(
                a -> {
                    a.findViewById(R.id.behavior_reset).performClick();
                    a.findViewById(R.id.behavior_save).performClick();
                });
        assertEquals(NetworkTimeouts.DEFAULT, NetworkTimeouts.current(false));
        assertEquals(NetworkTimeouts.DEFAULT, NetworkTimeouts.current(true));
    }

    @Test
    public void unsavedNetworkAndEditorChoicesSurviveRecreation() throws Exception {
        open(R.id.settings_network);
        scenario.onActivity(
                a -> {
                    ((EditText) tag(a, "network_connect")).setText("17");
                    ((CompoundButton) tag(a, "network_override")).setChecked(true);
                    ((EditText) tag(a, "network_tools_read")).setText("91");
                });
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    assertEquals("17", ((EditText) tag(a, "network_connect")).getText().toString());
                    assertTrue(((CompoundButton) tag(a, "network_override")).isChecked());
                    assertEquals(
                            "91", ((EditText) tag(a, "network_tools_read")).getText().toString());
                });
        open(R.id.settings_editor);
        scenario.onActivity(
                a -> {
                    ((CompoundButton) tag(a, "editor_wrap")).setChecked(false);
                    tag(a, "editor_indent:1").performClick();
                });
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    assertFalse(((CompoundButton) tag(a, "editor_wrap")).isChecked());
                    assertTrue(((CompoundButton) tag(a, "editor_indent:1")).isChecked());
                });
    }

    @Test
    public void editorOptionsApplyToTypingAndBothNumberedViews() {
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    new EditorPreferences(a).save(false, false, false, 4);
                    var field = new NumberedMessageEditText(a);
                    field.setInputType(
                            android.text.InputType.TYPE_CLASS_TEXT
                                    | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                    field.setText("POST / HTTP/1.1\nContent-Type: application/json\n\n");
                    field.setSelection(field.length());
                    var input =
                            field.onCreateInputConnection(
                                    new android.view.inputmethod.EditorInfo());
                    assertNotNull(input);
                    input.commitText("{", 1);
                    assertTrue(field.getText().toString().endsWith("\n{"));
                    field.numbering(1, true, 3, false);
                    field.measure(
                            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST));
                    field.layout(0, 0, 240, field.getMeasuredHeight());
                    assertEquals(0, field.numberForVisualLine(0));
                    var text = new NumberedMessageTextView(a);
                    text.setText("abcdefgh ".repeat(30));
                    text.numbering(true, 1, true, 1, false);
                    text.measure(
                            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST));
                    text.layout(0, 0, 240, text.getMeasuredHeight());
                    assertEquals(1, text.getLayout().getLineCount());
                    assertEquals(0, text.numberForVisualLine(0));
                    new EditorPreferences(a).save(true, true, true, 4);
                    var assisted = new NumberedMessageEditText(a);
                    assisted.setInputType(
                            android.text.InputType.TYPE_CLASS_TEXT
                                    | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                    assisted.setText("POST / HTTP/1.1\nContent-Type: application/json\n\n");
                    assisted.setSelection(assisted.length());
                    assisted.onCreateInputConnection(new android.view.inputmethod.EditorInfo())
                            .commitText("{", 1);
                    assertTrue(assisted.getText().toString().endsWith("{\n    \n}"));
                });
    }

    @Test
    public void settingsPagesHaveReadableLightAndDarkLayouts() throws Exception {
        var settings = new AppSettings(context);
        int previous = settings.themeMode();
        try {
            for (int mode :
                    new int[] {
                        androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO,
                        androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                    }) {
                settings.setThemeMode(mode);
                InstrumentationRegistry.getInstrumentation()
                        .runOnMainSync(
                                () ->
                                        androidx.appcompat.app.AppCompatDelegate
                                                .setDefaultNightMode(mode));
                for (int page :
                        new int[] {
                            R.id.settings_capture, R.id.settings_network, R.id.settings_editor
                        }) {
                    open(page);
                    if (page == R.id.settings_capture) awaitTag("capture_limit:1");
                    scenario.onActivity(
                            a -> {
                                var view =
                                        (BehaviorSettingsView)
                                                a.getWindow()
                                                        .getDecorView()
                                                        .findViewWithTag("behavior_settings");
                                assertNotNull(view);
                                assertTrue(view.getWidth() > 100);
                                var save = a.findViewById(R.id.behavior_save);
                                assertNotNull(save);
                                assertTrue(save.getMinimumHeight() >= 0);
                                String selected =
                                        page == R.id.settings_capture
                                                ? "capture_bodies:0"
                                                : page == R.id.settings_editor
                                                        ? "editor_indent:0"
                                                        : null;
                                if (selected != null) {
                                    var chip =
                                            (com.google.android.material.chip.Chip)
                                                    tag(a, selected);
                                    int background =
                                            chip.getChipBackgroundColor()
                                                    .getColorForState(chip.getDrawableState(), 0);
                                    assertTrue(
                                            "Selected chip text contrast",
                                            androidx.core.graphics.ColorUtils.calculateContrast(
                                                            chip.getCurrentTextColor(), background)
                                                    >= 4.5);
                                }
                            });
                    Thread.sleep(300);
                    var bitmap =
                            InstrumentationRegistry.getInstrumentation()
                                    .getUiAutomation()
                                    .takeScreenshot();
                    String label =
                            page == R.id.settings_capture
                                    ? "capture"
                                    : page == R.id.settings_network ? "network" : "editor";
                    try (var output =
                            new FileOutputStream(
                                    new File(
                                            context.getCacheDir(),
                                            "behavior-"
                                                    + label
                                                    + (mode
                                                                    == androidx.appcompat.app
                                                                            .AppCompatDelegate
                                                                            .MODE_NIGHT_NO
                                                            ? "-light.png"
                                                            : "-dark.png")))) {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
                    } finally {
                        bitmap.recycle();
                    }
                }
                scenario.onActivity(
                        a ->
                                a.setRequestedOrientation(
                                        android.content.pm.ActivityInfo
                                                .SCREEN_ORIENTATION_LANDSCAPE));
                await(
                        () -> {
                            boolean[] landscape = {false};
                            scenario.onActivity(
                                    a ->
                                            landscape[0] =
                                                    a.getResources().getConfiguration().orientation
                                                            == android.content.res.Configuration
                                                                    .ORIENTATION_LANDSCAPE);
                            return landscape[0];
                        });
                open(R.id.settings_network);
                scenario.onActivity(
                        a -> {
                            var scroll = (ScrollView) a.findViewById(R.id.settings_screen);
                            scroll.fullScroll(View.FOCUS_DOWN);
                            assertNotNull(a.findViewById(R.id.behavior_reset));
                        });
                Thread.sleep(300);
                var landscape =
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .takeScreenshot();
                try (var output =
                        new FileOutputStream(
                                new File(
                                        context.getCacheDir(),
                                        "behavior-network-landscape"
                                                + (mode
                                                                == androidx.appcompat.app
                                                                        .AppCompatDelegate
                                                                        .MODE_NIGHT_NO
                                                        ? "-light.png"
                                                        : "-dark.png")))) {
                    landscape.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
                } finally {
                    landscape.recycle();
                }
                scenario.onActivity(
                        a ->
                                a.setRequestedOrientation(
                                        android.content.pm.ActivityInfo
                                                .SCREEN_ORIENTATION_PORTRAIT));
                scenario.close();
                scenario = null;
            }
        } finally {
            settings.setThemeMode(previous);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(
                            () ->
                                    androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                                            previous));
        }
    }

    private Exchange exchange(String id, byte[] bytes) {
        return new Exchange(
                id,
                1,
                "Browser",
                new Request(
                        "POST",
                        URI.create("https://example.com/a"),
                        List.of(new Header("Content-Length", Integer.toString(bytes.length))),
                        bytes),
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Length", Integer.toString(bytes.length))),
                        bytes),
                "Completed",
                1,
                "");
    }

    @Test
    public void captureMetadataAndOriginalsSurviveReloadAndPolicyChanges() throws Exception {
        String name = "capture-policy-" + UUID.randomUUID() + ".db";
        byte[] bytes = new byte[80 * 1024];
        Arrays.fill(bytes, (byte) 'x');
        HistoryStore store = new HistoryStore(context, name);
        try {
            store.saveCapturePolicy(
                    "default", new CapturePolicy(CapturePolicy.Bodies.BOTH, 64 * 1024));
            var complete = exchange("limited", bytes);
            store.save(
                    "default",
                    new Exchange(
                            complete.id(),
                            complete.time(),
                            complete.source(),
                            complete.request(),
                            null,
                            "Pending",
                            0,
                            ""));
            store.saveCapturePolicy("default", new CapturePolicy(CapturePolicy.Bodies.NONE, 0));
            store.save("default", complete.originals(complete.request(), complete.response()));
            int filesBefore = store.bodyDirectory().list().length;
            store.save("default", exchange("disabled", bytes));
            assertEquals(
                    "Omitted bodies must not allocate body files",
                    filesBefore,
                    store.bodyDirectory().list().length);
            store.cleanupBodies();
            store.close();
            store = new HistoryStore(context, name);
            var restored = store.get("default", "limited");
            assertEquals(64 * 1024, restored.request().content().length());
            assertEquals(64 * 1024, restored.originalResponse().content().length());
            assertTrue(restored.response().content().omission().contains("Partial"));
            assertEquals(bytes.length, restored.responseBytes());
            assertFalse(DownloadController.completeCapture(restored));
            assertEquals(0, store.get("default", "disabled").response().content().length());
            assertEquals(
                    new CapturePolicy(CapturePolicy.Bodies.NONE, 0),
                    store.capturePolicy("default"));
            var clearing = store.clearRecords("default");
            assertEquals(2, clearing.requests());
            var plan = store.prepareCleanup("default");
            HistoryStore.CleanupBatch cleanup;
            do {
                cleanup = store.cleanupClearedHistory(plan, HistoryStore.CLEANUP_BATCH_SIZE);
            } while (cleanup.hasMore());
            assertTrue(store.pendingHistoryCleanup().isEmpty());
            assertEquals(
                    new CapturePolicy(CapturePolicy.Bodies.NONE, 0),
                    store.capturePolicy("default"));
        } finally {
            File folder = store.bodyDirectory();
            store.close();
            if (folder.isDirectory()) for (File file : folder.listFiles()) file.delete();
            folder.delete();
            context.deleteDatabase(name);
        }
    }

    @Test
    public void captureLimitDoesNotTruncateBytesDeliveredThroughProxy() throws Exception {
        session.saveCapturePolicy(
                        session.projectId(),
                        new CapturePolicy(CapturePolicy.Bodies.BOTH, 64 * 1024))
                .get();
        session.startProxy();
        session.engine.setIntercept(false);
        byte[] bytes = new byte[120 * 1024];
        Arrays.fill(bytes, (byte) 'b');
        ExecutorService io = Executors.newSingleThreadExecutor();
        try (ServerSocket origin = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            var serving =
                    io.submit(
                            () -> {
                                try (Socket socket = origin.accept()) {
                                    readHead(socket.getInputStream());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type",
                                                                    "application/octet-stream")),
                                                    bytes),
                                            false);
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                            });
            String url = "http://127.0.0.1:" + origin.getLocalPort() + "/capture-test";
            try (Socket browser = new Socket("127.0.0.1", session.engine.port())) {
                browser.setSoTimeout(10000);
                browser.getOutputStream()
                        .write(
                                ("GET "
                                                + url
                                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                                + origin.getLocalPort()
                                                + "\r\nConnection: close\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                var head = readHead(browser.getInputStream());
                assertArrayEquals(bytes, readBody(browser.getInputStream(), head.headers(), true));
            }
            serving.get(5, TimeUnit.SECONDS);
            await(
                    () ->
                            session.history().stream()
                                    .anyMatch(
                                            e ->
                                                    e.request().uri().toString().equals(url)
                                                            && e.response() != null));
            session.flush().get();
            var preview =
                    session.history().stream()
                            .filter(
                                    e ->
                                            e.request().uri().toString().equals(url)
                                                    && e.response() != null)
                            .findFirst()
                            .orElseThrow();
            var saved = session.exchange(session.projectId(), preview.id()).get();
            assertEquals(64 * 1024, saved.response().content().length());
            assertEquals(bytes.length, saved.responseBytes());
            assertTrue(saved.response().content().omission().contains("Partial"));
        } finally {
            io.shutdownNow();
        }
    }
}
