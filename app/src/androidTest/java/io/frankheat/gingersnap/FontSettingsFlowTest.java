package io.frankheat.gingersnap;

import android.content.Context;
import android.content.DialogInterface;
import android.widget.TextView;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.slider.Slider;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class FontSettingsFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private AppSettings settings;
    private int originalUi, originalEditor;
    private AppSettings.EditorWeight originalWeight;
    private AppSettings.UiFont originalUiFont;
    private AppSettings.EditorFont originalEditorFont;
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void setup() {
        settings = new AppSettings(context());
        originalWeight = settings.editorWeight();
        settings.setEditorWeight(AppSettings.EditorWeight.REGULAR);
        originalUiFont = settings.uiFont();
        originalEditorFont = settings.editorFont();
        settings.setUiFont(AppSettings.UiFont.ROBOTO);
        settings.setEditorFont(AppSettings.EditorFont.ROBOTO_MONO);
        originalUi = settings.uiFontPercent();
        originalEditor = settings.editorFontSize();
        settings.setFontSizes(100, 13);
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        settings.setFontSizes(originalUi, originalEditor);
        settings.setUiFont(originalUiFont);
        settings.setEditorFont(originalEditorFont);
        settings.setEditorWeight(originalWeight);
    }

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private AlertDialog dialog(MainActivity a) {
        try {
            var field = SettingsView.class.getDeclaredField("fontDialog");
            field.setAccessible(true);
            return (AlertDialog) field.get(a.findViewById(R.id.settings_screen));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void open(boolean ui) {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsView page = a.findViewById(R.id.settings_screen);
                    if (ui) {
                        if (!page.appearanceOpen())
                            SettingsTestNavigation.click(a, R.id.settings_appearance_entry);
                    } else if (a.findViewById(R.id.settings_editor_font_size) == null)
                        SettingsTestNavigation.click(a, R.id.settings_editor);
                    assertTrue(
                            a.findViewById(
                                            ui
                                                    ? R.id.settings_ui_font_size
                                                    : R.id.settings_editor_font_size)
                                    .performClick());
                });
    }

    private void choose(boolean ui, int size) {
        open(ui);
        scenario.onActivity(
                a -> {
                    AlertDialog d = dialog(a);
                    ((Slider) d.findViewById(R.id.settings_font_slider)).setValue(size);
                    d.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
                });
    }

    private float uiPixels(MainActivity a) {
        return ((TextView) a.findViewById(R.id.history_filter)).getTextSize();
    }

    private float editorPixels(MainActivity a) {
        return ((TextView) a.findViewById(R.id.repeater_raw)).getTextSize();
    }

    private void waitSizes(float ui, float editor) throws Exception {
        boolean[] ready = {false};
        long deadline = System.currentTimeMillis() + 6000;
        while (!ready[0] && System.currentTimeMillis() < deadline) {
            scenario.onActivity(
                    a ->
                            ready[0] =
                                    Math.abs(uiPixels(a) - ui) < .1f
                                            && Math.abs(editorPixels(a) - editor) < .1f);
            if (!ready[0]) Thread.sleep(50);
        }
        assertTrue("Font sizes applied", ready[0]);
    }

    private void openFamily(boolean ui) {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsView page = a.findViewById(R.id.settings_screen);
                    if (ui) {
                        if (!page.appearanceOpen()) page.showAppearance();
                    } else if (a.findViewById(R.id.settings_editor_font) == null) page.showEditor();
                    assertTrue(
                            a.findViewById(ui ? R.id.settings_ui_font : R.id.settings_editor_font)
                                    .performClick());
                });
    }

    private void selectFamily(boolean ui, int index, boolean apply) {
        openFamily(ui);
        scenario.onActivity(
                a -> {
                    AlertDialog d = dialog(a);
                    android.widget.RadioGroup choices = d.findViewById(R.id.settings_font_choices);
                    choices.check(choices.getChildAt(index).getId());
                    d.getButton(
                                    apply
                                            ? DialogInterface.BUTTON_POSITIVE
                                            : DialogInterface.BUTTON_NEGATIVE)
                            .performClick();
                });
    }

    private void awaitTypeface(boolean editor, int resource) throws Exception {
        boolean[] ready = {false};
        long end = System.currentTimeMillis() + 6000;
        while (!ready[0] && System.currentTimeMillis() < end) {
            scenario.onActivity(
                    a -> {
                        TextView view =
                                a.findViewById(editor ? R.id.repeater_raw : R.id.history_filter);
                        ready[0] =
                                view.getTypeface()
                                        .equals(
                                                android.graphics.Typeface.create(
                                                        AppFonts.load(a, resource),
                                                        view.getTypeface().getStyle()));
                    });
            if (!ready[0]) Thread.sleep(40);
        }
        assertTrue("Selected font is applied to " + (editor ? "editor" : "interface"), ready[0]);
    }

    @Test
    public void familyPreviewCancelAndResetAreNotSavedUntilApply() {
        for (boolean ui : new boolean[] {true, false}) {
            openFamily(ui);
            scenario.onActivity(
                    a -> {
                        AlertDialog d = dialog(a);
                        android.widget.RadioGroup choices =
                                d.findViewById(R.id.settings_font_choices);
                        TextView preview = d.findViewById(R.id.settings_font_family_preview);
                        var original = preview.getTypeface();
                        choices.check(choices.getChildAt(2).getId());
                        assertNotEquals(original, preview.getTypeface());
                        assertEquals(AppSettings.UiFont.ROBOTO, settings.uiFont());
                        assertEquals(AppSettings.EditorFont.ROBOTO_MONO, settings.editorFont());
                        d.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
                        assertEquals(
                                choices.getChildAt(0).getId(), choices.getCheckedRadioButtonId());
                        assertEquals(original, preview.getTypeface());
                        d.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
                    });
        }
    }

    @Test
    public void independentFamiliesApplyToEditorsAndSurviveRecreation() throws Exception {
        Session session = Session.get(context());
        byte[] ca = session.ca.encoded();
        ProxyEngine engine = session.engine;
        scenario.onActivity(
                a ->
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("GET /font-family HTTP/1.1\nHost: example.test\n\n"));
        selectFamily(true, 1, true);
        awaitTypeface(false, R.font.inter_family);
        awaitTypeface(true, R.font.robotomono_family);
        scenario.onActivity(
                a -> ((SettingsView) a.findViewById(R.id.settings_screen)).showEditor());
        for (int id : new int[] {R.id.replay_send, R.id.syntax_github}) {
            boolean[] matches = {false};
            float[] widths = new float[2];
            long deadline = System.currentTimeMillis() + 6000;
            while (!matches[0] && System.currentTimeMillis() < deadline) {
                scenario.onActivity(
                        a -> {
                            TextView view = a.findViewById(id);
                            android.graphics.Typeface expected =
                                    AppFonts.load(a, R.font.inter_family);
                            android.graphics.Paint
                                    actualPaint = new android.graphics.Paint(view.getPaint()),
                                    expectedPaint = new android.graphics.Paint(view.getPaint());
                            expectedPaint.setTypeface(expected);
                            widths[0] = expectedPaint.measureText("Hamburgefontsiv 0123456789");
                            widths[1] = actualPaint.measureText("Hamburgefontsiv 0123456789");
                            matches[0] = Math.abs(widths[0] - widths[1]) < .1f;
                        });
                if (!matches[0]) Thread.sleep(40);
            }
            assertEquals("Material control font " + id, widths[0], widths[1], .1f);
        }
        selectFamily(false, 1, true);
        awaitTypeface(true, R.font.jetbrainsmono_family);
        awaitTypeface(false, R.font.inter_family);
        scenario.recreate();
        awaitTypeface(true, R.font.jetbrainsmono_family);
        awaitTypeface(false, R.font.inter_family);
        scenario.onActivity(
                a -> {
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .contains("/font-family"));
                    assertEquals(
                            AppFonts.editor(a),
                            ((TextView) a.findViewById(R.id.intercept_raw)).getTypeface());
                });
        assertArrayEquals(ca, session.ca.encoded());
        assertSame(engine, session.engine);
        assertEquals(100, settings.uiFontPercent());
        assertEquals(13, settings.editorFontSize());
        selectFamily(true, 2, true);
        awaitTypeface(false, R.font.manrope_family);
        selectFamily(false, 2, true);
        awaitTypeface(true, R.font.ibmplexmono);
    }

    @Test
    public void bundledFontsLoadAndEditorFamiliesAreMonospaced() {
        for (var font : AppSettings.UiFont.values())
            assertNotNull(AppFonts.load(context(), font.resource));
        android.graphics.Paint paint = new android.graphics.Paint();
        paint.setTextSize(32);
        for (var font : AppSettings.EditorFont.values()) {
            paint.setTypeface(AppFonts.load(context(), font.resource));
            assertEquals(
                    font.label, paint.measureText("iiiiii"), paint.measureText("WWWWWW"), .05f);
        }
        String store = "font-family-preferences-" + UUID.randomUUID();
        try {
            AppSettings p = new AppSettings(context(), store);
            p.setUiFont(AppSettings.UiFont.MANROPE);
            p.setEditorFont(AppSettings.EditorFont.IBM_PLEX_MONO);
            AppSettings loaded = new AppSettings(context(), store);
            assertEquals(AppSettings.UiFont.MANROPE, loaded.uiFont());
            assertEquals(AppSettings.EditorFont.IBM_PLEX_MONO, loaded.editorFont());
            context()
                    .getSharedPreferences(store, 0)
                    .edit()
                    .putString("ui_font", "removed")
                    .putString("editor_font", "removed")
                    .commit();
            assertEquals(AppSettings.UiFont.ROBOTO, p.uiFont());
            assertEquals(AppSettings.EditorFont.ROBOTO_MONO, p.editorFont());
        } finally {
            context().deleteSharedPreferences(store);
        }
    }

    @Test
    public void previewsCancelAndResetDoNotChangeStoredValuesUntilApply() {
        for (boolean ui : new boolean[] {true, false}) {
            open(ui);
            scenario.onActivity(
                    a -> {
                        AlertDialog d = dialog(a);
                        Slider slider = d.findViewById(R.id.settings_font_slider);
                        TextView preview = d.findViewById(R.id.settings_font_preview);
                        float before = preview.getTextSize();
                        slider.setValue(ui ? 150 : 24);
                        assertTrue(preview.getTextSize() > before);
                        assertEquals(100, settings.uiFontPercent());
                        assertEquals(13, settings.editorFontSize());
                        d.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
                        assertEquals(ui ? 100 : 13, slider.getValue(), .001f);
                        d.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
                    });
        }
        assertEquals(100, settings.uiFontPercent());
        assertEquals(13, settings.editorFontSize());
    }

    @Test
    public void independentSizesSurviveRecreationWithoutLosingDraftCaOrProxy() throws Exception {
        float[] initial = new float[2], large = new float[1];
        Session session = Session.get(context());
        byte[] ca = session.ca.encoded();
        ProxyEngine engine = session.engine;
        float system = context().getResources().getConfiguration().fontScale;
        scenario.onActivity(
                a -> {
                    initial[0] = uiPixels(a);
                    initial[1] = editorPixels(a);
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText("POST /font HTTP/1.1\nHost: example.test\n\nkeep-font-draft");
                });
        choose(true, 150);
        long deadline = System.currentTimeMillis() + 6000;
        boolean[] applied = {false};
        while (!applied[0] && System.currentTimeMillis() < deadline) {
            scenario.onActivity(
                    a -> {
                        large[0] = uiPixels(a);
                        applied[0] = large[0] > initial[0] + 1;
                    });
            if (!applied[0]) Thread.sleep(50);
        }
        assertTrue(applied[0]);
        waitSizes(large[0], initial[1]);
        assertEquals(150, new AppSettings(context()).uiFontPercent());
        choose(false, 20);
        float expected =
                android.util.TypedValue.applyDimension(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        20,
                        context().getResources().getDisplayMetrics());
        waitSizes(large[0], expected);
        scenario.recreate();
        waitSizes(large[0], expected);
        scenario.onActivity(
                a -> {
                    assertEquals(
                            system, context().getResources().getConfiguration().fontScale, .001f);
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("keep-font-draft"));
                    assertEquals(
                            expected,
                            ((TextView) a.findViewById(R.id.syntax_preview)).getTextSize(),
                            .1f);
                });
        assertArrayEquals(ca, session.ca.encoded());
        assertSame(engine, session.engine);
        open(false);
        scenario.onActivity(
                a -> {
                    AlertDialog d = dialog(a);
                    d.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
                    d.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
                });
        waitSizes(large[0], initial[1]);
        open(true);
        scenario.onActivity(
                a -> {
                    AlertDialog d = dialog(a);
                    d.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
                    d.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
                });
        waitSizes(initial[0], initial[1]);
    }

    @Test
    public void preferencesClampAndPersistIndependently() {
        String name = "font-preferences-" + UUID.randomUUID();
        try {
            var p = new AppSettings(context(), name);
            assertEquals(100, p.uiFontPercent());
            assertEquals(13, p.editorFontSize());
            p.setFontSizes(Integer.MAX_VALUE, 99);
            var loaded = new AppSettings(context(), name);
            assertEquals(150, loaded.uiFontPercent());
            assertEquals(24, loaded.editorFontSize());
            p.setFontSizes(0, 0);
            assertEquals(80, p.uiFontPercent());
            assertEquals(8, p.editorFontSize());
        } finally {
            context().deleteSharedPreferences(name);
        }
    }

    private void weight() {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsView page = a.findViewById(R.id.settings_screen);
                    if (a.findViewById(R.id.settings_editor_weight) == null) page.showEditor();
                    a.findViewById(R.id.settings_editor_weight).performClick();
                });
    }

    private void weightChoice(AppSettings.EditorWeight value, boolean apply) {
        weight();
        scenario.onActivity(
                a -> {
                    AlertDialog d = dialog(a);
                    android.widget.RadioGroup choices =
                            d.findViewById(R.id.settings_weight_choices);
                    choices.check(choices.getChildAt(value.ordinal()).getId());
                    d.getButton(
                                    apply
                                            ? DialogInterface.BUTTON_POSITIVE
                                            : DialogInterface.BUTTON_NEGATIVE)
                            .performClick();
                });
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 28)
    public void weightPreviewApplyAndRecreationPreserveTheInterfaceAndDraft() throws Exception {
        Session session = Session.get(context());
        byte[] ca = session.ca.encoded();
        ProxyEngine engine = session.engine;
        float[] before = new float[3];
        String draft = "POST /weight HTTP/2\nHost: example.test\n\nkeep this draft";
        scenario.onActivity(
                a -> {
                    ((EditText) a.findViewById(R.id.repeater_raw)).setText(draft);
                    TextView ui = a.findViewById(R.id.history_filter);
                    before[0] = ui.getTextSize();
                    before[1] = ui.getPaint().measureText("Interface ABC 012345");
                    before[2] = ((TextView) a.findViewById(R.id.repeater_raw)).getTextSize();
                });
        weight();
        scenario.onActivity(
                a -> {
                    AlertDialog d = dialog(a);
                    android.widget.RadioGroup choices =
                            d.findViewById(R.id.settings_weight_choices);
                    TextView preview = d.findViewById(R.id.settings_weight_preview);
                    choices.check(choices.getChildAt(1).getId());
                    assertEquals(500, preview.getTypeface().getWeight());
                    assertEquals(AppSettings.EditorWeight.REGULAR, settings.editorWeight());
                    d.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
                    assertEquals(400, preview.getTypeface().getWeight());
                    d.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
                });
        weightChoice(AppSettings.EditorWeight.MEDIUM, false);
        assertEquals(AppSettings.EditorWeight.REGULAR, settings.editorWeight());
        weightChoice(AppSettings.EditorWeight.MEDIUM, true);
        waitWeight(500);
        scenario.recreate();
        waitWeight(500);
        scenario.onActivity(
                a -> {
                    assertEquals(
                            draft,
                            ((TextView) a.findViewById(R.id.repeater_raw)).getText().toString());
                    TextView ui = a.findViewById(R.id.history_filter);
                    assertEquals(before[0], ui.getTextSize(), .01f);
                    assertEquals(before[1], ui.getPaint().measureText("Interface ABC 012345"), .1f);
                    assertEquals(
                            before[2],
                            ((TextView) a.findViewById(R.id.repeater_raw)).getTextSize(),
                            .01f);
                });
        assertArrayEquals(ca, session.ca.encoded());
        assertSame(engine, session.engine);
        selectFamily(false, 2, true);
        waitWeight(500);
        weightChoice(AppSettings.EditorWeight.BOLD, true);
        waitWeight(700);
        weightChoice(AppSettings.EditorWeight.REGULAR, true);
        waitWeight(400);
    }

    private void waitWeight(int weight) throws Exception {
        boolean[] ready = {false};
        long end = System.currentTimeMillis() + 6000;
        while (!ready[0] && System.currentTimeMillis() < end) {
            scenario.onActivity(
                    a -> {
                        ready[0] = true;
                        for (int id :
                                new int[] {
                                    R.id.repeater_raw,
                                    R.id.intercept_raw,
                                    R.id.intruder_raw,
                                    R.id.syntax_preview
                                })
                            ready[0] &=
                                    ((TextView) a.findViewById(id)).getTypeface().getWeight()
                                            == weight;
                    });
            if (!ready[0]) Thread.sleep(40);
        }
        assertTrue("Editor weights applied", ready[0]);
    }

    @Test
    public void realEditorWeightsKeepMonospacingAndAddInk() {
        for (var family : AppSettings.EditorFont.values()) {
            long previous = 0;
            for (var weight : AppSettings.EditorWeight.values()) {
                var face = AppFonts.editor(context(), family, weight);
                android.graphics.Paint paint =
                        new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                paint.setTypeface(face);
                paint.setTextSize(32);
                assertEquals(
                        family.label,
                        paint.measureText("iiiiii"),
                        paint.measureText("WWWWWW"),
                        .05f);
                if (android.os.Build.VERSION.SDK_INT >= 28)
                    assertEquals(weight.weight, face.getWeight());
                var image =
                        android.graphics.Bitmap.createBitmap(
                                800, 60, android.graphics.Bitmap.Config.ARGB_8888);
                new android.graphics.Canvas(image)
                        .drawText("POST /api/items Content-Type", 2, 42, paint);
                long ink = 0;
                for (int y = 0; y < 60; y++)
                    for (int x = 0; x < 800; x++)
                        ink += android.graphics.Color.alpha(image.getPixel(x, y));
                image.recycle();
                assertTrue(family.label + " " + weight + " has more ink", ink > previous);
                previous = ink;
            }
        }
        String name = "editor-weight-" + UUID.randomUUID();
        try {
            AppSettings p = new AppSettings(context(), name);
            assertEquals(AppSettings.EditorWeight.REGULAR, p.editorWeight());
            p.setEditorWeight(AppSettings.EditorWeight.MEDIUM);
            assertEquals(
                    AppSettings.EditorWeight.MEDIUM,
                    new AppSettings(context(), name).editorWeight());
            context()
                    .getSharedPreferences(name, 0)
                    .edit()
                    .putString("editor_font_weight", "removed")
                    .commit();
            assertEquals(AppSettings.EditorWeight.REGULAR, p.editorWeight());
            context()
                    .getSharedPreferences(name, 0)
                    .edit()
                    .putInt("editor_font_weight", 500)
                    .commit();
            assertEquals(AppSettings.EditorWeight.REGULAR, p.editorWeight());
        } finally {
            context().deleteSharedPreferences(name);
        }
    }
}
