package io.frankheat.gingersnap;

import android.content.Context;
import android.net.Uri;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import com.google.android.material.color.MaterialColors;
import java.util.*;
import java.util.function.*;

/** Searchable bounded rows; document identity distinguishes equal-origin/equal-URL contexts. */
@android.annotation.SuppressLint("ViewConstructor")
final class BrowserFrameSelector extends LinearLayout {
    private record Choice(BrowserFrames.Frame frame, String name, String detail, int depth) {}

    private final BrowserFrames frames;
    private final Supplier<BrowserFrames.Frame> selected;
    private final Supplier<String> mainUrl;
    private final Consumer<BrowserFrames.Frame> change;
    private final MaterialButton button;
    private final Runnable observer = this::refresh;
    private AlertDialog dialog, details;
    private EditText search;
    private ListView list;
    private Choices adapter;

    BrowserFrameSelector(
            Context context,
            BrowserFrames frames,
            Supplier<BrowserFrames.Frame> selected,
            Supplier<String> mainUrl,
            Consumer<BrowserFrames.Frame> change) {
        super(context);
        this.frames = frames;
        this.selected = selected;
        this.mainUrl = mainUrl;
        this.change = change;
        setGravity(Gravity.CENTER_VERTICAL);
        button =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        button.setId(R.id.browser_frame_selector);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setTextAlignment(TEXT_ALIGNMENT_VIEW_START);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        button.setTextSize(14);
        button.setIconResource(R.drawable.ic_down);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        button.setIconSize(dp(20));
        button.setIconPadding(dp(8));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        addView(button, new LayoutParams(-1, dp(48)));
        button.setOnClickListener(v -> show());
        if (frames != null) frames.observe(observer);
        refresh();
    }

    private void refresh() {
        BrowserFrames.Frame frame = selected.get();
        String label =
                frame == null
                        ? getContext().getString(R.string.frame_main)
                        : !frames.available(frame)
                                ? getContext().getString(R.string.frame_unavailable)
                                : name(frame, 0);
        String url = frame == null ? mainUrl.get() : frame.url;
        button.setText(
                getContext()
                        .getString(
                                R.string.status_with_detail,
                                label,
                                shortUrl(url, frame == null ? "" : frame.origin)));
        button.setContentDescription(
                getContext().getString(R.string.frame_choose) + ": " + label + ", " + url);
        if (adapter != null) adapter.filter();
    }

    private String name(BrowserFrames.Frame frame, int number) {
        return !frame.name.isEmpty()
                ? frame.name
                : !frame.title.isEmpty()
                        ? frame.title
                        : number > 0
                                ? getContext().getString(R.string.frame_number, number)
                                : getContext().getString(R.string.frame_embedded);
    }

    static String shortUrl(String url, String origin) {
        if (url == null) return "";
        Uri uri = Uri.parse(url);
        String value =
                uri.getHost() == null
                        ? (origin == null || origin.isEmpty() ? url : origin + " · " + url)
                        : uri.buildUpon().clearQuery().fragment(null).build().toString();
        return BrowserConsoleStore.clip(value, 240);
    }

    private void show() {
        if (frames == null) {
            dialog =
                    new MaterialAlertDialogBuilder(getContext())
                            .setTitle(R.string.frame_choose)
                            .setMessage(R.string.storage_no_page)
                            .setPositiveButton(R.string.ui_close, null)
                            .show();
            return;
        }
        if (!frames.supported) {
            dialog =
                    new MaterialAlertDialogBuilder(getContext())
                            .setTitle(R.string.frame_choose)
                            .setMessage(R.string.frame_unsupported)
                            .setPositiveButton(R.string.ui_close, null)
                            .show();
            return;
        }
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        body.setPadding(dp(12), dp(4), dp(12), 0);
        TextInputLayout box =
                new TextInputLayout(
                        getContext(),
                        null,
                        com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(R.string.frame_search);
        box.setBoxCornerRadii(dp(28), dp(28), dp(28), dp(28));
        search = new TextInputEditText(box.getContext());
        search.setId(R.id.browser_frame_search);
        search.setSingleLine(true);
        search.setTextSize(16);
        box.addView(search);
        body.addView(box, new LayoutParams(-1, -2));
        list = new ListView(getContext());
        list.setId(R.id.browser_frame_list);
        list.setDivider(null);
        list.setSelector(ExpressiveUi.rowRipple(list));
        list.setDrawSelectorOnTop(true);
        adapter = new Choices();
        list.setAdapter(adapter);
        int height = Math.min(dp(480), getResources().getDisplayMetrics().heightPixels / 2);
        body.addView(list, new LayoutParams(-1, height));
        list.setOnItemClickListener(
                (parent, row, index, id) -> {
                    Choice choice = adapter.values.get(index);
                    if (choice.frame() != null && !frames.available(choice.frame())) {
                        details(choice);
                        return;
                    }
                    change.accept(choice.frame());
                    dialog.dismiss();
                    refresh();
                });
        list.setOnItemLongClickListener(
                (parent, row, index, id) -> {
                    details(adapter.values.get(index));
                    return true;
                });
        search.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        adapter.filter();
                    }

                    public void afterTextChanged(Editable e) {}
                });
        dialog =
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.frame_choose)
                        .setView(body)
                        .setNeutralButton(R.string.storage_refresh, (d, w) -> {})
                        .setNegativeButton(R.string.ui_close, null)
                        .create();
        AlertDialog opened = dialog;
        android.view.ViewTreeObserver.OnGlobalLayoutListener sizing =
                () -> {
                    if (list == null || !opened.isShowing()) return;
                    android.graphics.Rect visible = new android.graphics.Rect();
                    opened.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
                    int available = Math.min(height, Math.max(dp(96), visible.height() - dp(220)));
                    var params = list.getLayoutParams();
                    if (params.height != available) {
                        params.height = available;
                        list.setLayoutParams(params);
                    }
                };
        opened.setOnDismissListener(
                d -> {
                    opened.getWindow()
                            .getDecorView()
                            .getViewTreeObserver()
                            .removeOnGlobalLayoutListener(sizing);
                    if (dialog == opened) {
                        dialog = null;
                        adapter = null;
                        search = null;
                        list = null;
                    }
                });
        opened.show();
        opened.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        opened.getWindow().getDecorView().getViewTreeObserver().addOnGlobalLayoutListener(sizing);
        opened.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> frames.refresh());
        adapter.filter();
        frames.refresh();
    }

    private void details(Choice choice) {
        if (details != null) details.dismiss();
        BrowserFrames.Frame frame = choice.frame();
        String url = frame == null ? mainUrl.get() : frame.url;
        String origin = frame == null ? BrowserFrames.displayOrigin(url) : frame.origin;
        String reason =
                frame == null || frames.available(frame)
                        ? getContext().getString(R.string.frame_connected)
                        : reason(frame);
        MaterialTextView text = text(14);
        text.setText(getContext().getString(R.string.frame_details_text, origin, url, reason));
        text.setSingleLine(false);
        text.setEllipsize(null);
        text.setTextIsSelectable(true);
        text.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(text);
        details =
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(choice.name())
                        .setView(scroll)
                        .setPositiveButton(R.string.ui_close, null)
                        .show();
    }

    private String reason(BrowserFrames.Frame frame) {
        return frame.reason.equals("opaque")
                ? getContext().getString(R.string.frame_opaque)
                : frame.reason.equals("unconnected")
                        ? getContext().getString(R.string.frame_not_connected)
                        : frame.reason;
    }

    void update() {
        refresh();
    }

    void dispose() {
        if (frames != null) frames.remove(observer);
        if (dialog != null) dialog.dismiss();
        if (details != null) details.dismiss();
    }

    private final class Choices extends BaseAdapter {
        List<Choice> values = List.of();

        void filter() {
            String query =
                    search == null ? "" : search.getText().toString().toLowerCase(Locale.ROOT);
            List<Choice> result = new ArrayList<>();
            String main = mainUrl.get();
            if (query.isEmpty()
                    || (getContext().getString(R.string.frame_main) + " " + main)
                            .toLowerCase(Locale.ROOT)
                            .contains(query))
                result.add(
                        new Choice(
                                null,
                                getContext().getString(R.string.frame_main),
                                shortUrl(main, ""),
                                0));
            List<BrowserFrames.Frame> all = frames.entries(), ordered = new ArrayList<>();
            Set<String> done = new HashSet<>();
            for (var frame : all)
                if (all.stream().noneMatch(p -> p.id.equals(frame.parent)))
                    append(frame, all, ordered, done);
            for (var frame : all) append(frame, all, ordered, done);
            for (int i = 0; i < ordered.size(); i++) {
                var frame = ordered.get(i);
                String label = name(frame, i + 1);
                if (!query.isEmpty()
                        && !(label + " " + frame.title + " " + frame.url + " " + frame.origin)
                                .toLowerCase(Locale.ROOT)
                                .contains(query)) continue;
                String secondary = shortUrl(frame.url, frame.origin);
                if (!frames.available(frame))
                    secondary =
                            getContext().getString(R.string.frame_unavailable) + " · " + secondary;
                result.add(new Choice(frame, label, secondary, frames.depth(frame) + 1));
            }
            values = List.copyOf(result);
            notifyDataSetChanged();
        }

        private void append(
                BrowserFrames.Frame frame,
                List<BrowserFrames.Frame> all,
                List<BrowserFrames.Frame> result,
                Set<String> done) {
            if (!done.add(frame.id)) return;
            result.add(frame);
            for (var child : all)
                if (child.parent.equals(frame.id)) append(child, all, result, done);
        }

        public int getCount() {
            return values.size();
        }

        public Object getItem(int position) {
            return values.get(position);
        }

        public long getItemId(int position) {
            return position;
        }

        public View getView(int position, View recycled, ViewGroup parent) {
            LinearLayout row;
            if (recycled instanceof LinearLayout) row = (LinearLayout) recycled;
            else {
                row = new LinearLayout(getContext());
                row.setGravity(Gravity.CENTER_VERTICAL);
                MaterialRadioButton radio = new MaterialRadioButton(getContext());
                radio.setClickable(false);
                radio.setFocusable(false);
                row.addView(radio, new LayoutParams(dp(40), dp(48)));
                LinearLayout lines = new LinearLayout(getContext());
                lines.setOrientation(VERTICAL);
                lines.addView(text(15), new LayoutParams(-1, -2));
                lines.addView(text(12), new LayoutParams(-1, -2));
                row.addView(lines, new LayoutParams(0, -2, 1));
                MaterialButton info =
                        new MaterialButton(
                                getContext(),
                                null,
                                com.google.android.material.R.attr.materialIconButtonStyle);
                info.setFocusable(false);
                info.setText("");
                info.setIconResource(R.drawable.ic_more);
                info.setIconPadding(0);
                info.setIconSize(dp(20));
                info.setMinWidth(0);
                info.setMinimumWidth(0);
                info.setPadding(dp(12), 0, dp(12), 0);
                row.addView(info, new LayoutParams(dp(48), dp(48)));
                row.setMinimumHeight(dp(72));
                row.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            }
            Choice choice = values.get(position);
            boolean checked = choice.frame() == selected.get(),
                    connected = choice.frame() == null || frames.available(choice.frame());
            row.setPadding(dp(4 + Math.min(4, choice.depth()) * 10), dp(8), 0, dp(8));
            ((MaterialRadioButton) row.getChildAt(0)).setChecked(checked);
            row.getChildAt(0).setEnabled(connected);
            LinearLayout lines = (LinearLayout) row.getChildAt(1);
            ((TextView) lines.getChildAt(0)).setText(choice.name());
            ((TextView) lines.getChildAt(1)).setText(choice.detail());
            row.setBackground(
                    checked
                            ? ExpressiveUi.rowSurface(
                                    row,
                                    MaterialColors.getColor(
                                            row,
                                            com.google.android.material.R.attr
                                                    .colorPrimaryContainer))
                            : null);
            row.setTag(
                    choice.frame() == null
                            ? "frame-choice:main"
                            : "frame-choice:" + choice.frame().id);
            MaterialButton info = (MaterialButton) row.getChildAt(2);
            info.setContentDescription(getContext().getString(R.string.frame_details));
            info.setOnClickListener(v -> details(choice));
            return row;
        }
    }

    private MaterialTextView text(int size) {
        MaterialTextView text = new MaterialTextView(getContext());
        text.setTextSize(size);
        text.setTextColor(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface));
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        return text;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
