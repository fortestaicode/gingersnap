package io.frankheat.gingersnap;

import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static org.junit.Assert.*;

@android.annotation.TargetApi(29)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
@RunWith(AndroidJUnit4.class)
public class NotesFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;

    @Before
    public void open() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        scenario = ActivityScenario.launch(MainActivity.class);
        notes();
    }

    @After
    public void close() throws Exception {
        if (scenario != null) scenario.close();
        session.flush().get(10, TimeUnit.SECONDS);
    }

    private <T> T read(Function<MainActivity, T> read) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(read.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(30);
        }
        assertTrue("Notes did not settle", condition.getAsBoolean());
    }

    private void notes() throws Exception {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.NOTES)
                            tabs.getTabAt(i).select();
                });
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.notes_editor).isShown()
                                                && ((NotesView) a.findViewById(R.id.notes_screen))
                                                        .ready()));
    }

    private void noteOptions(String title) throws Exception {
        await(
                () ->
                        read(
                                a -> {
                                    for (var root :
                                            android.view.inspector.WindowInspector
                                                    .getGlobalWindowViews()) {
                                        var views = new java.util.ArrayList<android.view.View>();
                                        root.findViewsWithText(
                                                views,
                                                "Note options: " + title,
                                                android.view.View
                                                        .FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                                        for (var view : views)
                                            if (view.isShown()
                                                    && ("Note options: " + title)
                                                            .contentEquals(
                                                                    view.getContentDescription()))
                                                return view.performClick();
                                    }
                                    return false;
                                }));
    }

    @Test
    public void directEditorAutosavesRestoresCursorAndKeepsNotesSeparateAcrossProjects()
            throws Exception {
        String owner = session.projectId(),
                body = "# Research\n\n" + "Long text for scrolling.\n".repeat(100);
        scenario.onActivity(
                a -> {
                    ((EditText) a.findViewById(R.id.notes_title)).setText("Project research");
                    EditText editor = a.findViewById(R.id.notes_editor);
                    editor.setText(body);
                    editor.setSelection(14, 22);
                    editor.scrollTo(0, 160);
                });
        await(
                () -> {
                    try {
                        return "Project research"
                                .equals(
                                        session.notes(owner)
                                                .get(2, TimeUnit.SECONDS)
                                                .get(0)
                                                .title());
                    } catch (Exception e) {
                        return false;
                    }
                });
        scenario.recreate();
        await(
                () ->
                        read(
                                a ->
                                        body.contentEquals(
                                                        ((EditText)
                                                                        a.findViewById(
                                                                                R.id.notes_editor))
                                                                .getText())
                                                && a.findViewById(R.id.notes_editor).isEnabled()));
        assertEquals(
                14,
                (int)
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.notes_editor))
                                                .getSelectionStart()));
        assertEquals(
                22,
                (int) read(a -> ((EditText) a.findViewById(R.id.notes_editor)).getSelectionEnd()));
        String other = session.createProject("Notes other").get().id();
        try {
            session.openProject(other).get();
            notes();
            assertEquals(
                    "",
                    read(a -> ((EditText) a.findViewById(R.id.notes_editor)).getText().toString()));
            session.openProject(owner).get();
            notes();
            await(
                    () ->
                            read(
                                    a ->
                                            body.contentEquals(
                                                    ((EditText) a.findViewById(R.id.notes_editor))
                                                            .getText())));
        } finally {
            session.openProject(owner).get();
            session.deleteProject(other).get();
        }
    }

    @Test
    public void optionalPickerCreatesSwitchesAndDeletesNotesWithoutALandingPage() throws Exception {
        scenario.onActivity(
                a -> {
                    ((EditText) a.findViewById(R.id.notes_title)).setText("First note");
                    ((EditText) a.findViewById(R.id.notes_editor)).setText("Unique first content");
                    a.findViewById(R.id.notes_picker).performClick();
                });
        RepeaterUi.options(scenario, R.id.notes_new);
        await(
                () ->
                        read(
                                a ->
                                        "Note 1"
                                                        .contentEquals(
                                                                ((EditText)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .notes_title))
                                                                        .getText())
                                                && a.findViewById(R.id.notes_editor).isEnabled()));
        scenario.onActivity(
                a -> {
                    ((EditText) a.findViewById(R.id.notes_title)).setText("Second note");
                    ((EditText) a.findViewById(R.id.notes_editor)).setText("Second content");
                    a.findViewById(R.id.notes_picker).performClick();
                });
        RepeaterUi.click("First note");
        await(
                () ->
                        read(
                                a ->
                                        "Unique first content"
                                                .contentEquals(
                                                        ((EditText)
                                                                        a.findViewById(
                                                                                R.id.notes_editor))
                                                                .getText())));
        scenario.onActivity(a -> a.findViewById(R.id.notes_preview_toggle).performClick());
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.notes_preview) != null
                                                && a.findViewById(R.id.notes_preview).isShown()));
        scenario.onActivity(
                a -> {
                    assertEquals(
                            "Edit Markdown",
                            a.findViewById(R.id.notes_preview_toggle).getContentDescription());
                    a.findViewById(R.id.notes_preview_toggle).performClick();
                    assertEquals(
                            "Preview",
                            a.findViewById(R.id.notes_preview_toggle).getContentDescription());
                });
        await(() -> read(a -> a.findViewById(R.id.notes_editor).isShown()));
        scenario.onActivity(a -> a.findViewById(R.id.notes_picker).performClick());
        noteOptions("Second note");
        RepeaterUi.click("Delete note");
        RepeaterUi.click("Cancel");
        assertEquals(2, session.notes(session.projectId()).get().size());
        noteOptions("Second note");
        RepeaterUi.click("Delete note");
        RepeaterUi.click("Delete");
        await(
                () -> {
                    try {
                        return session.notes(session.projectId()).get().size() == 1;
                    } catch (Exception e) {
                        return false;
                    }
                });
        assertEquals(
                "Unique first content",
                read(a -> ((EditText) a.findViewById(R.id.notes_editor)).getText().toString()));
        noteOptions("First note");
        RepeaterUi.click("Delete note");
        RepeaterUi.click("Delete");
        await(
                () ->
                        read(
                                a ->
                                        ((NotesView) a.findViewById(R.id.notes_screen)).ready()
                                                && ((EditText) a.findViewById(R.id.notes_editor))
                                                                .length()
                                                        == 0));
        assertEquals(1, session.notes(session.projectId()).get().size());
    }

    @Test
    public void failedSaveKeepsDraftAcrossProjectSwitchAndCanBeRetried() throws Exception {
        String owner = session.projectId();
        var original = StorageGuard.current;
        var free = new AtomicLong(0);
        var guard = new StorageGuard(free::get, () -> {});
        String other = session.createProject("Notes storage").get().id();
        try {
            StorageGuard.current = guard;
            guard.refresh(true);
            scenario.onActivity(
                    a -> {
                        ((EditText) a.findViewById(R.id.notes_editor))
                                .setText("Unsaved draft survives");
                        ((NotesView) a.findViewById(R.id.notes_screen)).flush();
                    });
            session.flush().get();
            session.openProject(other).get();
            session.openProject(owner).get();
            notes();
            await(
                    () ->
                            read(
                                    a ->
                                            "Unsaved draft survives"
                                                    .contentEquals(
                                                            ((EditText)
                                                                            a.findViewById(
                                                                                    R.id
                                                                                            .notes_editor))
                                                                    .getText())));
            free.set(StorageGuard.RESUME_BYTES * 4);
            guard.refresh(true);
            scenario.onActivity(a -> ((NotesView) a.findViewById(R.id.notes_screen)).flush());
            session.flush().get();
            assertEquals("Unsaved draft survives", session.openNote(owner, null).get().body());
            assertFalse(session.noteUnsaved(owner, session.openNote(owner, null).get().id()));
        } finally {
            StorageGuard.current = original;
            session.checkStorage();
            session.openProject(owner).get();
            session.deleteProject(other).get();
        }
    }

    @Test
    public void findAndPreviewRemainReadableWithoutLoadingRemoteResources() throws Exception {
        try (var server =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(800);
            String body =
                    "# Project notes\n\n## Findings\n\n- [x] Review authentication\n- [ ] Check access controls\n\n| Area | Status |\n| --- | --- |\n| Login | Reviewed |\n| Profile | Pending |\n\n```json\n{\"status\": \"reviewed\"}\n```\n\n![Remote image](http://127.0.0.1:"
                            + server.getLocalPort()
                            + "/tracking.png)\n\n<script>alert('blocked')</script>";
            scenario.onActivity(
                    a -> {
                        ((EditText) a.findViewById(R.id.notes_title)).setText("Research");
                        ((EditText) a.findViewById(R.id.notes_editor)).setText(body);
                        a.findViewById(R.id.notes_options).performClick();
                    });
            RepeaterUi.click("Find in note");
            int cursor =
                    read(a -> ((EditText) a.findViewById(R.id.notes_editor)).getSelectionStart());
            scenario.onActivity(
                    a ->
                            ((EditText)
                                            a.findViewById(R.id.notes_screen)
                                                    .findViewById(R.id.message_find_query))
                                    .setText("Profile"));
            await(
                    () ->
                            read(
                                    a ->
                                            "1/1"
                                                    .contentEquals(
                                                            ((android.widget.TextView)
                                                                            a.findViewById(
                                                                                            R.id
                                                                                                    .notes_screen)
                                                                                    .findViewById(
                                                                                            R.id
                                                                                                    .message_find_count))
                                                                    .getText())));
            assertEquals(
                    cursor,
                    (int)
                            read(
                                    a ->
                                            ((EditText) a.findViewById(R.id.notes_editor))
                                                    .getSelectionStart()));
            assertEquals(
                    body,
                    read(a -> ((EditText) a.findViewById(R.id.notes_editor)).getText().toString()));
            scenario.onActivity(
                    a -> {
                        android.view.View bar = a.findViewById(R.id.notes_find_bar),
                                screen = a.findViewById(R.id.notes_screen),
                                editor = a.findViewById(R.id.notes_editor);
                        android.graphics.Rect barBounds = new android.graphics.Rect(),
                                editorBounds = new android.graphics.Rect();
                        assertTrue(bar.getGlobalVisibleRect(barBounds));
                        assertTrue(editor.getGlobalVisibleRect(editorBounds));
                        assertTrue(
                                "Find must sit below the editor",
                                barBounds.top >= editorBounds.bottom);
                        assertEquals(
                                "Find must occupy the bottom of Notes",
                                screen.getHeight(),
                                bar.getBottom());
                    });
            scenario.onActivity(
                    a -> {
                        ((NotesView) a.findViewById(R.id.notes_screen)).back();
                        a.findViewById(R.id.notes_preview_toggle).performClick();
                    });
            await(
                    () ->
                            read(
                                    a -> {
                                        var preview =
                                                (android.webkit.WebView)
                                                        a.findViewById(R.id.notes_preview);
                                        return preview != null
                                                && "Note preview".equals(preview.getTitle());
                                    }));
            scenario.onActivity(
                    a -> {
                        var preview = (android.webkit.WebView) a.findViewById(R.id.notes_preview);
                        assertFalse(preview.getSettings().getJavaScriptEnabled());
                        assertTrue(preview.getSettings().getBlockNetworkLoads());
                        assertFalse(preview.getSettings().getAllowFileAccess());
                        assertFalse(preview.getSettings().getAllowContentAccess());
                    });
            await(
                    () ->
                            read(
                                    a ->
                                            ((android.webkit.WebView)
                                                                    a.findViewById(
                                                                            R.id.notes_preview))
                                                            .getContentHeight()
                                                    > 200));
            var painted = new java.util.concurrent.atomic.AtomicBoolean();
            scenario.onActivity(
                    a ->
                            ((android.webkit.WebView) a.findViewById(R.id.notes_preview))
                                    .postVisualStateCallback(
                                            1,
                                            new android.webkit.WebView.VisualStateCallback() {
                                                public void onComplete(long id) {
                                                    painted.set(true);
                                                }
                                            }));
            await(painted::get);
            Thread.sleep(250);
            var bitmap =
                    InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            try (var output =
                    new java.io.FileOutputStream(
                            new java.io.File(
                                    InstrumentationRegistry.getInstrumentation()
                                            .getTargetContext()
                                            .getCacheDir(),
                                    "notes-preview-audit.png"))) {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
            } finally {
                bitmap.recycle();
            }
            try (var unexpected = server.accept()) {
                fail("Preview fetched a remote resource");
            } catch (java.net.SocketTimeoutException expected) {
            }
        }
    }

    @Test
    public void draggingTheHandlePersistsOrderWithoutSelectingOrOpeningAMenu() throws Exception {
        String owner = session.projectId();
        String first = session.openNote(owner, null).get().id();
        String second = session.addNote(owner).get().id();
        String third = session.addNote(owner).get().id();
        session.openNote(owner, first).get();
        scenario.onActivity(a -> a.findViewById(R.id.notes_picker).performClick());
        float[] points = new float[3];
        await(
                () ->
                        read(
                                a -> {
                                    for (var root :
                                            android.view.inspector.WindowInspector
                                                    .getGlobalWindowViews()) {
                                        var list =
                                                (androidx.recyclerview.widget.RecyclerView)
                                                        root.findViewById(R.id.notes_list);
                                        if (list != null && list.getChildCount() == 3) {
                                            var from = list.findViewHolderForAdapterPosition(0);
                                            var to = list.findViewHolderForAdapterPosition(2);
                                            if (from == null || to == null) return false;
                                            assertFalse(
                                                    from.itemView
                                                            .findViewById(R.id.notes_drag)
                                                            .isImportantForAccessibility());
                                            assertTrue(
                                                    from
                                                            .itemView
                                                            .createAccessibilityNodeInfo()
                                                            .getActionList()
                                                            .stream()
                                                            .anyMatch(
                                                                    action ->
                                                                            action.getId()
                                                                                    == R.id
                                                                                            .notes_move_down));
                                            android.graphics.Rect
                                                    source = new android.graphics.Rect(),
                                                    target = new android.graphics.Rect();
                                            if (!from.itemView
                                                            .findViewById(R.id.notes_drag)
                                                            .getGlobalVisibleRect(source)
                                                    || !to.itemView.getGlobalVisibleRect(target))
                                                return false;
                                            points[0] = source.exactCenterX();
                                            points[1] = source.exactCenterY();
                                            points[2] = target.exactCenterY() + 4;
                                            return true;
                                        }
                                    }
                                    return false;
                                }));
        long down = android.os.SystemClock.uptimeMillis();
        touch(down, android.view.MotionEvent.ACTION_DOWN, points[0], points[1]);
        Thread.sleep(120);
        for (int i = 1; i <= 16; i++) {
            touch(
                    down,
                    android.view.MotionEvent.ACTION_MOVE,
                    points[0],
                    points[1] + (points[2] - points[1]) * i / 16);
            Thread.sleep(35);
        }
        touch(down, android.view.MotionEvent.ACTION_UP, points[0], points[2]);
        await(
                () -> {
                    try {
                        return session.notes(owner).get().stream()
                                .map(NotesStore.Entry::id)
                                .toList()
                                .equals(java.util.List.of(second, third, first));
                    } catch (Exception e) {
                        return false;
                    }
                });
        assertEquals(first, session.openNote(owner, null).get().id());
        assertTrue(
                read(
                        a -> {
                            for (var root :
                                    android.view.inspector.WindowInspector.getGlobalWindowViews())
                                if (root.findViewById(R.id.notes_list) != null
                                        && root.findViewById(R.id.notes_list).isShown())
                                    return true;
                            return false;
                        }));
        scenario.recreate();
        notes();
        scenario.onActivity(a -> a.findViewById(R.id.notes_picker).performClick());
        assertEquals(
                java.util.List.of(second, third, first),
                session.notes(owner).get().stream().map(NotesStore.Entry::id).toList());
    }

    @Test
    public void holdingAnUnselectedNoteKeepsAnOpaqueRowWithoutChangingSelection() throws Exception {
        String owner = session.projectId(), first = session.openNote(owner, null).get().id();
        session.addNote(owner).get();
        session.openNote(owner, first).get();
        scenario.onActivity(a -> a.findViewById(R.id.notes_picker).performClick());
        float[] point = new float[2];
        await(
                () ->
                        read(
                                a -> {
                                    for (var root :
                                            android.view.inspector.WindowInspector
                                                    .getGlobalWindowViews()) {
                                        var list =
                                                (androidx.recyclerview.widget.RecyclerView)
                                                        root.findViewById(R.id.notes_list);
                                        if (list != null && list.getChildCount() == 2) {
                                            var holder = list.findViewHolderForAdapterPosition(1);
                                            if (holder == null) return false;
                                            android.graphics.Rect bounds =
                                                    new android.graphics.Rect();
                                            if (!holder.itemView.getGlobalVisibleRect(bounds))
                                                return false;
                                            point[0] = bounds.left + bounds.width() / 3f;
                                            point[1] = bounds.exactCenterY();
                                            return true;
                                        }
                                    }
                                    return false;
                                }));
        long down = android.os.SystemClock.uptimeMillis();
        touch(down, android.view.MotionEvent.ACTION_DOWN, point[0], point[1]);
        try {
            Thread.sleep(android.view.ViewConfiguration.getLongPressTimeout() + 300);
            var bitmap =
                    InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            try (var out =
                    new java.io.FileOutputStream(
                            new java.io.File(
                                    InstrumentationRegistry.getInstrumentation()
                                            .getTargetContext()
                                            .getCacheDir(),
                                    "notes-hold-audit.png"))) {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            } finally {
                bitmap.recycle();
            }
            assertTrue(
                    read(
                            a -> {
                                for (var root :
                                        android.view.inspector.WindowInspector
                                                .getGlobalWindowViews()) {
                                    var list =
                                            (androidx.recyclerview.widget.RecyclerView)
                                                    root.findViewById(R.id.notes_list);
                                    if (list != null) {
                                        var holder = list.findViewHolderForAdapterPosition(1);
                                        if (holder != null)
                                            return android.graphics.Color.alpha(
                                                            ((android.graphics.drawable
                                                                                    .GradientDrawable)
                                                                            ((android.graphics
                                                                                                    .drawable
                                                                                                    .RippleDrawable)
                                                                                            holder
                                                                                                    .itemView
                                                                                                    .getBackground())
                                                                                    .getDrawable(0))
                                                                    .getColor()
                                                                    .getDefaultColor())
                                                    == 255;
                                    }
                                }
                                return false;
                            }));
        } finally {
            touch(down, android.view.MotionEvent.ACTION_UP, point[0], point[1]);
        }
        assertEquals(first, session.openNote(owner, null).get().id());
    }

    @Test
    public void pickerRevealsTheSelectedNoteBeyondTheFirstScreen() throws Exception {
        String owner = session.projectId();
        for (int i = 0; i < 18; i++) session.addNote(owner).get();
        String selected = session.openNote(owner, null).get().id();
        scenario.recreate();
        notes();
        scenario.onActivity(a -> a.findViewById(R.id.notes_picker).performClick());
        await(
                () ->
                        read(
                                a -> {
                                    for (var root :
                                            android.view.inspector.WindowInspector
                                                    .getGlobalWindowViews()) {
                                        var list =
                                                (androidx.recyclerview.widget.RecyclerView)
                                                        root.findViewById(R.id.notes_list);
                                        if (list != null)
                                            for (int i = 0; i < list.getChildCount(); i++)
                                                if (list.getChildAt(i)
                                                                instanceof OrderedSheetRow row
                                                        && row.radio.isChecked()
                                                        && row.getGlobalVisibleRect(
                                                                new android.graphics.Rect()))
                                                    return true;
                                    }
                                    return false;
                                }));
        assertEquals(selected, session.openNote(owner, null).get().id());
    }

    @Test
    public void noteEditorSizeDoesNotIncludeTheInterfaceScale() throws Exception {
        var settings =
                new AppSettings(InstrumentationRegistry.getInstrumentation().getTargetContext());
        int ui = settings.uiFontPercent(), size = settings.editorFontSize();
        for (var family : AppSettings.UiFont.values())
            assertTrue(
                    android.util.Base64.decode(
                                            NotesPreviewFonts.read(
                                                    InstrumentationRegistry.getInstrumentation()
                                                            .getTargetContext(),
                                                    NotesPreviewFonts.ui(family)),
                                            android.util.Base64.NO_WRAP)
                                    .length
                            > 1000);
        try {
            settings.setFontSizes(150, 17);
            scenario.recreate();
            notes();
            scenario.onActivity(
                    a ->
                            assertEquals(
                                    FontSizing.editorPixels(a, 17),
                                    ((EditText) a.findViewById(R.id.notes_editor)).getTextSize(),
                                    .1f));
        } finally {
            settings.setFontSizes(ui, size);
        }
    }

    @Test
    public void repeatedPickerTapOpensOnlyOneSheet() throws Exception {
        scenario.onActivity(
                a -> {
                    a.findViewById(R.id.notes_picker).performClick();
                    a.findViewById(R.id.notes_picker).performClick();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertEquals(
                1,
                (int)
                        read(
                                a -> {
                                    int count = 0;
                                    for (var root :
                                            android.view.inspector.WindowInspector
                                                    .getGlobalWindowViews())
                                        if (root.findViewById(R.id.notes_list) != null
                                                && root.isShown()) count++;
                                    return count;
                                }));
    }

    @Test
    public void dismissedPickerCannotChangeNoteOrCloseItsReplacement() throws Exception {
        String owner = session.projectId();
        String first = session.openNote(owner, null).get().id();
        session.addNote(owner).get();
        session.openNote(owner, first).get();
        scenario.onActivity(a -> a.findViewById(R.id.notes_picker).performClick());
        AtomicReference<android.view.View> stale = new AtomicReference<>();
        await(
                () ->
                        read(
                                a -> {
                                    for (var root :
                                            android.view.inspector.WindowInspector
                                                    .getGlobalWindowViews()) {
                                        var list =
                                                (androidx.recyclerview.widget.RecyclerView)
                                                        root.findViewById(R.id.notes_list);
                                        if (list != null
                                                && list.findViewHolderForAdapterPosition(1)
                                                        != null) {
                                            stale.set(
                                                    list.findViewHolderForAdapterPosition(1)
                                                            .itemView);
                                            return true;
                                        }
                                    }
                                    return false;
                                }));
        scenario.onActivity(
                a -> {
                    var views = new java.util.ArrayList<android.view.View>();
                    stale.get()
                            .getRootView()
                            .findViewsWithText(
                                    views,
                                    "Close notes",
                                    android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                    assertFalse(views.isEmpty());
                    views.get(0).performClick();
                });
        await(() -> read(a -> !stale.get().isAttachedToWindow()));
        scenario.onActivity(a -> a.findViewById(R.id.notes_picker).performClick());
        scenario.onActivity(a -> stale.get().performClick());
        session.flush().get(10, TimeUnit.SECONDS);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertEquals(first, session.openNote(owner, null).get().id());
        assertTrue(
                read(
                        a -> {
                            for (var root :
                                    android.view.inspector.WindowInspector.getGlobalWindowViews())
                                if (root.findViewById(R.id.notes_list) != null && root.isShown())
                                    return true;
                            return false;
                        }));
    }

    private void touch(long down, int action, float x, float y) {
        var event =
                android.view.MotionEvent.obtain(
                        down, android.os.SystemClock.uptimeMillis(), action, x, y, 0);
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
}
