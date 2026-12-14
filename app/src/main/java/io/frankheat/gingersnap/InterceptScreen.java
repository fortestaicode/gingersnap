package io.frankheat.gingersnap;

import android.content.Context;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

/** Intercept UI coordinator. Session owns traffic and typed drafts; the shared workspace owns editing. */
final class InterceptScreen {
    interface Actions {
        void error(String value);

        void editingChanged();

        void stateChanged();

        void resetChrome();

        void scope();

        Map<RequestSendMenu.Target, Consumer<Request>> destinations();
    }

    private final Context context;
    private final Session session;
    private final AppSettings preferences;
    private final Actions actions;
    private final ScreenWidgets widgets;
    private final InterceptDraftState drafts;
    final LinearLayout view;
    private ToolMessageWorkspace workspace;
    private TextInputEditText raw;
    private RequestDestinationView destination;
    private MaterialSwitch enabledSwitch;
    private LinearLayout headingPanel;
    private MaterialButton forward, drop;
    private InterceptionControls settingsDialog;
    private String settingsOwner = "";
    private final Set<androidx.appcompat.widget.PopupMenu> menus = new HashSet<>();
    private String owner,
            selectedPending = "",
            shownPending = "",
            restoredOwner = "",
            restoredKey = "";
    private Request requestOriginal;
    private Response responseOriginal;
    private boolean syncing, disposed;

    InterceptScreen(Context context, Session session, AppSettings preferences, Actions actions) {
        this.context = context;
        this.session = session;
        this.preferences = preferences;
        this.actions = actions;
        this.widgets = new ScreenWidgets(context);
        drafts = session.interceptDraftState;
        owner = session.projectId();
        view = build();
    }

    private String getString(int id, Object... args) {
        return context.getString(id, args);
    }

    private void message(String value) {
        actions.error(value);
    }

    private Request editedRequest() throws IOException {
        return workspace.resolve(requestOriginal, destination.getText(), raw.getText().toString());
    }

    boolean editing() {
        return workspace.editing();
    }

    void finishEditing() {
        workspace.finishEditing();
    }

    void scrollToTop() {
        workspace.scrollToTop();
    }

    View scrollTarget() {
        return workspace;
    }

    void compactKeyboard(boolean compact) {
        workspace.compactKeyboard(compact);
        headingPanel.setVisibility(compact ? View.GONE : View.VISIBLE);
    }

    void toggleInterception() {
        if (!disposed) enabledSwitch.toggle();
    }

    void refresh() {
        if (disposed) return;
        syncing = true;
        enabledSwitch.setChecked(session.engine != null && session.engine.intercepting());
        syncing = false;
        render(session.engine == null ? List.of() : session.engine.pending());
    }

    void restoreState(Bundle state) {
        if (state == null) return;
        restoredKey = state.getString("selected_pending", "");
        restoredOwner = state.getString("selected_pending_owner", session.projectId());
        selectedPending = owner.equals(restoredOwner) ? restoredKey : "";
    }

    void saveState(Bundle state) {
        captureDraft();
        if (settingsDialog != null) settingsDialog.saveUi(state);
        state.putString("selected_pending", selectedPending);
        state.putString("selected_pending_owner", owner);
    }

    void projectChanged() {
        closeWindows(false);
        owner = session.projectId();
        selectedPending = owner.equals(restoredOwner) ? restoredKey : "";
        restoredKey = "";
        restoredOwner = "";
        shownPending = "";
        requestOriginal = null;
        responseOriginal = null;
        destination.setText("");
        workspace.setDraft("");
    }

    void dispose() {
        captureDraft();
        disposed = true;
        closeWindows(true);
        workspace.dispose();
    }

    private void closeWindows(boolean all) {
        // A delayed workspace bind must not dismiss controls opened for the current project.
        if (all || !settingsOwner.equals(session.projectId())) {
            if (settingsDialog != null) settingsDialog.dismiss();
            settingsDialog = null;
            settingsOwner = "";
        }
        for (var menu : List.copyOf(menus)) menu.dismiss();
        menus.clear();
    }

    private void showMenu(androidx.appcompat.widget.PopupMenu menu) {
        menus.add(menu);
        menu.setOnDismissListener(menus::remove);
        menu.show();
    }

    private LinearLayout build() {
        LinearLayout page = widgets.column(0);
        LinearLayout contents = widgets.column(8);
        headingPanel = contents;
        int inset = context.getResources().getDimensionPixelSize(R.dimen.tool_content_inset);
        contents.setPadding(inset, contents.getPaddingTop(), inset, contents.getPaddingBottom());
        contents.setId(R.id.intercept_heading);
        LinearLayout heading = widgets.row();
        heading.addView(
                widgets.text(getString(R.string.ui_interception), 16, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton criteria =
                widgets.iconButton(
                        getString(R.string.intercept_settings),
                        R.drawable.ic_filter,
                        this::showSettings);
        criteria.setId(R.id.intercept_settings);
        heading.addView(criteria, new LinearLayout.LayoutParams(widgets.dp(48), widgets.dp(48)));
        enabledSwitch = new MaterialSwitch(context);
        enabledSwitch.setId(R.id.intercept_switch);
        enabledSwitch.setContentDescription(getString(R.string.ui_enable_interception));
        heading.addView(enabledSwitch);
        contents.addView(heading);
        enabledSwitch.setOnCheckedChangeListener(
                (v, enabled) -> {
                    if (syncing) return;
                    if (enabled
                            && (session.engine == null
                                    || !session.proxyEnabled()
                                    || !session.engine.running())) {
                        syncing = true;
                        enabledSwitch.setChecked(false);
                        syncing = false;
                        message(
                                getString(
                                        session.proxyEnabled()
                                                ? R.string.ui_start_the_proxy_first
                                                : R.string.intercept_proxy_off));
                        return;
                    }
                    if (session.engine != null) session.engine.setIntercept(enabled);
                    actions.stateChanged();
                });

        LinearLayout editor = widgets.column(0);
        destination = new RequestDestinationView(context);
        destination.setId(R.id.intercept_url);
        raw = widgets.messageEditor(R.id.intercept_raw, preferences);

        drop =
                EditorActions.secondary(
                        context,
                        R.id.drop,
                        R.string.ui_drop,
                        R.drawable.ic_close,
                        () -> decide(true));
        forward =
                EditorActions.primary(
                        context,
                        R.id.forward,
                        R.string.ui_forward,
                        R.drawable.ic_forward,
                        () -> decide(false));
        page.addView(contents, new LinearLayout.LayoutParams(-1, -2));
        workspace =
                new ToolMessageWorkspace(
                        context,
                        editor,
                        raw,
                        null,
                        () -> requestOriginal == null ? null : editedRequest(),
                        value -> requestOriginal = value,
                        this::message,
                        actions::editingChanged);
        workspace.responseEditing(
                () -> responseOriginal == null ? null : editedInterceptResponse(),
                value -> responseOriginal = value);
        workspace.destination(destination);
        View options =
                EditorActions.options(
                        context,
                        R.id.intercept_editor_options,
                        R.string.repeater_tab_options,
                        this::showEditorMenu);
        workspace.floatingActions(forward, options, drop, this::showQueue);
        page.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1));
        return page;
    }

    private void showSettings() {
        showSettings(null);
    }

    void showSettings(Bundle restored) {
        if (disposed || session.changingProject) return;
        if (settingsDialog != null && settingsDialog.showing()) return;
        InterceptPolicy policy =
                session.engine == null
                        ? preferences.interceptPolicy()
                        : session.engine.interceptionPolicy();
        String owner = session.projectId();
        settingsOwner = owner;
        settingsDialog =
                new InterceptionControls(
                        context,
                        owner,
                        policy,
                        restored,
                        actions::scope,
                        value -> session.saveInterceptionPolicy(owner, value));
        settingsDialog.show();
    }

    private Request currentRequest() throws IOException {
        return requestOriginal == null
                ? null
                : responseOriginal == null ? editedRequest() : requestOriginal;
    }

    private Response editedInterceptResponse() throws IOException {
        return workspace.resolveResponse(
                responseOriginal,
                raw.getText().toString(),
                requestOriginal != null && requestOriginal.method().equals("HEAD"));
    }

    private void showEditorMenu() {
        var anchor = view.findViewById(R.id.intercept_editor_options);
        var menu = EditorMenu.popup(anchor);
        String owner = session.projectId();
        EditorMenu.reading(
                context,
                menu,
                workspace.currentMode(),
                mode -> {
                    if (!disposed && owner.equals(session.projectId())) workspace.currentMode(mode);
                },
                () ->
                        workspace.post(
                                () -> {
                                    if (!disposed && owner.equals(session.projectId()))
                                        workspace.findCurrent();
                                }),
                requestOriginal != null);
        workspace.addVersionMenu(menu.getMenu());
        try {
            Request request = currentRequest();
            if (request != null)
                RequestSendMenu.add(
                        menu.getMenu(), request, actions.destinations(), () -> {}, null, context);
        } catch (IOException e) {
            message(e.getMessage());
        }
        showMenu(menu);
    }

    private void showQueue() {
        if (session.engine == null || session.engine.pending().isEmpty()) return;
        View anchor = view.findViewById(R.id.intercept_queue_picker);
        String owner = session.projectId();
        var menu = new androidx.appcompat.widget.PopupMenu(context, anchor);
        int index = 0;
        for (Pending item : session.engine.pending()) {
            String label =
                    item.number()
                            + " · "
                            + getString(
                                    item.responseStage()
                                            ? R.string.ui_response
                                            : R.string.ui_request)
                            + " · "
                            + item.exchange().request().uri().getHost();
            menu.getMenu()
                    .add(0, View.generateViewId(), index++, label)
                    .setCheckable(true)
                    .setChecked(item.key().equals(selectedPending))
                    .setOnMenuItemClickListener(
                            clicked -> {
                                if (!disposed
                                        && owner.equals(session.projectId())
                                        && session.engine != null) {
                                    selectedPending = item.key();
                                    render(session.engine.pending());
                                }
                                return true;
                            });
        }
        menu.getMenu().setGroupCheckable(0, true, true);
        showMenu(menu);
    }

    private void decide(boolean discard) {
        if (disposed
                || session.changingProject
                || !owner.equals(session.projectId())
                || session.engine == null
                || requestOriginal == null) return;
        try {
            boolean applied =
                    responseOriginal == null
                            ? session.engine.decide(
                                    selectedPending, discard ? null : editedRequest())
                            : session.engine.decideResponse(
                                    selectedPending, discard ? null : editedInterceptResponse());
            if (!applied) message(getString(R.string.intercept_no_longer_pending));
            render(session.engine.pending());
        } catch (Exception e) {
            message(e.getMessage());
        }
    }

    private void updateContext() {
        List<Pending> waiting = session.engine == null ? List.of() : session.engine.pending();
        Pending current =
                waiting.stream()
                        .filter(p -> p.key().equals(selectedPending))
                        .findFirst()
                        .orElse(null);
        String label =
                current == null
                        ? getString(R.string.ui_interception)
                        : getString(
                                        current.responseStage()
                                                ? R.string.ui_response
                                                : R.string.ui_request)
                                + " "
                                + current.number();
        String description =
                current == null
                        ? getString(R.string.editor_queue)
                        : getString(
                                R.string.editor_queue_current,
                                getString(
                                        current.responseStage()
                                                ? R.string.ui_response
                                                : R.string.ui_request),
                                current.number(),
                                waiting.size());
        workspace.contextLabel(label, description);
    }

    private void captureCurrent() {
        if (shownPending.isEmpty() || requestOriginal == null || !owner.equals(session.projectId()))
            return;
        drafts.put(
                owner,
                shownPending,
                new InterceptDraftState.Draft(
                        requestOriginal,
                        responseOriginal,
                        destination.getText(),
                        raw.getText().toString(),
                        workspace.draftMode()));
    }

    void captureDraft() {
        if (!disposed) captureCurrent();
    }

    private void render(List<Pending> pending) {
        if (disposed) return;
        if (!owner.equals(session.projectId())) projectChanged();
        pending =
                pending.stream()
                        .filter(
                                p ->
                                        !(p.responseStage() ? p.responseDecision() : p.decision())
                                                .isDone())
                        .toList();
        Pending selected =
                pending.stream()
                        .filter(p -> p.key().equals(selectedPending))
                        .findFirst()
                        .orElse(pending.isEmpty() ? null : pending.get(0));
        String nextId = selected == null ? "" : selected.key();
        if (!shownPending.isEmpty() && !shownPending.equals(nextId)) captureCurrent();
        Set<String> alive = new HashSet<>();
        for (Pending item : pending) alive.add(item.key());
        drafts.retain(owner, alive);
        destination.bind(nextId);
        selectedPending = nextId;
        if (selected == null) {
            if (!shownPending.isEmpty()) {
                destination.setText("");
                workspace.setDraft("");
            }
            shownPending = "";
            requestOriginal = null;
            responseOriginal = null;
            workspace.responseStage(false);
        } else if (!selected.key().equals(shownPending)) {
            InterceptDraftState.Draft draft = drafts.get(owner, selected.key());
            requestOriginal = draft == null ? selected.exchange().request() : draft.request();
            responseOriginal =
                    selected.responseStage()
                            ? (draft == null || draft.response() == null
                                    ? selected.exchange().response()
                                    : draft.response())
                            : null;
            workspace.responseStage(selected.responseStage());
            workspace.useDraftMode(draft == null ? HttpMessageDocument.Mode.PRETTY : draft.mode());
            destination.setText(
                    draft == null ? requestOriginal.uri().toString() : draft.destination());
            workspace.setDraft(
                    draft == null
                            ? (selected.responseStage()
                                    ? ResponseDraft.display(
                                            responseOriginal, HttpMessageDocument.Mode.PRETTY)
                                    : RequestDraft.display(
                                            requestOriginal, HttpMessageDocument.Mode.PRETTY))
                            : draft.text());
            shownPending = selected.key();
        }
        boolean moved = !Objects.equals(workspace.getTag(), shownPending);
        workspace.originals(
                selected == null
                        ? null
                        : selected.exchange().originalRequest() != null
                                ? selected.exchange().originalRequest()
                                : selected.exchange().request(),
                selected != null && selected.responseStage()
                        ? (selected.exchange().originalResponse() != null
                                ? selected.exchange().originalResponse()
                                : selected.exchange().response())
                        : null,
                selected == null ? null : selected.exchange().request(),
                selected != null && selected.responseStage()
                        ? selected.exchange().response()
                        : null,
                selected != null
                        && (selected.responseStage()
                                ? selected.exchange().quietResponse()
                                : selected.exchange().quietRequest()));
        workspace.refresh(shownPending);
        // Keep the action dock stationary while advancing through the queue.
        if (moved && selected == null) actions.resetChrome();
        workspace.setTag(shownPending);
        boolean available = selected != null;
        destination.setVisibility(available ? View.VISIBLE : View.GONE);
        destination.editingAllowed(responseOriginal == null);
        destination.setEnabled(available);
        raw.setEnabled(available);
        forward.setEnabled(available);
        drop.setEnabled(available);
        updateContext();
    }

    void saveDrafts() {
        if (disposed || session.engine == null || !owner.equals(session.projectId())) return;
        captureCurrent();
        for (Pending pending : session.engine.pending()) {
            Request original = pending.exchange().request();
            InterceptDraftState.Draft draft = drafts.get(owner, pending.key());
            if (draft == null) continue;
            try {
                if (pending.responseStage()) {
                    Response baseline =
                            draft.response() == null
                                    ? pending.exchange().response()
                                    : draft.response();
                    Response edited =
                            ResponseDraft.resolve(
                                    baseline,
                                    draft.text(),
                                    draft.mode(),
                                    original.method().equals("HEAD"));
                    if (edited != baseline)
                        session.exchange(
                                new Exchange(
                                        pending.exchange().id() + "-response-draft",
                                        System.currentTimeMillis(),
                                        "Intercept",
                                        original,
                                        edited,
                                        "Saved draft",
                                        0,
                                        ""));
                } else {
                    Request edited =
                            RequestDraft.resolve(
                                    draft.request(),
                                    draft.destination(),
                                    draft.text(),
                                    draft.mode());
                    if (edited != original)
                        session.exchange(
                                new Exchange(
                                        pending.key() + "-draft",
                                        System.currentTimeMillis(),
                                        "Intercept",
                                        edited,
                                        null,
                                        "Saved draft",
                                        0,
                                        ""));
                }
            } catch (Exception ignored) {
                /* Invalid unsent HTTP cannot be replayed as a request. */
            }
        }
    }
}
