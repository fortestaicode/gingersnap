package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textview.MaterialTextView;
import java.util.function.Consumer;
import java.util.Map;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** A full-height workspace for reading a captured HTTP exchange. */
final class ExchangeDetailsDialog extends AppCompatDialog {
    private final Context context;
    private final HttpMessageView message, reply;
    private final MessagePaneLayout panels;
    private final View toolbar;
    private boolean activeReply;
    private Runnable onClosed = () -> {};
    private boolean originalRequest, originalResponse;
    private Exchange exchange;

    ExchangeDetailsDialog(
            AppCompatActivity activity,
            Exchange item,
            Map<RequestSendMenu.Target, Consumer<Request>> destinations) {
        super(activity, R.style.Theme_Gingersnap_Fullscreen);
        context = getContext();
        context.getTheme().applyStyle(new AppSettings(context).uiFont().overlay, true);
        exchange = item;
        var handlers = Map.copyOf(destinations);
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setId(R.id.exchange_details);
        root.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        if (!item.error().isEmpty() && !ConnectionDiagnostics.detailsOnly(item)) {
            MaterialTextView diagnostic = text(item.error(), 12, false);
            diagnostic.setId(R.id.exchange_diagnostics);
            diagnostic.setMaxLines(2);
            diagnostic.setEllipsize(TextUtils.TruncateAt.END);
            diagnostic.setPadding(dp(16), dp(10), dp(16), dp(10));
            diagnostic.setMinHeight(dp(48));
            diagnostic.setTextColor(
                    color(com.google.android.material.R.attr.colorOnErrorContainer));
            diagnostic.setBackgroundColor(
                    color(com.google.android.material.R.attr.colorErrorContainer));
            diagnostic.setContentDescription(
                    context.getString(R.string.ui_connection_details) + ": " + item.error());
            diagnostic.setOnClickListener(v -> showConnectionDetails());
            root.addView(diagnostic);
        }
        message = new HttpMessageView(context, R.id.exchange_raw);
        reply = new HttpMessageView(context, R.id.exchange_response);
        View displayOptions = message.takeDisplayOptions(),
                responseOptions = reply.takeDisplayOptions();
        message.request(item.request());
        if (item.response() != null) reply.response(item.response());
        else
            reply.text(
                    item.error().isEmpty()
                            ? context.getString(
                                    R.string
                                            .ui_the_response_is_not_available_yet_reopen_this_detail_after_the_re)
                            : context.getString(R.string.ui_no_http_response)
                                    + "\n\n"
                                    + item.error());
        panels =
                new MessagePaneLayout(
                        context,
                        message,
                        reply,
                        displayOptions,
                        responseOptions,
                        new LinearLayout(context),
                        R.id.exchange_tabs,
                        R.id.exchange_request_pane,
                        R.id.exchange_response_pane);
        panels.onScrollToTop(message::scrollToTop, reply::scrollToTop);
        panels.onActivePaneChanged(value -> activeReply = value);
        panels.setId(R.id.exchange_controls);
        panels.optionsVisible(false);
        toolbar = panels.readingBar();
        toolbar.setId(R.id.exchange_toolbar);
        updateVersions();
        var back =
                new com.google.android.material.button.MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        back.setIconResource(R.drawable.ic_back);
        back.setIconGravity(
                com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START);
        back.setIconPadding(0);
        back.setMinWidth(0);
        back.setMinimumWidth(0);
        back.setPadding(dp(12), 0, dp(12), 0);
        back.setInsetTop(0);
        back.setInsetBottom(0);
        back.setContentDescription(context.getString(R.string.ui_back));
        back.setOnClickListener(v -> dismiss());
        panels.leading(back);
        var send =
                EditorActions.primary(
                        context,
                        R.id.exchange_send_repeater,
                        R.string.request_target_repeater,
                        R.drawable.ic_send,
                        () -> {
                            dismiss();
                            handlers.get(RequestSendMenu.Target.REPEATER).accept(item.request());
                        });
        send.setEnabled(handlers.containsKey(RequestSendMenu.Target.REPEATER));
        send.setContentDescription(context.getString(R.string.ui_send_to_repeater));
        var options =
                EditorActions.options(
                        context, R.id.exchange_send_to, R.string.repeater_tab_options, () -> {});
        options.setOnClickListener(
                v -> {
                    var menu = EditorMenu.popup(options);
                    var current = activeReply ? reply : message;
                    EditorMenu.reading(
                            context,
                            menu,
                            current.mode(),
                            current::chooseMode,
                            () -> EditorMenu.afterPopup(root, () -> current.findBar().open()),
                            true);
                    if (activeReply
                            ? exchange.originalResponse() != null
                            : exchange.originalRequest() != null) {
                        boolean original = activeReply ? originalResponse : originalRequest;
                        menu.getMenu()
                                .add(
                                        0,
                                        View.generateViewId(),
                                        2,
                                        original
                                                ? (activeReply
                                                        ? "Show delivered response"
                                                        : "Show sent request")
                                                : (activeReply
                                                        ? "Show original response"
                                                        : "Show original request"))
                                .setOnMenuItemClickListener(
                                        entry -> {
                                            showOriginal(activeReply, !original);
                                            return true;
                                        });
                    }
                    if (!item.error().isEmpty())
                        menu.getMenu()
                                .add(
                                        0,
                                        R.id.exchange_connection_details,
                                        3,
                                        R.string.ui_connection_details)
                                .setOnMenuItemClickListener(
                                        entry -> {
                                            showConnectionDetails();
                                            return true;
                                        });
                    RequestSendMenu.add(
                            menu.getMenu(),
                            item.request(),
                            handlers,
                            this::dismiss,
                            RequestSendMenu.Target.REPEATER,
                            context);
                    menu.show();
                });
        var dock =
                new EditorActionDock(
                        context,
                        panels,
                        send,
                        options,
                        null,
                        () ->
                                Math.max(
                                        message.findBar().isShown()
                                                ? message.findBar().getHeight()
                                                : 0,
                                        reply.findBar().isShown()
                                                ? reply.findBar().getHeight()
                                                : 0),
                        extra -> {
                            message.editorBottomInset(extra);
                            reply.editorBottomInset(extra);
                        });
        dock.ids(R.id.exchange_editor_surface, R.id.exchange_floating_actions);
        root.addView(dock, new LinearLayout.LayoutParams(-1, 0, 1));
        message.findBar().onActiveChanged(dock::refresh);
        reply.findBar().onActiveChanged(dock::refresh);
        message.onInteraction(
                () -> {
                    activeReply = false;
                    panels.showResponse(false);
                });
        reply.onInteraction(
                () -> {
                    activeReply = true;
                    panels.showResponse(true);
                });
        panels.tabs.addOnTabSelectedListener(
                new com.google.android.material.tabs.TabLayout.OnTabSelectedListener() {
                    public void onTabSelected(com.google.android.material.tabs.TabLayout.Tab tab) {
                        activeReply = tab.getPosition() == 1;
                        dock.refresh();
                    }

                    public void onTabUnselected(
                            com.google.android.material.tabs.TabLayout.Tab tab) {}

                    public void onTabReselected(
                            com.google.android.material.tabs.TabLayout.Tab tab) {}
                });
        getOnBackPressedDispatcher()
                .addCallback(
                        this,
                        new androidx.activity.OnBackPressedCallback(true) {
                            public void handleOnBackPressed() {
                                dismiss();
                            }
                        });
        setContentView(root);
        WindowInsetsLayout.install(getWindow(), root);
        setOnDismissListener(
                d -> {
                    message.dispose();
                    reply.dispose();
                    onClosed.run();
                });
    }

    private void showConnectionDetails() {
        MaterialTextView full = text(ConnectionDiagnostics.text(exchange), 14, false);
        full.setId(R.id.exchange_connection_detail_text);
        full.setTextIsSelectable(true);
        full.setPadding(dp(24), dp(12), dp(24), dp(12));
        ScrollView scroll = new ScrollView(context);
        scroll.addView(full);
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.ui_connection_details)
                .setView(scroll)
                .setPositiveButton(R.string.ui_close, null)
                .show();
    }

    private void showOriginal(boolean response, boolean value) {
        panels.select(response);
        if (response) {
            originalResponse = value;
            reply.findBar().close();
            reply.response(value ? exchange.originalResponse() : exchange.response());
        } else {
            originalRequest = value;
            message.findBar().close();
            message.request(value ? exchange.originalRequest() : exchange.request());
        }
        updateVersions();
    }

    private void updateVersions() {
        panels.versions(
                false,
                exchange.originalRequest() != null && (!exchange.quietRequest() || originalRequest),
                originalRequest,
                value -> showOriginal(false, value));
        panels.versions(
                true,
                exchange.originalResponse() != null
                        && (!exchange.quietResponse() || originalResponse),
                originalResponse,
                value -> showOriginal(true, value));
    }

    void onClosed(Runnable listener) {
        onClosed = listener;
    }

    @Override
    public void show() {
        super.show();
        Window window = getWindow();
        if (window != null) {
            window.setLayout(-1, -1);
            window.setStatusBarColor(color(com.google.android.material.R.attr.colorSurface));
            window.setNavigationBarColor(color(com.google.android.material.R.attr.colorSurface));
            boolean dark =
                    (context.getResources().getConfiguration().uiMode
                                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            var bars =
                    androidx.core.view.WindowCompat.getInsetsController(
                            window, window.getDecorView());
            bars.setAppearanceLightStatusBars(!dark);
            bars.setAppearanceLightNavigationBars(!dark);
            window.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            color(com.google.android.material.R.attr.colorSurface)));
        }
    }

    private MaterialTextView text(String value, int size, boolean bold) {
        MaterialTextView view = new MaterialTextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        if (bold) view.setTypeface(view.getTypeface(), Typeface.BOLD);
        return view;
    }

    private int color(int attr) {
        android.util.TypedValue value = new android.util.TypedValue();
        context.getTheme().resolveAttribute(attr, value, true);
        return value.data;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
