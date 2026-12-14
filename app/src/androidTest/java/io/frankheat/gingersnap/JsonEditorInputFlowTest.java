package io.frankheat.gingersnap;

import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.LinearLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class JsonEditorInputFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private NumberedMessageEditText field;
    private ChunkedMessageEditor chunks;
    private View overlay;
    private static final String HEADER = "POST /json HTTP/1.1\nContent-Type: application/json\n\n";

    @Before
    public void open() {
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    field = new NumberedMessageEditText(a);
                    field.setInputType(
                            InputType.TYPE_CLASS_TEXT
                                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                    var layout = new LinearLayout(a);
                    layout.setOrientation(LinearLayout.VERTICAL);
                    layout.setBackgroundColor(0xffffffff);
                    layout.addView(field, new LinearLayout.LayoutParams(-1, -1));
                    overlay = layout;
                    ((ViewGroup) a.getWindow().getDecorView())
                            .addView(overlay, new ViewGroup.LayoutParams(-1, -1));
                    field.requestFocus();
                });
    }

    @After
    public void close() {
        if (scenario != null) {
            scenario.onActivity(
                    a -> {
                        if (overlay.getParent() instanceof ViewGroup parent)
                            parent.removeView(overlay);
                    });
            scenario.close();
        }
    }

    private void text(String marked) {
        int caret = marked.indexOf('|');
        field.setText(marked.replace("|", ""));
        field.setSelection(caret);
    }

    private InputConnection input(NumberedMessageEditText value) {
        return value.onCreateInputConnection(new EditorInfo());
    }

    private <T> T read(Function<MainActivity, T> f) {
        var value = new AtomicReference<T>();
        scenario.onActivity(a -> value.set(f.apply(a)));
        return value.get();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(30);
        }
        assertTrue(ready.getAsBoolean());
    }

    @Test
    public void keyboardCommitCompletesObjectsAndKeepsTheCaretInside() {
        scenario.onActivity(
                a -> {
                    text(HEADER + "|");
                    assertTrue(input(field).commitText("{", 1));
                    assertEquals(HEADER + "{\n  \n}", field.getText().toString());
                    assertEquals(HEADER.length() + 4, field.getSelectionStart());
                    input(field).commitText("\"", 1);
                    assertEquals(HEADER + "{\n  \"\"\n}", field.getText().toString());
                    input(field).deleteSurroundingText(1, 0);
                    assertEquals(HEADER + "{\n  \n}", field.getText().toString());
                    input(field).commitText("}", 1);
                    assertEquals(HEADER + "{\n}", field.getText().toString());
                    assertEquals(field.length(), field.getSelectionStart());
                });
    }

    @Test
    public void composingKeyboardCommitsDoNotDuplicateAutoPairedQuotes() {
        scenario.onActivity(
                a -> {
                    text(HEADER + "{\n  |\n}");
                    var connection = input(field);
                    connection.commitText("\"", 1);
                    connection.setComposingText("name", 1);
                    connection.commitText("name\"", 1);
                    assertEquals(HEADER + "{\n  \"name\"\n}", field.getText().toString());
                    assertEquals(
                            field.getText().toString().indexOf("name") + 5,
                            field.getSelectionStart());
                });
    }

    @Test
    public void hardwareEnterAndImeEnterBothIndentAfterAComma() {
        scenario.onActivity(
                a -> {
                    for (boolean hardware : new boolean[] {false, true}) {
                        text(HEADER + "{\n  \"x\": \"y\",|\n}");
                        if (hardware)
                            field.onKeyDown(
                                    KeyEvent.KEYCODE_ENTER,
                                    new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
                        else input(field).commitText("\n", 1);
                        assertEquals(
                                HEADER + "{\n  \"x\": \"y\",\n  \n}", field.getText().toString());
                        assertEquals(
                                field.getText().toString().lastIndexOf("\n}"),
                                field.getSelectionStart());
                    }
                });
    }

    @Test
    public void programmaticChangesPastesHeadersAndStringsAreNotReformatted() {
        scenario.onActivity(
                a -> {
                    String raw = HEADER + "{\"x\":{\"y\":1}}";
                    field.setText(raw);
                    assertEquals(raw, field.getText().toString());
                    text(HEADER + "|");
                    input(field).commitText("{\"x\":1}", 1);
                    assertEquals(HEADER + "{\"x\":1}", field.getText().toString());
                    text("POST / HTTP/1.1\nX-Test: |");
                    input(field).commitText("{", 1);
                    assertEquals("POST / HTTP/1.1\nX-Test: {", field.getText().toString());
                    text(HEADER + "{\"x\":\"hello|\"}");
                    input(field).commitText("[", 1);
                    assertEquals(HEADER + "{\"x\":\"hello[\"}", field.getText().toString());
                });
    }

    @Test
    public void virtualizedCellsUseTheWholeHttpMessageForJsonContext() throws Exception {
        String raw = HEADER + "{\n  \"padding\": \"" + "a".repeat(70000) + "\",\n  \"items\": \n}";
        int caret = raw.lastIndexOf("\n}");
        scenario.onActivity(
                a -> {
                    var layout = (LinearLayout) overlay;
                    field.setText(raw);
                    field.setVisibility(View.GONE);
                    field.setLayoutParams(new LinearLayout.LayoutParams(-1, 0));
                    chunks = new ChunkedMessageEditor(a, field);
                    layout.addView(chunks, new LinearLayout.LayoutParams(-1, -1));
                    chunks.focusAt(caret);
                });
        await(() -> read(a -> chunks.findFocus() instanceof NumberedMessageEditText));
        scenario.onActivity(
                a -> {
                    var cell = (NumberedMessageEditText) chunks.findFocus();
                    assertTrue(input(cell).commitText("[", 1));
                    assertEquals(
                            raw.substring(0, caret) + "[\n    \n  ]" + raw.substring(caret),
                            field.getText().toString());
                    assertEquals(caret + 6, chunks.selection());
                });
    }

    @Test
    public void virtualizedSelectionSurvivesRebindingWithoutOpeningTheKeyboard() throws Exception {
        String raw = HEADER + "line of text\n".repeat(7000);
        int caret = raw.length() - 20;
        scenario.onActivity(
                a -> {
                    var layout = (LinearLayout) overlay;
                    field.setText(raw);
                    field.setVisibility(View.GONE);
                    field.setLayoutParams(new LinearLayout.LayoutParams(-1, 0));
                    chunks = new ChunkedMessageEditor(a, field);
                    layout.addView(chunks, new LinearLayout.LayoutParams(-1, -1));
                    chunks.focusAt(caret);
                });
        await(() -> read(a -> chunks.findFocus() instanceof NumberedMessageEditText));
        scenario.onActivity(
                a -> {
                    var cell = (NumberedMessageEditText) chunks.findFocus();
                    int start = cell.getSelectionStart();
                    cell.setSelection(start, start + 5);
                    int first = chunks.selection(), last = chunks.selectionEnd();
                    var scroll = chunks.scrollState();
                    chunks.clearFocus();
                    field.setText(raw);
                    chunks.restore(scroll, first, last);
                    assertEquals(caret, field.getSelectionStart());
                    assertEquals(caret + 5, field.getSelectionEnd());
                });
        await(
                () ->
                        read(
                                a -> {
                                    for (int i = 0; i < chunks.getChildCount(); i++) {
                                        var cell = (NumberedMessageEditText) chunks.getChildAt(i);
                                        if (cell.getSelectionEnd() - cell.getSelectionStart() == 5)
                                            return true;
                                    }
                                    return false;
                                }));
        scenario.onActivity(
                a -> assertFalse("Restoring selection must not focus an editor", chunks.editing()));
    }
}
