package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.BrowserConsoleStore.Level;

@RunWith(AndroidJUnit4.class)
public class BrowserConsoleTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private BrowserConsolePage page;
    private BrowserPreferences prefs;
    private boolean preserve, autocomplete;
    private String url;

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Before
    public void setup() throws Exception {
        prefs = new BrowserPreferences(context());
        preserve = prefs.consolePreserveLog();
        autocomplete = prefs.consoleAutocomplete();
        prefs.setConsolePreserveLog(false);
        prefs.setConsoleAutocomplete(true);
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(400);
        url = "https://console-" + UUID.randomUUID() + ".example.test/";
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    var tab = a.browserTabs.active();
                    tab.hasPage = true;
                    tab.loaded = true;
                    tab.view.loadDataWithBaseURL(
                            url,
                            "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>Console fixture</title><h1>Console fixture</h1><script>console.log('before-opening-console');console.warn('fixture-warning');console.error('fixture-error');console.debug('fixture-debug');window.fixtureObject={alpha:1,nested:{method:function(){return 42}}};window.getterReads=0;Object.defineProperty(fixtureObject,'danger',{get:function(){getterReads++;return {secret:1}}});window.sideEffectCalls=0;window.makeObject=function(){sideEffectCalls++;return fixtureObject};</script>",
                            "text/html",
                            "UTF-8",
                            url);
                });
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().loading
                                                && "Console fixture"
                                                        .equals(
                                                                a.browserTabs
                                                                        .active()
                                                                        .view
                                                                        .getTitle())));
        page = read(a -> a.browserTabs.console());
        assertTrue(read(a -> page.available()));
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        prefs.setConsolePreserveLog(preserve);
        prefs.setConsoleAutocomplete(autocomplete);
    }

    private <T> T read(Function<MainActivity, T> action) {
        AtomicReference<T> value = new AtomicReference<>();
        scenario.onActivity(a -> value.set(action.apply(a)));
        return value.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        fail("Console did not settle");
    }

    private String js(String code) throws Exception {
        CompletableFuture<String> result = new CompletableFuture<>();
        scenario.onActivity(
                a -> a.browserTabs.active().view.evaluateJavascript(code, result::complete));
        return result.get(8, TimeUnit.SECONDS);
    }

    private List<BrowserConsoleStore.Entry> entries() {
        return page.store.entries(page.key);
    }

    private boolean contains(String text) {
        return entries().stream().anyMatch(e -> e.text().contains(text));
    }

    private BrowserConsoleStore.Entry execute(String command) throws Exception {
        long before = entries().stream().mapToLong(BrowserConsoleStore.Entry::id).max().orElse(0);
        assertTrue(read(a -> page.execute(command)));
        await(() -> !read(a -> page.busy()));
        return entries().stream()
                .filter(e -> e.id() > before && e.evaluation() && e.level() != Level.INPUT)
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    private List<ConsoleCompletion.Candidate> complete(String code) throws Exception {
        return read(a -> page.complete(ConsoleCompletion.query(code, code.length())))
                .get(5, TimeUnit.SECONDS);
    }

    private BrowserHub hub(MainActivity a) {
        try {
            var field = MainActivity.class.getDeclaredField("browserHub");
            field.setAccessible(true);
            return (BrowserHub) field.get(a);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private android.app.Dialog dialog(MainActivity a) {
        try {
            var field = BrowserHub.class.getDeclaredField("dialog");
            field.setAccessible(true);
            return (android.app.Dialog) field.get(hub(a));
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    @Test
    public void nativeMessagesExecuteErrorsPromisesAndCircularValuesAreCaptured() throws Exception {
        await(() -> contains("fixture-error"));
        String received =
                entries().stream().map(e -> e.level() + ":" + e.text()).toList().toString();
        assertTrue(
                received,
                entries().stream()
                        .anyMatch(
                                e ->
                                        e.level() == Level.WARNING
                                                && e.text().contains("fixture-warning")));
        assertTrue(
                received,
                entries().stream()
                        .anyMatch(
                                e ->
                                        e.level() == Level.ERROR
                                                && e.text().contains("fixture-error")));
        assertTrue(
                received,
                entries().stream()
                        .anyMatch(
                                e ->
                                        (e.level() == Level.DEBUG || e.level() == Level.LOG)
                                                && e.text().contains("fixture-debug")));
        assertEquals("3", execute("1 + 2").text());
        assertTrue(execute("document.title").text().contains("Console fixture"));
        assertEquals(Level.ERROR, execute("throw new Error('evaluation-fixture-error')").level());
        assertEquals(
                "42", execute("new Promise(resolve => setTimeout(() => resolve(42), 100))").text());
        assertEquals(
                Level.ERROR, execute("Promise.reject(new Error('promise-fixture-error'))").level());
        assertTrue(
                execute("var circular={};circular.self=circular;circular")
                        .text()
                        .contains("[Circular]"));
        assertTrue(execute("fixtureObject").text().contains("[Accessor]"));
        assertEquals("0", js("getterReads"));
    }

    @Test
    public void completionUsesPropertiesAndPrototypesWithoutCallingGettersOrFunctions()
            throws Exception {
        assertTrue(
                complete("console.").stream().anyMatch(v -> v.name().equals("log") && v.method()));
        assertTrue(
                complete("document.getE").stream()
                        .anyMatch(v -> v.name().equals("getElementById") && v.method()));
        assertTrue(
                complete("fixtureObject.nested.").stream()
                        .anyMatch(v -> v.name().equals("method") && v.method()));
        assertTrue(complete("fixtureObject.").stream().anyMatch(v -> v.name().equals("danger")));
        assertTrue(complete("fixtureObject.danger.").isEmpty());
        assertTrue(complete("makeObject().").isEmpty());
        assertEquals("0", js("getterReads"));
        assertEquals("0", js("sideEffectCalls"));
    }

    @Test
    public void tabsAreIsolatedAndNavigationCancelsOldPromiseResults() throws Exception {
        var original = page;
        scenario.onActivity(a -> a.browserTabs.newTab("", true));
        BrowserConsolePage other = read(a -> a.browserTabs.console());
        assertNotEquals(original.key, other.key);
        assertFalse(contains("new-tab-marker"));
        assertFalse(read(a -> original.available()));
        scenario.onActivity(a -> a.browserTabs.select(original.key.tab()));
        assertTrue(read(a -> original.available()));
        assertTrue(
                read(
                        a ->
                                page.execute(
                                        "new Promise(resolve => setTimeout(() => resolve('late-old-document'), 500))")));
        scenario.onActivity(
                a -> {
                    var tab = a.browserTabs.active();
                    tab.view.loadDataWithBaseURL(
                            url,
                            "<title>Replacement console fixture</title>",
                            "text/html",
                            "UTF-8",
                            url);
                });
        await(
                () ->
                        read(
                                a ->
                                        "Replacement console fixture"
                                                .equals(a.browserTabs.active().view.getTitle())));
        Thread.sleep(650);
        assertFalse(contains("late-old-document"));
        assertFalse(read(a -> page.busy()));
        prefs.setConsolePreserveLog(true);
        execute("console.log('preserved-fixture')");
        scenario.onActivity(
                a ->
                        a.browserTabs
                                .active()
                                .view
                                .loadDataWithBaseURL(
                                        url,
                                        "<title>Preserved console fixture</title>",
                                        "text/html",
                                        "UTF-8",
                                        url));
        await(
                () ->
                        read(
                                a ->
                                        "Preserved console fixture"
                                                .equals(a.browserTabs.active().view.getTitle())));
        assertTrue(contains("preserved-fixture"));
    }

    @Test
    public void fullscreenConsoleSupportsSearchSuggestionsAndRunFromKeyboard() throws Exception {
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.MENU);
                    assertTrue(dialog(a).findViewById(R.id.browser_console_menu).isEnabled());
                    dialog(a).findViewById(R.id.browser_console_menu).performClick();
                });
        await(() -> read(a -> dialog(a).findViewById(R.id.console_screen) != null));
        scenario.onActivity(
                a ->
                        ((EditText) dialog(a).findViewById(R.id.console_search))
                                .setText("fixture-warning"));
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView)
                                                                dialog(a)
                                                                        .findViewById(
                                                                                R.id
                                                                                        .console_messages))
                                                        .getAdapter()
                                                        .getItemCount()
                                                == 1));
        scenario.onActivity(
                a -> {
                    ((EditText) dialog(a).findViewById(R.id.console_search)).setText("");
                    EditText input = dialog(a).findViewById(R.id.console_input);
                    input.requestFocus();
                    input.setText("console.lo");
                    input.setSelection(input.length());
                });
        await(
                () ->
                        read(
                                a ->
                                        dialog(a)
                                                        .getWindow()
                                                        .getDecorView()
                                                        .findViewWithTag("console-suggestion:log")
                                                != null));
        scenario.onActivity(
                a ->
                        dialog(a)
                                .getWindow()
                                .getDecorView()
                                .findViewWithTag("console-suggestion:log")
                                .performClick());
        assertEquals(
                "console.log",
                read(
                        a ->
                                ((EditText) dialog(a).findViewById(R.id.console_input))
                                        .getText()
                                        .toString()));
        scenario.onActivity(
                a -> {
                    EditText input = dialog(a).findViewById(R.id.console_input);
                    input.setText("6 * 7");
                    input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
                });
        await(
                () ->
                        entries().stream()
                                .anyMatch(e -> e.level() == Level.RESULT && e.text().equals("42")));
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView)
                                                                dialog(a)
                                                                        .findViewById(
                                                                                R.id
                                                                                        .console_messages))
                                                        .getAdapter()
                                                        .getItemCount()
                                                == entries().size()));
        assertTrue(page.store.history(page.key).contains("6 * 7"));
        screenshot("browser-console.png");
        scenario.onActivity(a -> hub(a).dismiss());
        assertTrue(contains("before-opening-console"));
    }

    @Test
    public void keyboardKeepsPromptAndMessagesVisibleAndAdvertisesSend() throws Exception {
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.CONSOLE);
                    EditText input = dialog(a).findViewById(R.id.console_input);
                    input.requestFocus();
                    android.view.inputmethod.EditorInfo info =
                            new android.view.inputmethod.EditorInfo();
                    assertNotNull(input.onCreateInputConnection(info));
                    assertEquals(
                            android.view.inputmethod.EditorInfo.IME_ACTION_SEND,
                            info.imeOptions & android.view.inputmethod.EditorInfo.IME_MASK_ACTION);
                    assertEquals(
                            0,
                            info.imeOptions
                                    & android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION);
                });
        await(() -> read(a -> dialog(a).getWindow().getDecorView().hasWindowFocus()));
        scenario.onActivity(
                a -> {
                    EditText input = dialog(a).findViewById(R.id.console_input);
                    androidx.core.view.ViewCompat.getWindowInsetsController(input)
                            .show(androidx.core.view.WindowInsetsCompat.Type.ime());
                });
        await(
                () ->
                        read(
                                a -> {
                                    var insets =
                                            androidx.core.view.ViewCompat.getRootWindowInsets(
                                                    dialog(a).getWindow().getDecorView());
                                    return insets != null
                                            && insets.isVisible(
                                                    androidx.core.view.WindowInsetsCompat.Type
                                                            .ime());
                                }));
        Thread.sleep(250);
        scenario.onActivity(
                a -> {
                    View input = dialog(a).findViewById(R.id.console_input);
                    android.graphics.Rect visible = new android.graphics.Rect();
                    assertTrue(input.getGlobalVisibleRect(visible));
                    assertTrue(
                            visible.height() >= 32 * a.getResources().getDisplayMetrics().density);
                    assertTrue(
                            dialog(a).findViewById(R.id.console_messages).getHeight()
                                    > 60 * a.getResources().getDisplayMetrics().density);
                    android.graphics.Rect run = new android.graphics.Rect();
                    assertTrue(dialog(a).findViewById(R.id.console_run).getGlobalVisibleRect(run));
                    assertEquals(visible.exactCenterY(), run.exactCenterY(), 1f);
                });
        screenshot("browser-console-keyboard.png");
    }

    @Test
    public void recreationReopensSameTabConsoleWithItsDraftAndLogs() throws Exception {
        String tab = page.key.tab();
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.CONSOLE);
                    ((EditText) dialog(a).findViewById(R.id.console_input))
                            .setText("var draftAfterRotation = 1");
                });
        scenario.recreate();
        await(
                () ->
                        read(
                                a ->
                                        dialog(a) != null
                                                && dialog(a).findViewById(R.id.console_screen)
                                                        != null));
        assertEquals(tab, read(a -> a.browserTabs.active().id));
        assertEquals(
                "var draftAfterRotation = 1",
                read(
                        a ->
                                ((EditText) dialog(a).findViewById(R.id.console_input))
                                        .getText()
                                        .toString()));
        assertTrue(contains("before-opening-console"));
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var stream =
                new java.io.FileOutputStream(new java.io.File(context().getCacheDir(), name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream);
        } finally {
            bitmap.recycle();
        }
    }
}
