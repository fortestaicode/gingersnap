package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.android.material.textview.MaterialTextView;
import java.io.IOException;
import java.net.URI;

/** Connection destination only. The HTTP editor owns the request path and query. */
final class RequestDestinationView extends LinearLayout {
    private final MaterialTextView authority;
    private final MaterialButton edit;
    private String url = "";
    private Runnable changed = () -> {};
    private AlertDialog dialog;
    private String bindingKey = "";
    private long editRevision;

    RequestDestinationView(Context context) {
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        authority = new MaterialTextView(context);
        authority.setTextSize(14);
        authority.setSingleLine(true);
        authority.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        authority.setTextColor(
                MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnSurfaceVariant));
        addView(authority, new LayoutParams(0, -2, 1));
        edit =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        edit.setId(R.id.destination_edit);
        edit.setIconResource(R.drawable.ic_edit);
        edit.setText("");
        edit.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        edit.setIconPadding(0);
        edit.setIconSize(dp(20));
        edit.setMinWidth(0);
        edit.setMinimumWidth(0);
        edit.setPadding(dp(12), 0, dp(12), 0);
        edit.setInsetTop(0);
        edit.setInsetBottom(0);
        edit.setIconTint(
                ColorStateList.valueOf(
                        MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)));
        edit.setContentDescription(context.getString(R.string.destination_edit));
        edit.setTooltipText(context.getString(R.string.destination_edit));
        edit.setOnClickListener(v -> edit());
        addView(edit, new LayoutParams(dp(48), dp(48)));
    }

    /** Stable message identity, independent of host/path: queued messages may share a URL. */
    void bind(String key) {
        if (!java.util.Objects.equals(bindingKey, key)) {
            bindingKey = key;
            invalidateEditor();
        }
    }

    private void invalidateEditor() {
        editRevision++;
        AlertDialog closing = dialog;
        dialog = null;
        if (closing != null) closing.dismiss();
    }

    void editingAllowed(boolean value) {
        edit.setVisibility(value ? VISIBLE : GONE);
        if (!value) invalidateEditor();
    }

    void onChanged(Runnable action) {
        changed = action;
    }

    String getText() {
        return url;
    }

    void setText(String value) {
        String next = value == null ? "" : value;
        if (!url.equals(next)) invalidateEditor();
        url = next;
        try {
            URI uri = HttpCodec.uri(url);
            authority.setText(uri.getHost());
            authority.setTooltipText(uri.getScheme() + "://" + RequestEndpoint.authority(uri));
        } catch (IOException e) {
            authority.setText("");
            authority.setTooltipText(null);
        }
        changed.run();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        edit.setEnabled(enabled);
        authority.setAlpha(enabled ? 1f : .38f);
        if (!enabled) invalidateEditor();
    }

    private void edit() {
        if (dialog != null || !isEnabled() || edit.getVisibility() != VISIBLE) return;
        long revision = editRevision;
        URI current;
        try {
            current = HttpCodec.uri(url);
        } catch (IOException e) {
            return;
        }
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        body.setPadding(dp(24), dp(8), dp(24), 0);
        TextInputLayout hostBox =
                new TextInputLayout(
                        getContext(),
                        null,
                        com.google.android.material.R.attr.textInputOutlinedStyle);
        hostBox.setHint(getContext().getString(R.string.destination_host));
        TextInputEditText host = new TextInputEditText(hostBox.getContext());
        host.setId(R.id.destination_host);
        host.setSingleLine(true);
        host.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        host.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        host.setFilters(new InputFilter[] {new InputFilter.LengthFilter(1024)});
        host.setText(current.getHost());
        hostBox.addView(host);
        body.addView(hostBox, new LayoutParams(-1, -2));
        TextInputLayout portBox =
                new TextInputLayout(
                        getContext(),
                        null,
                        com.google.android.material.R.attr.textInputOutlinedStyle);
        portBox.setHint(getContext().getString(R.string.destination_port));
        TextInputEditText port = new TextInputEditText(portBox.getContext());
        port.setId(R.id.destination_port);
        port.setSingleLine(true);
        port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        port.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        port.setFilters(new InputFilter[] {new InputFilter.LengthFilter(5)});
        port.setText(Integer.toString(RequestEndpoint.port(current)));
        portBox.addView(port);
        LayoutParams spacing = new LayoutParams(-1, -2);
        spacing.topMargin = dp(12);
        body.addView(portBox, spacing);
        MaterialSwitch tls = new MaterialSwitch(getContext());
        tls.setId(R.id.destination_tls);
        tls.setText(R.string.destination_https);
        tls.setChecked("https".equalsIgnoreCase(current.getScheme()));
        tls.setMinHeight(dp(56));
        body.addView(tls, new LayoutParams(-1, -2));
        android.widget.ScrollView scroll = new android.widget.ScrollView(getContext());
        scroll.addView(body);
        AlertDialog opened =
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.destination_edit)
                        .setView(scroll)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(R.string.browser_save, null)
                        .create();
        dialog = opened;
        opened.setOnShowListener(
                d ->
                        opened.getButton(AlertDialog.BUTTON_POSITIVE)
                                .setOnClickListener(
                                        v -> {
                                            if (dialog != opened
                                                    || !opened.isShowing()
                                                    || revision != editRevision) return;
                                            hostBox.setError(null);
                                            portBox.setError(null);
                                            try {
                                                RequestEndpoint.host(host.getText().toString());
                                            } catch (IOException e) {
                                                hostBox.setError(
                                                        getContext()
                                                                .getString(
                                                                        R.string
                                                                                .destination_invalid_host));
                                                return;
                                            }
                                            try {
                                                RequestEndpoint.port(port.getText().toString());
                                            } catch (IOException e) {
                                                portBox.setError(
                                                        getContext()
                                                                .getString(
                                                                        R.string
                                                                                .destination_invalid_port));
                                                return;
                                            }
                                            try {
                                                setText(
                                                        RequestEndpoint.parse(
                                                                host.getText().toString(),
                                                                port.getText().toString(),
                                                                tls.isChecked()));
                                                opened.dismiss();
                                            } catch (IOException e) {
                                                hostBox.setError(
                                                        getContext()
                                                                .getString(
                                                                        R.string
                                                                                .destination_invalid_host));
                                            }
                                        }));
        port.setOnEditorActionListener(
                (v, action, event) -> {
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                            && dialog == opened
                            && opened.isShowing()
                            && revision == editRevision) {
                        opened.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                        return true;
                    }
                    return false;
                });
        opened.setOnDismissListener(
                d -> {
                    if (dialog == opened) dialog = null;
                });
        InputDialogs.show(opened, host);
    }

    @Override
    protected void onDetachedFromWindow() {
        invalidateEditor();
        super.onDetachedFromWindow();
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
}
