package io.frankheat.gingersnap;

import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import org.junit.*;
import java.util.Set;
import static org.junit.Assert.*;

public class ExtensionChipsTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void addingRemovingAndRestoringPreservesCommittedAndDraftValues() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ExtensionChips view =
                                new ExtensionChips(
                                        a,
                                        R.string.history_filter_show,
                                        "extensions",
                                        Set.of("js"));
                        EditText input = view.findViewWithTag("extensions");
                        input.setText(".JSON, js; CSS");
                        input.onEditorAction(EditorInfo.IME_ACTION_DONE);
                        assertEquals(Set.of("js", "json", "css"), view.values());
                        assertEquals("", input.getText().toString());
                        ChipGroup group = (ChipGroup) view.getChildAt(1);
                        for (int i = 0; i < group.getChildCount(); i++) {
                            Chip chip = (Chip) group.getChildAt(i);
                            if (chip.getText().toString().equals("js")) {
                                chip.performCloseIconClick();
                                break;
                            }
                        }
                        assertEquals(Set.of("json", "css"), view.values());
                        input.setText("png");
                        ExtensionChips restored =
                                new ExtensionChips(
                                        a, R.string.history_filter_show, "restored", Set.of());
                        restored.restore(view.state(), "");
                        assertEquals(Set.of("json", "css", "png"), restored.values());
                        assertEquals(
                                "png",
                                ((EditText) restored.findViewWithTag("restored"))
                                        .getText()
                                        .toString());
                        restored.clear();
                        assertTrue(restored.values().isEmpty());
                        assertEquals(0, ((ChipGroup) restored.getChildAt(1)).getChildCount());
                        restored.restore(null, "jpg, gif");
                        assertEquals(Set.of("jpg", "gif"), restored.values());
                    });
        }
    }
}
