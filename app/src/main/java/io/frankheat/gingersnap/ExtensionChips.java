package io.frankheat.gingersnap;

import android.content.Context;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.util.*;

/** Editable extension list. Unsubmitted input is included when the filter draft is applied. */
final class ExtensionChips extends LinearLayout {
    private final ChipGroup chips;
    private final TextInputEditText input;
    private final Set<String> selected = new TreeSet<>();

    ExtensionChips(Context context, int hint, String tag, Collection<String> values) {
        super(context);
        setOrientation(VERTICAL);
        TextInputLayout box =
                new TextInputLayout(
                        context, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(hint);
        box.setEndIconMode(TextInputLayout.END_ICON_CUSTOM);
        box.setEndIconDrawable(R.drawable.ic_add);
        box.setEndIconContentDescription(R.string.extension_add);
        input = new TextInputEditText(box.getContext());
        input.setTag(tag);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(8192)});
        box.addView(input);
        LayoutParams params = new LayoutParams(-1, -2);
        params.topMargin = Math.round(12 * getResources().getDisplayMetrics().density);
        addView(box, params);
        chips = new ChipGroup(context);
        chips.setSingleLine(false);
        chips.setChipSpacingHorizontal(Math.round(8 * getResources().getDisplayMetrics().density));
        addView(chips, new LayoutParams(-1, -2));
        selected.addAll(HistoryQuery.extensions(values));
        render();
        box.setEndIconOnClickListener(v -> commit());
        input.setOnEditorActionListener(
                (v, action, event) -> {
                    if (action == EditorInfo.IME_ACTION_DONE) {
                        commit();
                        return true;
                    }
                    return false;
                });
    }

    private Set<String> draft() {
        return HistoryQuery.extensions(Arrays.asList(input.getText().toString().split("[,;\\s]+")));
    }

    private void commit() {
        selected.addAll(draft());
        input.setText("");
        render();
    }

    Set<String> values() {
        Set<String> result = new TreeSet<>(selected);
        result.addAll(draft());
        return result;
    }

    void clear() {
        selected.clear();
        input.setText("");
        render();
    }

    Bundle state() {
        Bundle state = new Bundle();
        state.putStringArrayList("values", new ArrayList<>(selected));
        state.putString("draft", input.getText().toString());
        return state;
    }

    void restore(Bundle state, String legacy) {
        clear();
        if (state == null) {
            input.setText(legacy);
            return;
        }
        List<String> values = state.getStringArrayList("values");
        if (values != null) selected.addAll(HistoryQuery.extensions(values));
        input.setText(state.getString("draft", ""));
        render();
    }

    private void render() {
        chips.removeAllViews();
        chips.setVisibility(selected.isEmpty() ? View.GONE : View.VISIBLE);
        for (String value : selected) {
            Chip chip =
                    new Chip(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    getContext(), R.style.ThemeOverlay_Gingersnap_FilterChip));
            chip.setText(value);
            chip.setCheckable(false);
            chip.setEnsureMinTouchTargetSize(true);
            chip.setCloseIconResource(R.drawable.ic_close);
            chip.setCloseIconVisible(true);
            chip.setCloseIconContentDescription(
                    getContext().getString(R.string.extension_remove, value));
            chip.setOnCloseIconClickListener(
                    v -> {
                        selected.remove(value);
                        render();
                    });
            chips.addView(chip);
        }
    }
}
