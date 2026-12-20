package io.frankheat.gingersnap;

import android.content.Context;
import android.view.View;
import android.webkit.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserStorageTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private BrowserPageStorage storage;
    private String url;

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Before
    public void setup() throws Exception {
        context()
                .getSharedPreferences("MainActivity", 0)
                .edit()
                .putBoolean("introduced", true)
                .commit();
        url = "https://storage-" + UUID.randomUUID() + ".example.test/folder/page";
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(600);
        scenario.onActivity(
                a ->
                        ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                        a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser));
        scenario.onActivity(
                a -> {
                    var tab = a.browserTabs.active();
                    tab.view.loadDataWithBaseURL(
                            url,
                            "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>Storage fixture</title><h1>Storage fixture</h1>",
                            "text/html",
                            "UTF-8",
                            url);
                });
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().loading
                                                && a.browserTabs.active().documentRevision > 0
                                                && "Storage fixture"
                                                        .equals(
                                                                a.browserTabs
                                                                        .active()
                                                                        .view
                                                                        .getTitle())
                                                && url.equals(
                                                        a.browserTabs.active().view.getUrl())));
        assertEquals("\"" + url + "\"", js("location.href"));
        storage =
                read(
                        a -> {
                            var tab = a.browserTabs.active();
                            var view = tab.view;
                            long revision = tab.documentRevision;
                            return new BrowserPageStorage(
                                    view,
                                    url,
                                    () ->
                                            a.browserTabs.active() == tab
                                                    && tab.view == view
                                                    && !tab.loading
                                                    && tab.documentRevision == revision);
                        });
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) {
            if (storage != null && read(a -> storage.available()))
                try {
                    List<BrowserPageStorage.Entry> cookies =
                            operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES));
                    for (var entry : cookies)
                        operation(() -> storage.delete(BrowserPageStorage.Kind.COOKIES, entry));
                    operation(() -> storage.clear(BrowserPageStorage.Kind.LOCAL));
                    operation(() -> storage.clear(BrowserPageStorage.Kind.SESSION));
                } catch (Exception ignored) {
                }
            scenario.close();
        }
    }

    private <T> T read(Function<MainActivity, T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private <T> T operation(Supplier<CompletableFuture<T>> action) throws Exception {
        return read(a -> action.get()).get(12, TimeUnit.SECONDS);
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        fail(
                "Storage condition timed out: "
                        + read(
                                a ->
                                        "URL="
                                                + a.browserTabs.active().view.getUrl()
                                                + ", loading="
                                                + a.browserTabs.active().loading
                                                + ", title="
                                                + a.browserTabs.active().view.getTitle()));
    }

    private String js(String script) throws Exception {
        CompletableFuture<String> result = new CompletableFuture<>();
        scenario.onActivity(
                a -> a.browserTabs.active().view.evaluateJavascript(script, result::complete));
        return result.get(8, TimeUnit.SECONDS);
    }

    @Test
    public void webStorageCrudRenamesAndEscapingRemainIndependent() throws Exception {
        String key = "key '\" \\ \n café", value = "{\"test\":\"</script>\\n\"}\nUnicode ✓\u0000";
        for (var kind :
                new BrowserPageStorage.Kind[] {
                    BrowserPageStorage.Kind.LOCAL, BrowserPageStorage.Kind.SESSION
                }) {
            var entry = new BrowserPageStorage.Entry(key, value, "");
            operation(() -> storage.save(kind, null, entry));
            assertEquals(List.of(entry), operation(() -> storage.read(kind)));
            var renamed = new BrowserPageStorage.Entry("renamed", value + "new", "");
            operation(() -> storage.save(kind, entry, renamed));
            assertEquals(List.of(renamed), operation(() -> storage.read(kind)));
            try {
                operation(() -> storage.save(kind, null, renamed));
                fail("Duplicate must not silently overwrite");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause().getMessage().contains("already exists"));
            }
            operation(() -> storage.delete(kind, renamed));
            assertTrue(operation(() -> storage.read(kind)).isEmpty());
        }
        var shared = new BrowserPageStorage.Entry("same", "local", "");
        operation(() -> storage.save(BrowserPageStorage.Kind.LOCAL, null, shared));
        operation(
                () ->
                        storage.save(
                                BrowserPageStorage.Kind.SESSION,
                                null,
                                new BrowserPageStorage.Entry("same", "session", "")));
        operation(() -> storage.clear(BrowserPageStorage.Kind.LOCAL));
        assertEquals(
                "session",
                operation(() -> storage.read(BrowserPageStorage.Kind.SESSION)).get(0).value());
    }

    private void cookie(String value) throws Exception {
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        scenario.onActivity(a -> CookieManager.getInstance().setCookie(url, value, done::complete));
        assertTrue(done.get(8, TimeUnit.SECONDS));
    }

    @Test
    public void cookiesIncludeHttpOnlyAndPreservePathAndHostOnlyScope() throws Exception {
        Assume.assumeTrue(read(a -> storage.cookieDetails()));
        cookie("same=root; Path=/; Secure; HttpOnly; SameSite=Strict");
        cookie("same=folder; Path=/folder; Secure; HttpOnly");
        var entries = operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES));
        assertEquals(2, entries.size());
        var folder =
                entries.stream().filter(e -> e.value().equals("folder")).findFirst().orElseThrow();
        var root = entries.stream().filter(e -> e.value().equals("root")).findFirst().orElseThrow();
        assertTrue(root.attributes().toLowerCase(Locale.ROOT).contains("httponly"));
        var edited = new BrowserPageStorage.Entry(folder.name(), "edited", folder.attributes());
        operation(() -> storage.save(BrowserPageStorage.Kind.COOKIES, folder, edited));
        var after = operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES));
        assertEquals(2, after.size());
        assertTrue(after.stream().anyMatch(e -> e.value().equals("root")));
        assertTrue(
                after.stream()
                        .anyMatch(
                                e ->
                                        e.value().equals("edited")
                                                && e.attributes()
                                                        .contains(
                                                                "domain="
                                                                        + android.net.Uri.parse(url)
                                                                                .getHost())));
        assertFalse(js("document.cookie").contains("same="));
        operation(() -> storage.delete(BrowserPageStorage.Kind.COOKIES, edited));
        assertEquals(List.of(root), operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES)));
        operation(() -> storage.clear(BrowserPageStorage.Kind.COOKIES));
        assertTrue(operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES)).isEmpty());
        String host = android.net.Uri.parse(url).getHost();
        var added =
                new BrowserPageStorage.Entry(
                        "domain", "value", "Domain=" + host + "; Path=/; Secure; SameSite=Lax");
        operation(() -> storage.save(BrowserPageStorage.Kind.COOKIES, null, added));
        var addedRead = operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES)).get(0);
        assertTrue(addedRead.attributes().contains("domain=." + host));
        operation(() -> storage.delete(BrowserPageStorage.Kind.COOKIES, addedRead));
    }

    @Test
    public void aNavigationCannotWriteToTheNextDocument() throws Exception {
        operation(() -> storage.read(BrowserPageStorage.Kind.LOCAL));
        scenario.onActivity(
                a ->
                        a.browserTabs
                                .active()
                                .view
                                .loadDataWithBaseURL(
                                        url,
                                        "<title>Replacement</title>",
                                        "text/html",
                                        "UTF-8",
                                        url));
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().loading
                                                && "Replacement"
                                                        .equals(
                                                                a.browserTabs
                                                                        .active()
                                                                        .view
                                                                        .getTitle())));
        try {
            operation(
                    () ->
                            storage.save(
                                    BrowserPageStorage.Kind.LOCAL,
                                    null,
                                    new BrowserPageStorage.Entry("unsafe", "value", "")));
            fail("Must reject stale document");
        } catch (ExecutionException expected) {
            assertTrue(expected.getCause().getMessage().contains("page changed"));
        }
        assertEquals("null", js("localStorage.getItem('unsafe')"));
    }

    private BrowserHub hub(MainActivity a) {
        try {
            var field = MainActivity.class.getDeclaredField("browserHub");
            field.setAccessible(true);
            return (BrowserHub) field.get(a);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private android.app.Dialog hubDialog(MainActivity a) {
        try {
            var field = BrowserHub.class.getDeclaredField("dialog");
            field.setAccessible(true);
            return (android.app.Dialog) field.get(hub(a));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private AlertDialog editor(MainActivity a) {
        try {
            var field = BrowserStorageView.class.getDeclaredField("editor");
            field.setAccessible(true);
            return (AlertDialog) field.get(hubDialog(a).findViewById(R.id.browser_storage));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void nativeScreenAddsSearchesEditsAndSwitchesStorage() throws Exception {
        scenario.onActivity(a -> hub(a).show(BrowserHub.Screen.MENU));
        scenario.onActivity(
                a -> hubDialog(a).findViewById(R.id.browser_storage_menu).performClick());
        await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
        scenario.onActivity(
                a -> {
                    var d = hubDialog(a);
                    assertTrue(
                            ((TextView) d.findViewById(R.id.browser_frame_selector))
                                    .getText()
                                    .toString()
                                    .contains(storage.origin));
                    assertTrue(
                            d.findViewById(R.id.browser_storage).getHeight()
                                    > a.getResources().getDisplayMetrics().heightPixels * .7);
                    d.findViewById(R.id.browser_storage_add).performClick();
                    var edit = editor(a);
                    assertTrue(edit.findViewById(R.id.browser_storage_name).hasFocus());
                    ((EditText) edit.findViewById(R.id.browser_storage_name))
                            .setText("native-item");
                    ((EditText) edit.findViewById(R.id.browser_storage_value))
                            .setText("original value");
                    edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                });
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView)
                                                                hubDialog(a)
                                                                        .findViewById(
                                                                                R.id
                                                                                        .browser_storage_list))
                                                        .getAdapter()
                                                        .getItemCount()
                                                == 1));
        scenario.onActivity(
                a -> {
                    var d = hubDialog(a);
                    var list = (RecyclerView) d.findViewById(R.id.browser_storage_list);
                    View row = list.getChildAt(0);
                    assertRoundedPress(row);
                    row.performClick();
                    var edit = editor(a);
                    ((EditText) edit.findViewById(R.id.browser_storage_value))
                            .setText("edited value");
                    edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                });
        await(() -> read(a -> editor(a) == null));
        assertEquals(
                "edited value",
                operation(() -> storage.read(BrowserPageStorage.Kind.LOCAL)).get(0).value());
        scenario.onActivity(
                a -> {
                    var d = hubDialog(a);
                    new androidx.core.view.WindowInsetsControllerCompat(
                                    d.getWindow(), d.findViewById(R.id.browser_storage))
                            .hide(androidx.core.view.WindowInsetsCompat.Type.ime());
                });
        Thread.sleep(300);
        screenshot("browser-storage-local.png");
        scenario.onActivity(
                a ->
                        ((EditText) hubDialog(a).findViewById(R.id.browser_storage_search))
                                .setText("NO MATCH"));
        assertEquals(
                0,
                (int)
                        read(
                                a ->
                                        ((RecyclerView)
                                                        hubDialog(a)
                                                                .findViewById(
                                                                        R.id.browser_storage_list))
                                                .getAdapter()
                                                .getItemCount()));
        scenario.onActivity(
                a ->
                        ((EditText) hubDialog(a).findViewById(R.id.browser_storage_search))
                                .setText("edited value"));
        assertEquals(
                1,
                (int)
                        read(
                                a ->
                                        ((RecyclerView)
                                                        hubDialog(a)
                                                                .findViewById(
                                                                        R.id.browser_storage_list))
                                                .getAdapter()
                                                .getItemCount()));
        scenario.onActivity(
                a ->
                        ((TabLayout) hubDialog(a).findViewById(R.id.browser_storage_tabs))
                                .getTabAt(1)
                                .select());
        await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
        assertEquals(
                0,
                (int)
                        read(
                                a ->
                                        ((RecyclerView)
                                                        hubDialog(a)
                                                                .findViewById(
                                                                        R.id.browser_storage_list))
                                                .getAdapter()
                                                .getItemCount()));
        screenshot("browser-storage-session.png");
        scenario.onActivity(
                a ->
                        ((TabLayout) hubDialog(a).findViewById(R.id.browser_storage_tabs))
                                .getTabAt(2)
                                .select());
        await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_options).isEnabled()));
        scenario.onActivity(
                a ->
                        assertEquals(
                                a.getString(R.string.storage_search_cookies),
                                ((EditText) hubDialog(a).findViewById(R.id.browser_storage_search))
                                        .getHint()
                                        .toString()));
        screenshot("browser-storage-cookies.png");
        scenario.onActivity(a -> hub(a).dismiss());
    }

    private static void assertRoundedPress(View row) {
        // Check the mask independently of the device's ripple animation timing.
        var ripple = (android.graphics.drawable.RippleDrawable) row.getBackground();
        var mask = ripple.findDrawableByLayerId(android.R.id.mask);
        assertNotNull(mask);
        var outline = new android.graphics.Outline();
        mask.getOutline(outline);
        assertEquals(12 * row.getResources().getDisplayMetrics().density, outline.getRadius(), .5f);
    }

    private static void assertNoProgressBar(View view) {
        assertNotNull(view);
        assertFalse(view instanceof ProgressBar);
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++)
                assertNoProgressBar(group.getChildAt(i));
        }
    }

    @Test
    public void storageSwitchShowsTextualLoadingWithoutAProgressLine() throws Exception {
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.STORAGE);
                    assertNoProgressBar(hubDialog(a).findViewById(R.id.browser_storage));
                });
        await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
        assertEquals(
                "true",
                js(
                        "(()=>{const descriptor=Object.getOwnPropertyDescriptor(window,'sessionStorage'),store=window.sessionStorage;window.__gingersnapRestoreStorage=()=>{if(descriptor)Object.defineProperty(window,'sessionStorage',descriptor);else delete window.sessionStorage;delete window.__gingersnapRestoreStorage;};Object.defineProperty(window,'sessionStorage',{configurable:true,get(){const end=Date.now()+1200;while(Date.now()<end){}return store;}});return true;})()"));
        try {
            scenario.onActivity(
                    a -> {
                        var dialog = hubDialog(a);
                        ((TabLayout) dialog.findViewById(R.id.browser_storage_tabs))
                                .getTabAt(1)
                                .select();
                        assertNoProgressBar(dialog.findViewById(R.id.browser_storage));
                        assertFalse(dialog.findViewById(R.id.browser_storage_add).isEnabled());
                        assertEquals(
                                a.getString(R.string.storage_loading),
                                ((TextView) dialog.findViewById(R.id.browser_storage_state))
                                        .getText()
                                        .toString());
                    });
            await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
            scenario.onActivity(
                    a -> assertNoProgressBar(hubDialog(a).findViewById(R.id.browser_storage)));
        } finally {
            js("window.__gingersnapRestoreStorage&&window.__gingersnapRestoreStorage()");
        }
    }

    @Test
    public void loadingPaletteIsBlueAndNeutralFromConstructionInLightAndDark() {
        scenario.onActivity(
                a -> {
                    for (int mode :
                            new int[] {
                                android.content.res.Configuration.UI_MODE_NIGHT_NO,
                                android.content.res.Configuration.UI_MODE_NIGHT_YES
                            }) {
                        var config =
                                new android.content.res.Configuration(
                                        a.getResources().getConfiguration());
                        config.uiMode =
                                (config.uiMode
                                                & ~android.content.res.Configuration
                                                        .UI_MODE_NIGHT_MASK)
                                        | mode;
                        var themed =
                                new androidx.appcompat.view.ContextThemeWrapper(
                                        a.createConfigurationContext(config),
                                        R.style.Theme_Gingersnap);
                        var progress =
                                new com.google.android.material.progressindicator
                                        .LinearProgressIndicator(themed);
                        assertArrayEquals(
                                new int[] {
                                    com.google.android.material.color.MaterialColors.getColor(
                                            progress, androidx.appcompat.R.attr.colorPrimary)
                                },
                                progress.getIndicatorColor());
                        assertEquals(
                                com.google.android.material.color.MaterialColors.getColor(
                                        progress,
                                        com.google.android.material.R.attr
                                                .colorSurfaceContainerHighest),
                                progress.getTrackColor());
                        assertNull(progress.getIndeterminateTintList());
                    }
                });
    }

    @Test
    public void touchingStorageTabsDoesNotDrawRedBelowSearchAndUpdatesCookieHint()
            throws Exception {
        js(
                "(()=>{for(let i=0;i<200;i++)localStorage.setItem('local-'+i,'fixture value '+i);for(let i=0;i<30;i++)sessionStorage.setItem('session-'+i,'fixture value '+i);document.cookie='fixture=value; Path=/; Secure';return true;})()");
        scenario.onActivity(a -> hub(a).show(BrowserHub.Screen.STORAGE));
        await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
        for (int index : new int[] {1, 0, 1, 2, 1}) {
            int[] point =
                    read(
                            a -> {
                                var tab =
                                        ((TabLayout)
                                                        hubDialog(a)
                                                                .findViewById(
                                                                        R.id.browser_storage_tabs))
                                                .getTabAt(index)
                                                .view;
                                int[] xy = new int[2];
                                tab.getLocationOnScreen(xy);
                                return new int[] {
                                    xy[0] + tab.getWidth() / 2, xy[1] + tab.getHeight() / 2
                                };
                            });
            long down = android.os.SystemClock.uptimeMillis();
            touch(down, android.view.MotionEvent.ACTION_DOWN, point);
            Thread.sleep(45);
            touch(down, android.view.MotionEvent.ACTION_UP, point);
            for (int frame = 0; frame < 4; frame++) {
                assertScreenHasNoRedLoadingPixels();
                Thread.sleep(30);
            }
            await(
                    () ->
                            read(
                                    a ->
                                            hubDialog(a)
                                                    .findViewById(R.id.browser_storage_options)
                                                    .isEnabled()));
            scenario.onActivity(
                    a -> {
                        TabLayout tabs = hubDialog(a).findViewById(R.id.browser_storage_tabs);
                        assertEquals(index, tabs.getSelectedTabPosition());
                        assertEquals(
                                a.getString(
                                        index == 2
                                                ? R.string.storage_search_cookies
                                                : R.string.storage_search),
                                ((EditText) hubDialog(a).findViewById(R.id.browser_storage_search))
                                        .getHint()
                                        .toString());
                    });
        }
    }

    private void touch(long down, int action, int[] point) {
        var event =
                android.view.MotionEvent.obtain(
                        down, android.os.SystemClock.uptimeMillis(), action, point[0], point[1], 0);
        event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        try {
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    private void assertScreenHasNoRedLoadingPixels() throws Exception {
        android.graphics.Rect region =
                read(
                        a -> {
                            var dialog = hubDialog(a);
                            View box = dialog.findViewById(R.id.browser_storage_search);
                            while (!(box
                                    instanceof
                                    com.google.android.material.textfield.TextInputLayout))
                                box = (View) box.getParent();
                            View list = dialog.findViewById(R.id.browser_storage_list);
                            int[] field = new int[2], rows = new int[2];
                            box.getLocationOnScreen(field);
                            list.getLocationOnScreen(rows);
                            int top = field[1] + box.getHeight() - 4;
                            int depth =
                                    Math.round(32 * a.getResources().getDisplayMetrics().density);
                            return new android.graphics.Rect(
                                    field[0],
                                    top,
                                    field[0] + box.getWidth(),
                                    Math.max(top, rows[1]) + depth);
                        });
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try {
            for (int y = Math.max(0, region.top);
                    y < Math.min(bitmap.getHeight(), region.bottom);
                    y++)
                for (int x = Math.max(0, region.left);
                        x < Math.min(bitmap.getWidth(), region.right);
                        x++) {
                    int c = bitmap.getPixel(x, y),
                            r = android.graphics.Color.red(c),
                            g = android.graphics.Color.green(c),
                            b = android.graphics.Color.blue(c);
                    if (r > 100 && r > g * 1.3 && r > b * 1.15) {
                        try (var out =
                                new java.io.FileOutputStream(
                                        new java.io.File(
                                                context().getCacheDir(),
                                                "storage-red-flash.png"))) {
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                        }
                        fail(
                                "Red flash below search: "
                                        + Integer.toHexString(c)
                                        + " at "
                                        + x
                                        + ","
                                        + y);
                    }
                }
        } finally {
            bitmap.recycle();
        }
    }

    @Test
    public void unavailableDocumentIsNotReportedAsAnIncompatibleWebView() throws Exception {
        scenario.onActivity(
                a -> {
                    var tab = a.browserTabs.active();
                    tab.loading = true;
                    hub(a).show(BrowserHub.Screen.MENU);
                    assertFalse(hubDialog(a).findViewById(R.id.browser_storage_menu).isEnabled());
                    tab.loading = false;
                    hub(a).updateMenu();
                    assertTrue(hubDialog(a).findViewById(R.id.browser_storage_menu).isEnabled());
                    tab.loading = true;
                    hub(a).show(BrowserHub.Screen.STORAGE);
                    var button = hubDialog(a).findViewById(R.id.browser_frame_selector);
                    button.performClick();
                    try {
                        var field = BrowserFrameSelector.class.getDeclaredField("dialog");
                        field.setAccessible(true);
                        AlertDialog explanation = (AlertDialog) field.get(button.getParent());
                        assertEquals(
                                a.getString(R.string.storage_no_page),
                                ((TextView) explanation.findViewById(android.R.id.message))
                                        .getText()
                                        .toString());
                        assertFalse(
                                ((TextView) explanation.findViewById(android.R.id.message))
                                        .getText()
                                        .toString()
                                        .contains("Update Android System WebView"));
                        explanation.dismiss();
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    } finally {
                        tab.loading = false;
                        hub(a).dismiss();
                    }
                });
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new java.io.FileOutputStream(new java.io.File(context().getCacheDir(), name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            bitmap.recycle();
        }
    }

    private com.google.android.material.textfield.TextInputLayout box(android.view.View input) {
        android.view.View parent = input;
        while (!(parent instanceof com.google.android.material.textfield.TextInputLayout))
            parent = (android.view.View) parent.getParent();
        return (com.google.android.material.textfield.TextInputLayout) parent;
    }

    @Test
    public void nativeCookieAttributesValidateBeforeSavingAndKeepErrorsOnTheirFields()
            throws Exception {
        Assume.assumeTrue(read(a -> storage.cookieDetails()));
        scenario.onActivity(a -> hub(a).show(BrowserHub.Screen.STORAGE));
        await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
        scenario.onActivity(
                a ->
                        ((TabLayout) hubDialog(a).findViewById(R.id.browser_storage_tabs))
                                .getTabAt(2)
                                .select());
        await(() -> read(a -> hubDialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
        scenario.onActivity(
                a -> {
                    hubDialog(a).findViewById(R.id.browser_storage_add).performClick();
                    var edit = editor(a);
                    ((EditText) edit.findViewById(R.id.browser_storage_name)).setText("validated");
                    ((EditText) edit.findViewById(R.id.browser_storage_value)).setText("value");
                    EditText attrs = edit.findViewById(R.id.browser_storage_attributes);
                    attrs.setText("Path=relative; Secure");
                    assertTrue(box(attrs).getError().toString().contains("Path"));
                    assertFalse(edit.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
                    attrs.setText("Path=/; SameSite=None");
                    assertTrue(box(attrs).getError().toString().contains("Secure"));
                    attrs.setText("Path=/; Secure; SameSite=None; Max-Age=invalid");
                    assertTrue(box(attrs).getError().toString().contains("Max-Age"));
                    attrs.requestFocus();
                    new androidx.core.view.WindowInsetsControllerCompat(edit.getWindow(), attrs)
                            .hide(androidx.core.view.WindowInsetsCompat.Type.ime());
                });
        await(
                () ->
                        read(
                                a -> {
                                    android.view.View error =
                                            box(editor(a)
                                                            .findViewById(
                                                                    R.id
                                                                            .browser_storage_attributes))
                                                    .findViewById(
                                                            com.google.android.material.R.id
                                                                    .textinput_error);
                                    return error != null
                                            && error.isShown()
                                            && error.getAlpha() > .99f;
                                }));
        screenshot("browser-cookie-validation.png");
        scenario.onActivity(
                a -> {
                    var edit = editor(a);
                    EditText attrs = edit.findViewById(R.id.browser_storage_attributes);
                    attrs.setText("Path=/; Secure; Custom-Flag=on");
                    assertNull(box(attrs).getError());
                    assertTrue(box(attrs).getHelperText().toString().contains("Unknown attribute"));
                    assertTrue(edit.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
                    attrs.setText("Path=/; Secure; SameSite=None; HttpOnly; Priority=High");
                    EditText value = edit.findViewById(R.id.browser_storage_value);
                    value.setText("bad value");
                    assertNotNull(box(value).getError());
                    assertNull(box(attrs).getError());
                    assertFalse(edit.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
                    value.setText("value");
                    assertTrue(edit.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
                });
        try {
            operation(
                    () ->
                            storage.save(
                                    BrowserPageStorage.Kind.COOKIES,
                                    null,
                                    new BrowserPageStorage.Entry("blocked", "x", "SameSite=None")));
            fail("Backend must reject invalid attributes too");
        } catch (java.util.concurrent.ExecutionException expected) {
            assertTrue(expected.getCause() instanceof CookieSyntax.Invalid);
        }
        assertTrue(operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES)).isEmpty());
        scenario.onActivity(a -> editor(a).getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        await(() -> read(a -> editor(a) == null));
        var saved = operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES));
        assertEquals(1, saved.size());
        assertEquals("value", saved.get(0).value());
        assertTrue(saved.get(0).attributes().toLowerCase(Locale.ROOT).contains("httponly"));
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView)
                                                                hubDialog(a)
                                                                        .findViewById(
                                                                                R.id
                                                                                        .browser_storage_list))
                                                        .getChildCount()
                                                > 0));
        scenario.onActivity(
                a -> {
                    ((RecyclerView) hubDialog(a).findViewById(R.id.browser_storage_list))
                            .getChildAt(0)
                            .performClick();
                    var edit = editor(a);
                    EditText attrs = edit.findViewById(R.id.browser_storage_attributes);
                    attrs.setText(attrs.getText().toString().replaceAll("(?i)path=/", "Path = /"));
                    ((EditText) edit.findViewById(R.id.browser_storage_value)).setText("changed");
                    assertTrue(edit.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
                    edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                });
        await(() -> read(a -> editor(a) == null));
        assertEquals(
                "changed",
                operation(() -> storage.read(BrowserPageStorage.Kind.COOKIES)).get(0).value());
    }

    @Test
    public void cookieValidationAndExpiryKeepSecurityAttributes() {
        assertEquals("", BrowserPageStorage.cookie("nameless; path=/").name());
        assertEquals("nameless", BrowserPageStorage.cookie("nameless; path=/").value());
        var entry =
                BrowserPageStorage.cookie(
                        "token=value=part; domain=example.test; path=/folder; expires=Wed, 21 Oct 2037 07:28:00 GMT; secure; httponly; samesite=none; partitioned");
        assertEquals("value=part", entry.value());
        String expiry = BrowserPageStorage.effectiveAttributes(entry.attributes(), true, true);
        assertFalse(expiry.contains("domain="));
        assertFalse(expiry.contains("expires="));
        assertTrue(expiry.contains("path=/folder"));
        assertTrue(expiry.contains("httponly"));
        assertTrue(expiry.contains("partitioned"));
        try {
            BrowserPageStorage.validateCookie(
                    new BrowserPageStorage.Entry("bad;name", "value", ""));
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            BrowserPageStorage.validateCookie(
                    new BrowserPageStorage.Entry("name", "value\r\nSet-Cookie: evil=yes", ""));
            fail();
        } catch (IllegalArgumentException expected) {
        }
    }
}
