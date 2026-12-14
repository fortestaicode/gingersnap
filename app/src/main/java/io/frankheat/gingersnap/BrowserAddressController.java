package io.frankheat.gingersnap;

import android.content.res.ColorStateList;
import android.text.InputFilter;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textfield.TextInputEditText;
import java.io.IOException;

/** Owns browser address editing, local suggestions and IME lifecycle; never owns WebViews. */
final class BrowserAddressController {
    interface Actions {
        boolean canBrowse();

        void navigate(String url);

        void releaseFocus();

        void closeFind();

        void changed();

        void renderBrowser();

        void overview();

        void saveDraft();

        void error(String message);
    }

    private final AppCompatActivity activity;
    private final BrowserLibrary library;
    private final BrowserPreferences preferences;
    private final Actions actions;
    private final ScreenWidgets widgets;
    final LinearLayout row;
    private final BrowserSuggestions suggestions;
    private TextInputEditText address;
    private MaterialButton searchBack, searchClear, searchCopy;
    private boolean searching, addressInsecure, disposed;
    private String shownTab = "";
    private long keyboardGeneration;

    BrowserAddressController(
            AppCompatActivity activity,
            BrowserLibrary library,
            BrowserPreferences preferences,
            Actions actions,
            BrowserAddressGestures.Listener gestures) {
        this.activity = activity;
        this.library = library;
        this.preferences = preferences;
        this.actions = actions;
        widgets = new ScreenWidgets(activity);
        row = build(gestures);
        suggestions =
                new BrowserSuggestions(
                        activity,
                        library,
                        preferences,
                        value -> {
                            if (disposed) return;
                            address.setText(value);
                            submit();
                        },
                        value -> {
                            if (disposed) return;
                            address.requestFocus();
                            address.setText(value);
                            address.setSelection(address.length());
                            showKeyboard();
                        });
    }

    View suggestionsView() {
        return suggestions;
    }

    // The host starts persistence only after all tool screens have been constructed.
    void observeDrafts() {
        widgets.watch(
                address,
                () -> {
                    if (!disposed) actions.saveDraft();
                });
    }

    private String getString(int id, Object... args) {
        return activity.getString(id, args);
    }

    private int dp(int value) {
        return widgets.dp(value);
    }

    private int color(int attr) {
        return widgets.color(attr);
    }

    private LinearLayout build(BrowserAddressGestures.Listener gestures) {
        LinearLayout urlRow = widgets.row();
        urlRow.setId(R.id.browser_address_bar);
        urlRow.setPadding(dp(8), dp(6), dp(4), dp(6));
        searchBack =
                widgets.browserIconButton(
                        getString(R.string.ui_back), R.drawable.ic_back, this::cancel);
        searchBack.setId(R.id.browser_search_back);
        searchBack.setVisibility(View.GONE);
        urlRow.addView(searchBack);
        MaterialCardView addressPill = widgets.card();
        addressPill.setRadius(dp(24));
        addressPill.setStrokeWidth(0);
        addressPill.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerHighest));
        LinearLayout addressContents = widgets.row();
        addressPill.addView(addressContents, new FrameLayout.LayoutParams(-1, -1));
        address = new TextInputEditText(activity);
        address.setId(R.id.address);
        address.setSingleLine(true);
        address.setTextSize(16);
        address.setHint(R.string.browser_address_hint);
        address.setContentDescription(getString(R.string.ui_web_address));
        address.setBackground(null);
        address.setPadding(dp(12), 0, dp(12), 0);
        address.setGravity(Gravity.CENTER_VERTICAL);
        address.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        address.setHintTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        address.setSelectAllOnFocus(true);
        address.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        address.setFilters(new InputFilter[] {new InputFilter.LengthFilter(8192)});
        address.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        address.setText(Workspace.DEFAULT_ADDRESS);
        address.setOnEditorActionListener(
                (v, action, event) -> {
                    if (event != null
                            && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                                    || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getRepeatCount() == 0) submit();
                        return true;
                    }
                    if (event == null
                            && (action == EditorInfo.IME_ACTION_SEARCH
                                    || action == EditorInfo.IME_ACTION_GO
                                    || action == EditorInfo.IME_ACTION_DONE
                                    || action == EditorInfo.IME_NULL)) {
                        submit();
                        return true;
                    }
                    return false;
                });
        addressContents.addView(address, new LinearLayout.LayoutParams(0, -1, 1));
        searchCopy =
                widgets.browserIconButton(
                        getString(R.string.browser_copy_address),
                        R.drawable.ic_copy,
                        () -> {
                            String value = address.getText().toString();
                            if (value.isEmpty()) return;
                            activity.getSystemService(android.content.ClipboardManager.class)
                                    .setPrimaryClip(
                                            android.content.ClipData.newPlainText(
                                                    getString(R.string.ui_web_address), value));
                            if (android.os.Build.VERSION.SDK_INT < 33)
                                actions.error(getString(R.string.browser_address_copied));
                        });
        searchCopy.setId(R.id.browser_search_copy);
        searchCopy.setVisibility(View.GONE);
        addressContents.addView(searchCopy);
        searchClear =
                widgets.browserIconButton(
                        getString(R.string.browser_clear_address),
                        R.drawable.ic_close,
                        () -> {
                            address.requestFocus();
                            address.setText("");
                        });
        searchClear.setId(R.id.browser_search_clear);
        searchClear.setVisibility(View.GONE);
        addressContents.addView(searchClear);
        address.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused && !searching) setSearching(true);
                });
        widgets.watch(
                address,
                () -> {
                    updateAddressPresentation();
                    searchCopy.setEnabled(address.length() > 0);
                    if (searching && suggestions != null)
                        suggestions.update(address.getText().toString());
                });
        BrowserAddressGestures addressGestures =
                new BrowserAddressGestures(
                        activity,
                        () -> searching || address.hasFocus(),
                        gestures,
                        actions::overview);
        addressGestures.setId(R.id.browser_address_gestures);
        addressGestures.addView(addressPill, new FrameLayout.LayoutParams(-1, -1));
        urlRow.addView(addressGestures, new LinearLayout.LayoutParams(0, dp(48), 1));
        return urlRow;
    }

    String text() {
        return address.getText().toString();
    }

    void text(String value) {
        address.setText(value);
    }

    boolean searching() {
        return searching;
    }

    void renderControls() {
        searchBack.setVisibility(searching ? View.VISIBLE : View.GONE);
        searchClear.setVisibility(searching ? View.VISIBLE : View.GONE);
        searchCopy.setVisibility(searching ? View.VISIBLE : View.GONE);
        searchCopy.setEnabled(address.length() > 0);
    }

    void submit() {
        if (disposed || !actions.canBrowse()) return;
        String value;
        try {
            value = BrowserAddress.resolve(text(), preferences.searchEngine());
        } catch (IOException error) {
            actions.error(error.getMessage());
            return;
        }
        String submitted = text().trim();
        if (preferences.saveHistory() && value.equals(preferences.searchEngine().search(submitted)))
            library.searched(submitted);
        actions.releaseFocus();
        setSearching(false);
        actions.navigate(value);
    }

    private void setSearching(boolean focused) {
        if (disposed) return;
        if (focused) actions.closeFind();
        else keyboardGeneration++;
        searching = focused;
        updateAddressPresentation();
        if (suggestions != null) {
            if (focused) suggestions.show();
            else suggestions.hide();
        }
        actions.changed();
    }

    void cancel() {
        if (disposed) return;
        keyboardGeneration++;
        actions.releaseFocus();
        if (searching) {
            setSearching(false);
            actions.renderBrowser();
        }
    }

    void focus() {
        if (disposed) return;
        address.requestFocus();
        address.selectAll();
        showKeyboard();
    }

    private void showKeyboard() {
        long generation = ++keyboardGeneration;
        address.post(
                () -> {
                    if (!disposed
                            && generation == keyboardGeneration
                            && searching
                            && address.hasFocus()
                            && address.isShown())
                        activity.getSystemService(InputMethodManager.class)
                                .showSoftInput(address, InputMethodManager.SHOW_IMPLICIT);
                });
    }

    void sync(BrowserTabs.Tab tab) {
        if (disposed) return;
        if (!shownTab.equals(tab.id)) {
            shownTab = tab.id;
            actions.releaseFocus();
            if (searching) setSearching(false);
            text(tab.url.equals("about:blank") ? "" : tab.url);
        } else if (!searching && !address.hasFocus()) {
            String value = tab.url.equals("about:blank") ? "" : tab.url;
            if (!text().equals(value)) text(value);
        }
        updateAddressPresentation();
    }

    void dispose() {
        disposed = true;
        keyboardGeneration++;
        suggestions.hide();
    }

    private void updateAddressPresentation() {
        if (address == null) return;
        BrowserAddressPresentation.update(address, searching || address.hasFocus());
        boolean insecure =
                !searching && address.getText().toString().regionMatches(true, 0, "http://", 0, 7);
        if (insecure == addressInsecure) return;
        addressInsecure = insecure;
        address.setCompoundDrawablesRelativeWithIntrinsicBounds(
                insecure ? R.drawable.ic_info : 0, 0, 0, 0);
        address.setCompoundDrawablePadding(dp(6));
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
                address,
                ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        address.setContentDescription(
                getString(insecure ? R.string.browser_address_insecure : R.string.ui_web_address));
    }
}
