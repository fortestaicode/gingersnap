package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import java.io.IOException;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Direct native editing for text; virtualized read-only binary and Hex views. */
@android.annotation.SuppressLint("ViewConstructor")
final class ToolMessageWorkspace extends LinearLayout {
    final HttpMessageView requestView, responseView;
    private final LinearLayout editor, controls, headerEditor;
    private final MessagePaneLayout panels;
    private final TextInputEditText raw;
    private final ChunkedMessageEditor chunked;
    private final TextView bodyNotice;
    private final com.google.android.material.textview.MaterialTextView responseDiagnostic;
    private final View requestOptions, responseOptions;

    interface RequestSource {
        Request get() throws Exception;
    }

    interface ResponseSource {
        Response get() throws Exception;
    }

    private ResponseSource interceptedResponse;
    private Consumer<Response> commitResponse;
    private boolean editResponse;
    private final RequestSource request;
    private final Consumer<Request> commit;
    private final Consumer<String> error;
    private final Runnable changed;
    private final TabLayout tabs;
    private boolean response, available = true, bodyEditable = true, rendering, virtualText;
    private HttpMessageDocument.Mode draftMode = HttpMessageDocument.Mode.PRETTY;
    private EditorActionDock floatingDock;
    private boolean floatingLayout, compactKeyboard;
    private int rawBottom, chunkBottom, dockInset;
    private com.google.android.material.button.MaterialButton contextPicker;
    private EmptyStateView idle;
    private RequestDestinationView destination;
    private Request capturedRequest;
    private Response capturedResponse;
    private String capturedDisplay = "";
    private boolean originalPreview;
    private boolean quietChanges;
    private Request ruleRequest;
    private Response ruleResponse;
    private String ruleDisplay = "";
    private HttpMessageDocument.Mode ruleDisplayMode;
    private com.google.android.material.button.MaterialButton versionPicker;
    private long restoreGeneration;
    private String identity;
    private MessageMatches findMatches;
    private int findAt = -1;

    ToolMessageWorkspace(
            Context context,
            LinearLayout editor,
            TextInputEditText raw,
            HttpMessageView responseView,
            RequestSource request,
            Consumer<Request> commit,
            Consumer<String> error,
            Runnable changed) {
        super(context);
        setOrientation(VERTICAL);
        this.editor = editor;
        this.raw = raw;
        this.responseView = responseView;
        this.request = request;
        this.commit = commit;
        this.error = error;
        this.changed = changed;
        requestView =
                new HttpMessageView(
                        context,
                        responseView == null ? R.id.intercept_request : R.id.repeater_request);
        controls = new EditorContextBar(context);
        controls.setId(R.id.editor_context_bar);
        requestOptions = requestView.takeDisplayOptions();
        controls.addView(requestOptions, new LayoutParams(-2, dp(48)));
        responseOptions = responseView == null ? null : responseView.takeDisplayOptions();
        if (responseOptions != null)
            controls.addView(responseOptions, new LayoutParams(-2, dp(48)));
        addView(controls, new LayoutParams(-1, dp(48)));
        responseDiagnostic = new com.google.android.material.textview.MaterialTextView(context);
        responseDiagnostic.setId(R.id.tool_response_diagnostics);
        responseDiagnostic.setTextSize(12);
        responseDiagnostic.setMaxLines(2);
        responseDiagnostic.setEllipsize(android.text.TextUtils.TruncateAt.END);
        responseDiagnostic.setPadding(dp(16), dp(10), dp(16), dp(10));
        responseDiagnostic.setTextColor(
                com.google.android.material.color.MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnErrorContainer));
        responseDiagnostic.setBackgroundColor(
                com.google.android.material.color.MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorErrorContainer));
        responseDiagnostic.setVisibility(GONE);
        addView(responseDiagnostic, new LayoutParams(-1, -2));
        responseDiagnostic.setOnClickListener(
                v -> {
                    var text = new com.google.android.material.textview.MaterialTextView(context);
                    text.setText(responseDiagnostic.getText());
                    text.setTextSize(14);
                    text.setTextIsSelectable(true);
                    text.setPadding(dp(24), dp(12), dp(24), dp(12));
                    var scroll = new ScrollView(context);
                    scroll.addView(text);
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.ui_connection_details)
                            .setView(scroll)
                            .setPositiveButton(R.string.ui_close, null)
                            .show();
                });
        requestView.onModeChanged(() -> changeMode(requestView.mode()));
        var filters = java.util.Arrays.copyOf(raw.getFilters(), raw.getFilters().length + 1);
        filters[filters.length - 1] =
                (source, start, end, dest, dstart, dend) -> {
                    if (programmatic()) return null;
                    if (bodyEditable) {
                        if (dest.length() - dend + dstart + end - start
                                > ChunkedMessageEditor.THRESHOLD) {
                            deferLargeEdit(
                                    dest.toString(),
                                    dstart,
                                    dend,
                                    source.subSequence(start, end).toString());
                            return dest.subSequence(dstart, dend);
                        }
                        return null;
                    }
                    String next =
                            dest.subSequence(0, dstart).toString()
                                    + source.subSequence(start, end)
                                    + dest.subSequence(dend, dest.length());
                    try {
                        if (RequestDraft.bodyStart(next) < next.length())
                            return dest.subSequence(dstart, dend);
                    } catch (IOException ignored) {
                    }
                    return null;
                };
        raw.setFilters(filters);
        headerEditor = new LinearLayout(context);
        headerEditor.setOrientation(VERTICAL);
        headerEditor.addView(raw, new LayoutParams(-1, 0, 1));
        editor.addView(headerEditor, 0, new LayoutParams(-1, 0, 1));
        bodyNotice = new com.google.android.material.textview.MaterialTextView(context);
        bodyNotice.setId(R.id.message_body_notice);
        bodyNotice.setTextSize(12);
        bodyNotice.setPadding(dp(12), 0, dp(12), dp(8));
        headerEditor.addView(bodyNotice, new LayoutParams(-1, -2));
        raw.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    public void afterTextChanged(android.text.Editable text) {
                        requestView.headerChanged();
                        if (responseView == null) post(ToolMessageWorkspace.this::updateVersions);
                    }
                });
        chunked = new ChunkedMessageEditor(context, raw);
        chunked.setId(
                responseView == null ? R.id.intercept_editable_list : R.id.repeater_editable_list);
        editor.addView(chunked, new LayoutParams(-1, 0, 1));
        editor.addView(requestView, new LayoutParams(-1, 0, 1));
        panels =
                new MessagePaneLayout(
                        context,
                        editor,
                        responseView,
                        requestOptions,
                        responseOptions,
                        controls,
                        R.id.repeater_tabs,
                        responseView == null ? View.NO_ID : R.id.tool_request_pane,
                        R.id.tool_response_pane);
        tabs = panels.tabs;
        panels.onActivePaneChanged(value -> response = value);
        if (responseView == null) panels.singleOptionsHost(controls);
        panels.onScrollToTop(
                this::scrollRequestToTop,
                () -> {
                    if (responseView != null) responseView.scrollToTop();
                });
        Runnable focusChanged =
                () -> {
                    if (panels.wide() && (raw.hasFocus() || chunked.editing())) {
                        response = false;
                        panels.showResponse(false);
                    }
                    changed.run();
                };
        raw.setOnFocusChangeListener((v, focus) -> focusChanged.run());
        chunked.onFocusChanged(focusChanged);
        if (tabs != null)
            tabs.addOnTabSelectedListener(
                    new TabLayout.OnTabSelectedListener() {
                        public void onTabSelected(TabLayout.Tab tab) {
                            response = tab.getPosition() == 1;
                            if (response) finishEditing();
                            show();
                            changed.run();
                        }

                        public void onTabUnselected(TabLayout.Tab tab) {}

                        public void onTabReselected(TabLayout.Tab tab) {}
                    });
        requestView
                .findBar()
                .target(
                        new MessageFindBar.Target() {
                            public CharSequence snapshot() {
                                if (originalPreview) return requestView.searchText();
                                if (requestView.mode() == HttpMessageDocument.Mode.HEX)
                                    return requestView.searchText();
                                String text = raw.getText().toString();
                                return bodyEditable
                                        ? text
                                        : MessageMatches.join(text, requestView.searchText());
                            }

                            public void highlight(MessageMatches matches, int current) {
                                findMatches = matches;
                                findAt = current;
                                boolean hex =
                                        originalPreview
                                                || requestView.mode()
                                                        == HttpMessageDocument.Mode.HEX;
                                MessageFindBar.highlight(
                                        raw, 0, hex || virtualText ? null : matches, current);
                                chunked.findHighlight(
                                        !hex && bodyEditable ? matches : null, current);
                                requestView.findHighlight(
                                        hex || !bodyEditable ? matches : null,
                                        current,
                                        hex ? 0 : raw.length());
                            }

                            public void reveal(int start, int length) {
                                if (originalPreview) {
                                    requestView.revealMatch(start);
                                    return;
                                }
                                if (requestView.mode() == HttpMessageDocument.Mode.HEX)
                                    requestView.revealMatch(start);
                                else if (bodyEditable) {
                                    if (virtualText) chunked.revealMatch(start);
                                    else MessageFindBar.scroll(raw, start);
                                } else if (start < raw.length())
                                    requestView.revealHeader(raw, start);
                                else requestView.revealMatch(start - raw.length());
                            }
                        });
        editor.addView(requestView.takeFindBar(), new LayoutParams(-1, -2));
        raw.setOnScrollChangeListener(
                (view, x, y, oldX, oldY) -> {
                    if (findMatches != null
                            && !virtualText
                            && requestView.mode() != HttpMessageDocument.Mode.HEX)
                        MessageFindBar.highlight(raw, 0, findMatches, findAt);
                });
        raw.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int before, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    public void afterTextChanged(android.text.Editable value) {
                        if (requestView.findBar().active()) requestView.findBar().changed();
                    }
                });
        addView(panels, new LayoutParams(-1, 0, 1));
        idle = new EmptyStateView(context);
        idle.show(R.string.editor_no_pending, R.string.editor_waiting, 0, null);
        idle.setVisibility(GONE);
        if (responseView == null) panels.empty(idle);
        show();
    }

    void floatingRepeater(
            com.google.android.material.button.MaterialButton send, View menu, Runnable choose) {
        floatingRepeater(send, menu, null, choose);
    }

    void floatingRepeater(
            com.google.android.material.button.MaterialButton send,
            View menu,
            View redirect,
            Runnable choose) {
        floatingActions(send, menu, redirect, choose);
        floatingDock.collapseAuxiliary();
    }

    void floatingActions(
            com.google.android.material.button.MaterialButton send,
            View menu,
            View auxiliary,
            Runnable choose) {
        floatingLayout = true;
        rawBottom = raw.getPaddingBottom();
        chunkBottom = chunked.getPaddingBottom();
        contextPicker =
                EditorContextBar.picker(
                        getContext(),
                        responseView == null
                                ? R.id.intercept_queue_picker
                                : R.id.repeater_session_picker,
                        choose);
        controls.addView(contextPicker, new LayoutParams(-2, dp(48)));
        if (responseView == null) panels.singleOptionsHost(null);
        panels.optionsVisible(false);
        removeView(panels);
        floatingDock =
                new EditorActionDock(
                        getContext(),
                        panels,
                        send,
                        menu,
                        auxiliary,
                        this::activeFindHeight,
                        this::applyEditorInset);
        if (responseView == null)
            floatingDock.ids(R.id.intercept_editor_surface, R.id.intercept_floating_actions);
        addView(floatingDock, new LayoutParams(-1, 0, 1));
        requestView.findBar().onActiveChanged(floatingDock::refresh);
        if (responseView != null) responseView.findBar().onActiveChanged(floatingDock::refresh);
        raw.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (b - t != ob - ot && requestView.findBar().active())
                        raw.post(requestView.findBar()::revealCurrent);
                });
        requestView.onInteraction(
                () -> {
                    if (panels.wide()) {
                        response = false;
                        panels.showResponse(false);
                    }
                    floatingDock.refresh();
                });
        if (responseView != null)
            responseView.onInteraction(
                    () -> {
                        if (panels.wide()) {
                            response = true;
                            panels.showResponse(true);
                        }
                        floatingDock.refresh();
                    });
        raw.setOnTouchListener(
                (v, event) -> {
                    if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                            && panels.wide()) {
                        response = false;
                        panels.showResponse(false);
                    }
                    return false;
                });
        chunked.addOnItemTouchListener(
                new androidx.recyclerview.widget.RecyclerView.SimpleOnItemTouchListener() {
                    public boolean onInterceptTouchEvent(
                            androidx.recyclerview.widget.RecyclerView view,
                            android.view.MotionEvent event) {
                        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                                && panels.wide()) {
                            response = false;
                            panels.showResponse(false);
                        }
                        return false;
                    }
                });
        controls.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    int max = Math.max(dp(80), Math.min(dp(150), (r - l) / 3));
                    if (contextPicker.getMaxWidth() != max) contextPicker.setMaxWidth(max);
                });
        floatingDock.refresh();
    }

    void originals(
            Request request,
            Response reply,
            Request baselineRequest,
            Response baselineResponse,
            boolean quiet) {
        quietChanges = quiet;
        if (ruleRequest != baselineRequest
                || ruleResponse != baselineResponse
                || ruleDisplayMode != draftMode) {
            ruleRequest = baselineRequest;
            ruleResponse = baselineResponse;
            refreshRuleDisplay();
        }
        originals(request, reply);
    }

    void addVersionMenu(android.view.Menu menu) {
        if (!versionModified()) return;
        menu.add(
                        0,
                        View.generateViewId(),
                        2,
                        originalPreview
                                ? (editResponse ? "Show delivered response" : "Show sent request")
                                : (editResponse
                                        ? "Show original response"
                                        : "Show original request"))
                .setOnMenuItemClickListener(
                        item -> {
                            previewOriginal(!originalPreview);
                            return true;
                        });
    }

    private void refreshRuleDisplay() {
        ruleDisplayMode = draftMode;
        ruleDisplay =
                ruleResponse != null
                        ? ResponseDraft.display(ruleResponse, draftMode)
                        : ruleRequest != null ? RequestDraft.display(ruleRequest, draftMode) : "";
    }

    private boolean versionModified() {
        return available
                && (capturedRequest != null || capturedResponse != null)
                && (!raw.getText().toString().equals(capturedDisplay)
                        || endpointChanged(capturedRequest));
    }

    private boolean endpointChanged(Request baseline) {
        if (editResponse || baseline == null || destination == null) return false;
        try {
            var current = HttpCodec.uri(destination.getText());
            return !current.getScheme().equals(baseline.uri().getScheme())
                    || !RequestEndpoint.authority(current)
                            .equals(RequestEndpoint.authority(baseline.uri()));
        } catch (IOException ignored) {
            return true;
        }
    }

    void originals(Request request, Response reply) {
        if (responseView != null) return;
        if (capturedRequest != request || capturedResponse != reply) {
            originalPreview = false;
            capturedRequest = request;
            capturedResponse = reply;
            capturedDisplay =
                    reply != null
                            ? ResponseDraft.display(reply, draftMode)
                            : request != null ? RequestDraft.display(request, draftMode) : "";
        }
        updateVersions();
    }

    private void updateVersions() {
        if (responseView != null || panels == null) return;
        boolean modified = versionModified();
        if (ruleDisplayMode != draftMode) refreshRuleDisplay();
        String baseline =
                ruleRequest != null || ruleResponse != null ? ruleDisplay : capturedDisplay;
        boolean manual = !raw.getText().toString().equals(baseline) || endpointChanged(ruleRequest);
        if (versionPicker == null) {
            versionPicker =
                    EditorContextBar.picker(
                            getContext(),
                            R.id.intercept_version_picker,
                            () ->
                                    MessageVersionPicker.show(
                                            versionPicker,
                                            editResponse,
                                            originalPreview,
                                            this::previewOriginal));
            versionPicker.setMaxWidth(Integer.MAX_VALUE);
            versionPicker.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            versionPicker.setIconGravity(
                    com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_END);
        }
        versionPicker.setText(
                MessageVersionPicker.label(getContext(), editResponse, originalPreview));
        panels.singleVersions(
                versionPicker, modified && (!quietChanges || manual || originalPreview));
        if (!modified && originalPreview) previewOriginal(false);
    }

    private void previewOriginal(boolean original) {
        finishEditing();
        requestView.findBar().close();
        originalPreview = original;
        if (original) {
            requestView.editableHeader(null, null);
            if (capturedResponse != null) requestView.response(capturedResponse);
            else requestView.request(capturedRequest);
        } else {
            try {
                if (editResponse) {
                    Response value = interceptedResponse.get();
                    if (bodyEditable) requestView.response(value);
                    else requestView.responseBody(value);
                } else {
                    Request value = request.get();
                    if (bodyEditable) requestView.request(value);
                    else requestView.requestBody(value);
                }
            } catch (Exception failure) {
                error.accept(failure.getMessage());
            }
            requestView.restoreMode(draftMode, null);
        }
        show();
        updateVersions();
    }

    void compactKeyboard(boolean compact) {
        compactKeyboard = compact;
        updateContextVisibility();
    }

    private void updateContextVisibility() {
        if (floatingLayout)
            controls.setVisibility(
                    compactKeyboard || responseView == null && !available ? GONE : VISIBLE);
    }

    private int activeFindHeight() {
        int height = 0;
        if (requestView.findBar().isShown()) height = requestView.findBar().getHeight();
        if (responseView != null && responseView.findBar().isShown())
            height = Math.max(height, responseView.findBar().getHeight());
        return height;
    }

    private void applyEditorInset(int extra) {
        dockInset = extra;
        int bottom =
                rawBottom
                        + (bodyEditable
                                        && !virtualText
                                        && requestView.mode() != HttpMessageDocument.Mode.HEX
                                ? extra
                                : 0);
        if (raw instanceof NumberedMessageEditText numbered)
            numbered.editorBottomPadding(rawBottom, bottom - rawBottom);
        else if (raw.getPaddingBottom() != bottom)
            raw.setPadding(
                    raw.getPaddingLeft(), raw.getPaddingTop(), raw.getPaddingRight(), bottom);
        if (chunked.getPaddingBottom() != chunkBottom + extra)
            chunked.setPadding(
                    chunked.getPaddingLeft(),
                    chunked.getPaddingTop(),
                    chunked.getPaddingRight(),
                    chunkBottom + extra);
        requestView.editorBottomInset(extra);
        if (responseView != null) responseView.editorBottomInset(extra);
    }

    private android.view.ViewTreeObserver.OnWindowFocusChangeListener pendingFind;

    void findCurrent() {
        if (!hasWindowFocus()) {
            if (pendingFind == null) {
                pendingFind =
                        focused -> {
                            if (focused) {
                                getViewTreeObserver()
                                        .removeOnWindowFocusChangeListener(pendingFind);
                                pendingFind = null;
                                if (isShown()) findCurrent();
                            }
                        };
                getViewTreeObserver().addOnWindowFocusChangeListener(pendingFind);
            }
            return;
        }
        (response && responseView != null ? responseView : requestView).findBar().open();
    }

    HttpMessageDocument.Mode currentMode() {
        return (response && responseView != null ? responseView : requestView).mode();
    }

    void currentMode(HttpMessageDocument.Mode mode) {
        (response && responseView != null ? responseView : requestView).chooseMode(mode);
    }

    void contextLabel(String label, String description) {
        if (contextPicker == null) return;
        contextPicker.setText(label);
        contextPicker.setContentDescription(description);
        contextPicker.setTooltipText(description);
    }

    void setDraft(String text) {
        restoreGeneration++;
        boolean previous = rendering;
        rendering = true;
        raw.setHorizontallyScrolling(
                !new EditorPreferences(getContext()).wrap()
                        || text.length() > ChunkedMessageEditor.THRESHOLD);
        try {
            raw.setText(text);
        } finally {
            rendering = previous;
        }
    }

    private boolean programmatic() {
        return rendering || chunked != null && chunked.writingSource();
    }

    private void deferLargeEdit(String baseline, int start, int end, String insert) {
        String key = identity;
        post(
                () -> {
                    if (!java.util.Objects.equals(identity, key)
                            || !raw.getText().toString().equals(baseline)) return;
                    setDraft(baseline.substring(0, start) + insert + baseline.substring(end));
                    show();
                    chunked.focusAt(start + insert.length());
                });
    }

    void responseEditing(ResponseSource source, Consumer<Response> commit) {
        interceptedResponse = source;
        commitResponse = commit;
    }

    void responseStage(boolean value) {
        editResponse = value;
    }

    Response resolveResponse(Response original, String text, boolean head) throws IOException {
        return ResponseDraft.resolve(
                original,
                text,
                draftMode == HttpMessageDocument.Mode.HEX
                        ? HttpMessageDocument.Mode.RAW
                        : draftMode,
                head);
    }

    void responseDiagnostic(String text) {
        responseDiagnostic.setText(text);
        responseDiagnostic.setVisibility(text.isEmpty() ? GONE : VISIBLE);
    }

    void leadingActions(View... actions) {
        for (int i = 0; i < actions.length; i++)
            controls.addView(actions[i], i, new LayoutParams(dp(48), dp(48)));
    }

    void destination(RequestDestinationView destination) {
        this.destination = destination;
        if (responseView == null) destination.onChanged(() -> post(this::updateVersions));
        controls.addView(destination, new LayoutParams(0, dp(48), 1));
    }

    record ViewState(
            boolean editing,
            boolean response,
            HttpMessageDocument.Mode requestMode,
            HttpMessageDocument.Mode responseMode,
            HttpMessageView.Scroll requestScroll,
            HttpMessageView.Scroll responseScroll,
            int selection,
            int selectionEnd,
            int editorScroll) {}

    ViewState state() {
        return new ViewState(
                editing(),
                response,
                requestView.mode(),
                responseView == null ? HttpMessageDocument.Mode.PRETTY : responseView.mode(),
                largeText() ? chunked.scrollState() : requestView.scrollState(),
                responseView == null ? null : responseView.scrollState(),
                largeText() ? chunked.selection() : raw.getSelectionStart(),
                largeText() ? chunked.selectionEnd() : raw.getSelectionEnd(),
                raw.getScrollY());
    }

    boolean responseSelected() {
        return response;
    }

    HttpMessageDocument.Mode draftMode() {
        return draftMode;
    }

    void useDraftMode(HttpMessageDocument.Mode mode) {
        draftMode = mode;
    }

    Request resolve(Request original, String url, String text) throws IOException {
        return RequestDraft.resolve(
                original,
                url,
                text,
                draftMode == HttpMessageDocument.Mode.HEX
                        ? HttpMessageDocument.Mode.RAW
                        : draftMode);
    }

    void restoreState(ViewState state) {
        if (state != null) {
            if (state.requestMode() == HttpMessageDocument.Mode.HEX)
                changeMode(HttpMessageDocument.Mode.HEX);
            requestView.restoreMode(state.requestMode(), state.requestScroll());
            if (largeText())
                chunked.restore(state.requestScroll(), state.selection(), state.selectionEnd());
            if (responseView != null)
                responseView.restoreMode(state.responseMode(), state.responseScroll());
            raw.setSelection(
                    Math.max(0, Math.min(raw.length(), state.selection())),
                    Math.max(0, Math.min(raw.length(), state.selectionEnd())));
            long ticket = ++restoreGeneration;
            String key = identity;
            raw.post(
                    () -> {
                        if (ticket == restoreGeneration && java.util.Objects.equals(key, identity))
                            raw.scrollTo(0, state.editorScroll());
                    });
            if (state.response()) selectResponse();
            else selectRequest();
        } else {
            if (responseView != null)
                responseView.restoreMode(HttpMessageDocument.Mode.PRETTY, null);
            show();
        }
    }

    private void changeMode(HttpMessageDocument.Mode mode) {
        if (rendering || originalPreview) return;
        try {
            if (editResponse) {
                Response value = interceptedResponse.get();
                if (value == null) return;
                commitResponse.accept(value);
                finishEditing();
                if (mode != HttpMessageDocument.Mode.HEX) draftMode = mode;
                renderEditor(value, mode);
            } else {
                Request value = request.get();
                if (value == null) return;
                commit.accept(value);
                finishEditing();
                if (mode != HttpMessageDocument.Mode.HEX) draftMode = mode;
                renderEditor(value, mode);
            }
        } catch (Exception e) {
            requestView.restoreMode(draftMode, null);
            error.accept(e.getMessage());
            show();
        }
    }

    private void inspectBody(Response response) {
        RequestDraft.BodyAccess access = ResponseDraft.bodyAccess(response);
        bodyEditable = access.editable();
        bodyNotice.setText(bodyRestrictionMessage(getContext(), access));
    }

    private void inspectBody(MessageBody body, java.util.List<Header> headers) {
        RequestDraft.BodyAccess access = RequestDraft.bodyAccess(body, headers);
        bodyEditable = access.editable();
        bodyNotice.setText(bodyRestrictionMessage(getContext(), access));
    }

    static String bodyRestrictionMessage(Context context, RequestDraft.BodyAccess access) {
        int message =
                switch (access.restriction()) {
                    case NONE -> 0;
                    case TOO_LARGE -> R.string.message_body_limit;
                    case NON_TEXT -> R.string.message_body_non_text;
                    case UNSUPPORTED_ENCODING -> R.string.message_body_unsupported_encoding;
                    case DECODING_FAILED -> R.string.message_body_decoding_failed;
                };
        return message == 0 ? "" : context.getString(message, access.detail());
    }

    private void renderEditor(Request value, HttpMessageDocument.Mode mode) {
        rendering = true;
        inspectBody(value.content(), value.headers());
        if (mode != HttpMessageDocument.Mode.HEX) setDraft(RequestDraft.display(value, mode));
        if (mode == HttpMessageDocument.Mode.HEX || bodyEditable) requestView.request(value);
        else requestView.requestBody(value);
        requestView.restoreMode(mode, null);
        rendering = false;
        refreshCapturedDisplay();
        show();
    }

    private void renderEditor(Response value, HttpMessageDocument.Mode mode) {
        rendering = true;
        inspectBody(value);
        if (mode != HttpMessageDocument.Mode.HEX) setDraft(ResponseDraft.display(value, mode));
        if (mode == HttpMessageDocument.Mode.HEX || bodyEditable) requestView.response(value);
        else requestView.responseBody(value);
        requestView.restoreMode(mode, null);
        rendering = false;
        refreshCapturedDisplay();
        show();
    }

    private void refreshCapturedDisplay() {
        if (capturedResponse != null)
            capturedDisplay = ResponseDraft.display(capturedResponse, draftMode);
        else if (capturedRequest != null)
            capturedDisplay = RequestDraft.display(capturedRequest, draftMode);
        updateVersions();
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    boolean editing() {
        return (panels.wide() || !response)
                && (raw.isShown() && raw.hasFocus() || chunked.editing());
    }

    boolean finishEditing() {
        raw.clearFocus();
        chunked.clearFocus();
        ((InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(getWindowToken(), 0);
        changed.run();
        return true;
    }

    void refreshRequest() {
        identity = null;
        refresh("");
    }

    void refresh(String key) {
        if (java.util.Objects.equals(identity, key)) return;
        requestView.findBar().close();
        identity = key;
        raw.clearFocus();
        chunked.clearFocus();
        try {
            if (editResponse) {
                Response value = interceptedResponse.get();
                available = value != null;
                if (value != null) {
                    commitResponse.accept(value);
                    inspectBody(value);
                    if (bodyEditable) {
                        requestView.response(value);
                        requestView.restoreMode(draftMode, null);
                    } else renderEditor(value, draftMode);
                } else requestView.text("");
            } else {
                Request value = request.get();
                available = value != null;
                if (value != null) {
                    commit.accept(value);
                    inspectBody(value.content(), value.headers());
                    if (bodyEditable) {
                        requestView.request(value);
                        requestView.restoreMode(draftMode, null);
                    } else renderEditor(value, draftMode);
                } else requestView.text("");
            }
        } catch (Exception e) {
            available = true;
            bodyEditable = true;
            requestView.restoreMode(draftMode, null);
        }
        show();
        changed.run();
    }

    void selectRequest() {
        panels.select(false);
        response = false;
        show();
    }

    void selectResponse() {
        if (tabs != null) {
            panels.select(true);
            response = true;
            show();
        }
    }

    private void show() {
        boolean hex = requestView.mode() == HttpMessageDocument.Mode.HEX;
        panels.showResponse(response);
        panels.requestAvailable(available);
        boolean large =
                available && bodyEditable && !hex && raw.length() > ChunkedMessageEditor.THRESHOLD;
        virtualText = large;
        raw.setHorizontallyScrolling(large || !new EditorPreferences(getContext()).wrap());
        raw.setVisibility(available && !hex && !large ? VISIBLE : GONE);
        raw.setEnabled(available);
        chunked.setVisibility(large ? VISIBLE : GONE);
        if (raw instanceof NumberedMessageEditText numbered)
            numbered.omitLastEmptyNumber(!bodyEditable);
        boolean inline = available && !hex && !bodyEditable && !originalPreview;
        raw.setMaxLines(Integer.MAX_VALUE);
        raw.setLayoutParams(
                new LayoutParams(-1, inline ? LayoutParams.WRAP_CONTENT : 0, inline ? 0 : 1));
        if (inline) {
            requestView.editableHeader(
                    headerEditor,
                    () -> {
                        int lines = 1;
                        CharSequence text = raw.getText();
                        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') lines++;
                        return lines;
                    });
        } else {
            requestView.editableHeader(null, null);
            if (headerEditor.getParent() != editor) {
                if (headerEditor.getParent() instanceof ViewGroup parent)
                    parent.removeView(headerEditor);
                editor.addView(headerEditor, 0, new LayoutParams(-1, 0, 1));
            }
        }
        headerEditor.setVisibility(available && !hex && !large ? VISIBLE : GONE);
        if (originalPreview) {
            raw.setVisibility(GONE);
            chunked.setVisibility(GONE);
            headerEditor.setVisibility(GONE);
        }
        requestView.setVisibility(
                originalPreview || !available || hex || !bodyEditable ? VISIBLE : GONE);
        bodyNotice.setVisibility(available && !hex && !bodyEditable ? VISIBLE : GONE);
        if (floatingDock != null) {
            if (responseView == null) floatingDock.primaryAvailable(available);
            updateContextVisibility();
            applyEditorInset(dockInset);
            floatingDock.refresh();
        }
    }

    private boolean largeText() {
        return virtualText;
    }

    private void scrollRequestToTop() {
        restoreGeneration++;
        raw.scrollTo(0, 0);
        chunked.scrollToTop();
        requestView.scrollToTop();
    }

    void scrollToTop() {
        if (panels.wide() || !response) scrollRequestToTop();
        if (responseView != null && (panels.wide() || response)) responseView.scrollToTop();
    }

    void dispose() {
        restoreGeneration++;
        if (pendingFind != null && getViewTreeObserver().isAlive())
            getViewTreeObserver().removeOnWindowFocusChangeListener(pendingFind);
        pendingFind = null;
        chunked.dispose();
        requestView.dispose();
        if (responseView != null) responseView.dispose();
    }
}
