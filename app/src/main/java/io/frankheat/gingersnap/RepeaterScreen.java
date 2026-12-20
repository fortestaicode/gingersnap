package io.frankheat.gingersnap;

import android.content.Context;
import android.os.*;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.io.IOException;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

/** Owns Repeater presentation; Session owns dispatch, persisted tabs and send completion. */
final class RepeaterScreen {
    interface Actions {
        void error(String value);

        void editingChanged();

        void hideKeyboard();

        void resetChrome();

        void persistWorkspace();

        void scheduleWorkspaceSave();

        void refresh();

        void openIntruder(Request request);

        void notice(String message, Runnable undo);
    }

    private final Context context;
    private final Session session;
    private final AppSettings preferences;
    private final Actions actions;
    private final ScreenWidgets widgets;
    private final Handler main = new Handler(Looper.getMainLooper());
    final LinearLayout view;
    private HttpMessageView repeaterMessageView;
    private ToolMessageWorkspace repeaterWorkspace;
    private RepeaterTabs repeaterTabs;
    private RepeaterSessionsSheet repeaterSessions;
    private String owner, shownRepeaterId = "", responseText = "", lastReplayExchangeId = "";
    private long shownRepeaterRevision = -1, responseGeneration;
    private final Set<PopupMenu> menus = new HashSet<>();
    private AlertDialog renameDialog;
    private boolean loadingRepeater, replaying, disposed;
    private MaterialTextView repeaterInfo;
    private TextInputEditText repeaterRaw;
    private RequestDestinationView repeaterUrl;
    private MaterialButton replaySend, repeaterBack, repeaterForward, repeaterFollow;
    private Request repeaterOriginal, redirectRequest;

    RepeaterScreen(Context context, Session session, AppSettings preferences, Actions actions) {
        this.context = context;
        this.session = session;
        this.preferences = preferences;
        this.actions = actions;
        widgets = new ScreenWidgets(context);
        owner = session.projectId();
        view = build();
        repeaterUrl.onChanged(actions::scheduleWorkspaceSave);
        widgets.watch(repeaterRaw, actions::scheduleWorkspaceSave);
    }

    private String getString(int id, Object... args) {
        return context.getString(id, args);
    }

    private void message(String text) {
        actions.error(text);
    }

    private static String cause(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getMessage() == null ? "Project operation failed" : error.getMessage();
    }

    private void runOnUiThread(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run();
        else main.post(action);
    }

    private Request editedRequest() throws IOException {
        return repeaterWorkspace.resolve(
                repeaterOriginal, repeaterUrl.getText(), repeaterRaw.getText().toString());
    }

    RepeaterTabs model() {
        return repeaterTabs;
    }

    boolean loading() {
        return loadingRepeater;
    }

    boolean sending() {
        return replaying;
    }

    boolean editing() {
        return repeaterWorkspace.editing();
    }

    void finishEditing() {
        repeaterWorkspace.finishEditing();
    }

    void scrollToTop() {
        repeaterWorkspace.scrollToTop();
    }

    View scrollTarget() {
        return repeaterWorkspace;
    }

    void compactKeyboard(boolean compact) {
        repeaterWorkspace.compactKeyboard(compact);
    }

    void refresh() {
        if (!disposed && repeaterTabs.selected().revision != shownRepeaterRevision)
            refreshRepeaterResponse(repeaterTabs.selected());
    }

    void projectChanged() {
        responseGeneration++;
        closeWindows();
        owner = session.projectId();
        repeaterTabs = session.repeaterTabs();
        loadRepeaterTab(repeaterTabs.selected());
        renderRepeaterTabs(true);
    }

    void capture() {
        captureRepeaterTab();
        updateRepeaterHistory();
    }

    RepeaterTabs.Entry add(Request request) {
        return newRepeaterTab(request);
    }

    void importHistory(Exchange row) {
        sendHistoryToRepeater(row);
    }

    Workspace snapshot(String address, BrowserState browser) {
        captureRepeaterTab();
        String response = responseText;
        if (replaying || response.equals(getString(R.string.ui_the_response_will_appear_here)))
            response = "";
        return new Workspace(
                address,
                repeaterUrl.getText(),
                repeaterRaw.getText().toString(),
                "",
                repeaterOriginal,
                response,
                browser,
                lastReplayExchangeId,
                repeaterTabs.snapshot());
    }

    void dispose() {
        disposed = true;
        responseGeneration++;
        closeWindows();
        repeaterWorkspace.dispose();
    }

    private boolean boundToProject() {
        return !disposed
                && !owner.isEmpty()
                && owner.equals(session.projectId())
                && repeaterTabs == session.repeaterTabs();
    }

    private boolean active() {
        return boundToProject() && !session.changingProject;
    }

    private void closeWindows() {
        if (repeaterSessions != null) repeaterSessions.dismiss();
        repeaterUrl.bind("");
        if (renameDialog != null) renameDialog.dismiss();
        renameDialog = null;
        for (var menu : List.copyOf(menus)) menu.dismiss();
        menus.clear();
    }

    private void showMenu(PopupMenu menu) {
        menus.add(menu);
        menu.setOnDismissListener(menus::remove);
        menu.show();
    }

    private LinearLayout build() {
        LinearLayout page = widgets.column(0), contents = widgets.column(0);
        repeaterTabs = session.repeaterTabs();
        repeaterUrl = new RequestDestinationView(context);
        repeaterUrl.setId(R.id.repeater_url);
        repeaterUrl.setText(RepeaterTabs.DEFAULT_URL);
        repeaterRaw = widgets.messageEditor(R.id.repeater_raw, preferences);
        repeaterRaw.setText(RepeaterTabs.DEFAULT_RAW);
        repeaterInfo = widgets.text("", 12, false);
        repeaterInfo.setVisibility(View.GONE);
        contents.addView(repeaterInfo);
        replaySend =
                EditorActions.primary(
                        context,
                        R.id.replay_send,
                        R.string.ui_send,
                        R.drawable.ic_send,
                        this::replay);
        responseText = getString(R.string.ui_the_response_will_appear_here);
        repeaterMessageView = new HttpMessageView(context, R.id.repeater_response);
        repeaterMessageView.text(responseText);
        repeaterWorkspace =
                new ToolMessageWorkspace(
                        context,
                        contents,
                        repeaterRaw,
                        repeaterMessageView,
                        () -> editedRequest(),
                        value -> repeaterOriginal = value,
                        this::message,
                        actions::editingChanged);
        page.addView(repeaterWorkspace, new LinearLayout.LayoutParams(-1, 0, 1));
        repeaterBack =
                EditorContextBar.action(
                        context,
                        R.id.repeater_history_back,
                        R.drawable.ic_back,
                        R.string.repeater_previous_send,
                        () -> navigateRepeaterHistory(-1));
        repeaterForward =
                EditorContextBar.action(
                        context,
                        R.id.repeater_history_forward,
                        R.drawable.ic_forward,
                        R.string.repeater_next_send,
                        () -> navigateRepeaterHistory(1));
        repeaterWorkspace.leadingActions(repeaterBack, repeaterForward);
        repeaterWorkspace.destination(repeaterUrl);
        View options =
                EditorActions.options(
                        context,
                        R.id.repeater_tab_options,
                        R.string.repeater_tab_options,
                        () -> showRepeaterTabMenu(repeaterTabs.selected().id, null));
        repeaterFollow =
                EditorActions.secondary(
                        context,
                        R.id.repeater_follow_redirect,
                        R.string.repeater_follow_redirect,
                        R.drawable.ic_forward,
                        this::followRepeaterRedirect);
        repeaterFollow.setVisibility(View.GONE);
        repeaterWorkspace.floatingRepeater(
                replaySend, options, repeaterFollow, this::showRepeaterSessions);
        updateEditorContext();
        return page;
    }

    private void updateEditorContext() {
        if (repeaterWorkspace != null && repeaterTabs != null) {
            String label = repeaterTabs.selected().label();
            repeaterWorkspace.contextLabel(
                    label, getString(R.string.editor_session_current, label));
        }
    }

    private void showRepeaterSessions() {
        if (!active()) return;
        RepeaterTabs bound = repeaterTabs;
        if (repeaterSessions != null && repeaterSessions.isShowing()) return;
        repeaterSessions =
                new RepeaterSessionsSheet(
                        context,
                        () -> repeaterTabs,
                        () -> {
                            if (active() && repeaterTabs == bound) newRepeaterTab(null);
                        },
                        id -> {
                            if (active() && repeaterTabs == bound) selectRepeaterTab(id);
                        },
                        (id, anchor) -> {
                            if (active() && repeaterTabs == bound) showRepeaterTabMenu(id, anchor);
                        },
                        (id, position) -> {
                            if (active() && repeaterTabs == bound) {
                                captureRepeaterTab();
                                if (repeaterTabs.move(id, position)) actions.persistWorkspace();
                            }
                        });
        var opened = repeaterSessions;
        opened.setOnDismissListener(
                dialog -> {
                    if (repeaterSessions == opened) repeaterSessions = null;
                });
        repeaterSessions.show();
    }

    private void captureRepeaterTab() {
        if (loadingRepeater || repeaterTabs == null) return;
        var entry = repeaterTabs.find(shownRepeaterId);
        if (entry == null) return;
        entry.url = repeaterUrl.getText().toString();
        entry.raw = repeaterRaw.getText().toString();
        entry.original = repeaterOriginal;
        entry.draftMode = repeaterWorkspace.draftMode();
        entry.viewState = repeaterWorkspace.state();
        entry.responseSelected = repeaterWorkspace.responseSelected();
    }

    private RepeaterTabs.Entry newRepeaterTab(Request request) {
        captureRepeaterTab();
        var entry = repeaterTabs.add(request);
        loadRepeaterTab(entry);
        renderRepeaterTabs(true);
        actions.persistWorkspace();
        return entry;
    }

    private void duplicateRepeaterTab(String id) {
        captureRepeaterTab();
        var copy = repeaterTabs.duplicate(id);
        loadRepeaterTab(copy);
        renderRepeaterTabs(true);
        actions.persistWorkspace();
    }

    private void selectRepeaterTab(String id) {
        if (id.equals(shownRepeaterId)) return;
        actions.resetChrome();
        captureRepeaterTab();
        repeaterTabs.select(id);
        loadRepeaterTab(repeaterTabs.selected());
        renderRepeaterTabs(false);
        actions.persistWorkspace();
    }

    private void renameRepeaterTab(String id) {
        if (!active()) return;
        RepeaterTabs bound = repeaterTabs;
        var entry = repeaterTabs.find(id);
        if (entry == null) return;
        TextInputLayout box = widgets.input(getString(R.string.repeater_tab_name));
        var name = (TextInputEditText) box.getEditText();
        name.setId(R.id.repeater_tab_name);
        name.setSingleLine(true);
        name.setFilters(new InputFilter[] {new InputFilter.LengthFilter(80)});
        name.setText(entry.label());
        name.selectAll();
        LinearLayout content = widgets.column(20);
        content.addView(box);
        var dialog =
                new MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.repeater_rename_tab)
                        .setView(content)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(
                                R.string.repeater_save_name,
                                (d, w) -> {
                                    if (!active()
                                            || repeaterTabs != bound
                                            || bound.find(id) != entry) return;
                                    repeaterTabs.rename(id, name.getText().toString());
                                    renderRepeaterTabs(true);
                                    actions.persistWorkspace();
                                })
                        .create();
        renameDialog = dialog;
        dialog.setOnDismissListener(
                ignored -> {
                    if (renameDialog == dialog) renameDialog = null;
                });
        InputDialogs.show(dialog, name);
    }

    private void renderRepeaterTabs(boolean reveal) {
        updateEditorContext();
        if (repeaterSessions != null && repeaterSessions.isShowing()) repeaterSessions.render();
    }

    private void showRepeaterTabMenu(String id, View anchor) {
        if (!active()) return;
        RepeaterTabs bound = repeaterTabs;
        var entry = repeaterTabs.find(id);
        if (entry == null) return;
        int index = repeaterTabs.entries().indexOf(entry), count = repeaterTabs.entries().size();
        androidx.appcompat.widget.PopupMenu menu =
                EditorMenu.popup(
                        anchor == null ? view.findViewById(R.id.repeater_tab_options) : anchor);
        androidx.core.view.MenuCompat.setGroupDividerEnabled(menu.getMenu(), true);
        if (id.equals(repeaterTabs.selected().id))
            EditorMenu.reading(
                    context,
                    menu,
                    repeaterWorkspace.currentMode(),
                    mode -> {
                        if (active() && bound == repeaterTabs) repeaterWorkspace.currentMode(mode);
                    },
                    () ->
                            repeaterWorkspace.post(
                                    () -> {
                                        if (active() && bound == repeaterTabs)
                                            repeaterWorkspace.findCurrent();
                                    }),
                    true);
        menu.getMenu().add(1, R.id.repeater_tab_duplicate, 10, R.string.ui_send_to_repeater);
        menu.getMenu().add(1, R.id.request_send_intruder, 11, R.string.ui_send_to_intruder);
        menu.getMenu().add(2, R.id.repeater_tab_new, 20, R.string.repeater_new_tab);
        menu.getMenu().add(2, R.id.repeater_rename_tab, 21, R.string.repeater_rename_tab);
        menu.getMenu().add(2, R.id.repeater_close_tab, 22, R.string.repeater_close_tab);
        menu.getMenu()
                .add(2, R.id.repeater_close_left, 23, R.string.repeater_close_left)
                .setEnabled(index > 0);
        menu.getMenu()
                .add(2, R.id.repeater_close_right, 24, R.string.repeater_close_right)
                .setEnabled(index < count - 1);
        menu.getMenu()
                .add(2, R.id.repeater_close_others, 25, R.string.repeater_close_others)
                .setEnabled(count > 1);
        menu.setOnMenuItemClickListener(
                item -> {
                    if (!active() || bound != repeaterTabs || bound.find(id) != entry) return true;
                    if (item.hasSubMenu()) return false;
                    if (item.getItemId() == R.id.message_find_button) {
                        repeaterWorkspace.post(repeaterWorkspace::findCurrent);
                        return true;
                    }
                    if (item.getItemId() == R.id.repeater_tab_new) {
                        newRepeaterTab(null);
                        return true;
                    }
                    if (item.getItemId() == R.id.repeater_tab_duplicate) {
                        duplicateRepeaterTab(id);
                        return true;
                    }
                    if (item.getItemId() == R.id.request_send_intruder) {
                        try {
                            captureRepeaterTab();
                            actions.openIntruder(
                                    RequestDraft.resolve(
                                            entry.original, entry.url, entry.raw, entry.draftMode));
                        } catch (Exception e) {
                            message(e.getMessage());
                        }
                        return true;
                    }
                    if (item.getItemId() == R.id.repeater_rename_tab) {
                        renameRepeaterTab(id);
                        return true;
                    }
                    captureRepeaterTab();
                    var action =
                            item.getItemId() == R.id.repeater_close_left
                                    ? RepeaterTabs.Close.LEFT
                                    : item.getItemId() == R.id.repeater_close_right
                                            ? RepeaterTabs.Close.RIGHT
                                            : item.getItemId() == R.id.repeater_close_others
                                                    ? RepeaterTabs.Close.OTHERS
                                                    : RepeaterTabs.Close.CURRENT;
                    repeaterTabs.close(id, action);
                    if (!shownRepeaterId.equals(repeaterTabs.selected().id))
                        loadRepeaterTab(repeaterTabs.selected());
                    renderRepeaterTabs(true);
                    actions.persistWorkspace();
                    return true;
                });
        showMenu(menu);
    }

    private void updateRepeaterHistory() {
        if (repeaterBack == null || repeaterTabs == null) return;
        var entry = repeaterTabs.selected();
        if (entry == null) return;
        repeaterBack.setEnabled(entry.canBack());
        repeaterForward.setEnabled(entry.canForward());
    }

    private void navigateRepeaterHistory(int direction) {
        if (disposed
                || session.changingProject
                || !owner.equals(session.projectId())
                || repeaterTabs != session.repeaterTabs()) return;
        captureRepeaterTab();
        var entry = repeaterTabs.selected();
        if (entry.navigate(direction)) {
            loadRepeaterTab(entry);
            actions.persistWorkspace();
        }
    }

    private void loadRepeaterTab(RepeaterTabs.Entry entry) {
        loadingRepeater = true;
        shownRepeaterId = entry.id;
        shownRepeaterRevision = -1;
        repeaterWorkspace.useDraftMode(entry.draftMode);
        repeaterOriginal = entry.original;
        repeaterUrl.bind(entry.id);
        repeaterUrl.setText(entry.url);
        repeaterWorkspace.setDraft(entry.raw);
        configureRepeaterEditor();
        repeaterWorkspace.refreshRequest();
        repeaterWorkspace.restoreState(entry.viewState);
        if (entry.responseSelected) repeaterWorkspace.selectResponse();
        else repeaterWorkspace.selectRequest();
        refreshRepeaterResponse(entry);
        loadingRepeater = false;
        actions.hideKeyboard();
        actions.editingChanged();
    }

    private void refreshRepeaterResponse(RepeaterTabs.Entry entry) {
        final long generation = ++responseGeneration;
        final RepeaterTabs bound = repeaterTabs;
        redirectRequest = null;
        repeaterFollow.setVisibility(View.GONE);
        shownRepeaterRevision = entry.revision;
        updateRepeaterHistory();
        repeaterWorkspace.responseDiagnostic(entry.responseId.isEmpty() ? "" : entry.error);
        replaying = entry.busy;
        replaySend.setEnabled(!replaying);
        replaySend.setText(replaying ? R.string.ui_sending : R.string.ui_send);
        if (!replaying && !entry.responseId.isEmpty()) {
            responseText = entry.response;
            repeaterMessageView.loading();
        } else
            setRepeaterText(
                    replaying
                            ? getString(R.string.ui_waiting_for_the_response)
                            : entry.response.isEmpty()
                                    ? getString(R.string.ui_the_response_will_appear_here)
                                    : entry.response);
        lastReplayExchangeId = entry.responseId;
        if (!replaying && !entry.responseId.isEmpty()) {
            String owner = this.owner, responseId = entry.responseId;
            long revision = entry.revision;
            session.repeaterRedirect(
                            owner, entry.responseStorage(), responseId, entry.sentRequest())
                    .whenComplete(
                            (next, failure) ->
                                    runOnUiThread(
                                            () -> {
                                                if (!currentResponse(
                                                                bound,
                                                                entry,
                                                                generation,
                                                                revision,
                                                                responseId)
                                                        || entry.busy) return;
                                                redirectRequest = failure == null ? next : null;
                                                repeaterFollow.setVisibility(
                                                        redirectRequest == null
                                                                ? View.GONE
                                                                : View.VISIBLE);
                                                repeaterFollow.setTooltipText(
                                                        redirectRequest == null
                                                                ? null
                                                                : redirectRequest.uri().toString());
                                            }));
            session.repeaterResponse(owner, entry.responseStorage(), responseId)
                    .whenComplete(
                            (saved, error) ->
                                    runOnUiThread(
                                            () -> {
                                                if (!currentResponse(
                                                        bound,
                                                        entry,
                                                        generation,
                                                        revision,
                                                        responseId)) return;
                                                if (error == null && saved != null) {
                                                    if (entry.viewState != null)
                                                        repeaterMessageView.response(
                                                                saved,
                                                                entry.viewState.responseMode(),
                                                                entry.viewState.responseScroll());
                                                    else repeaterMessageView.response(saved);
                                                } else
                                                    setRepeaterText(
                                                            entry.response.isEmpty()
                                                                    ? getString(
                                                                            R.string
                                                                                    .ui_the_response_will_appear_here)
                                                                    : entry.response);
                                            }));
        }
    }

    private boolean currentResponse(
            RepeaterTabs bound,
            RepeaterTabs.Entry entry,
            long generation,
            long revision,
            String responseId) {
        return boundToProject()
                && generation == responseGeneration
                && bound == repeaterTabs
                && entry == bound.selected()
                && entry.id.equals(shownRepeaterId)
                && revision == entry.revision
                && responseId.equals(entry.responseId);
    }

    private void configureRepeaterEditor() {
        repeaterRaw.setEnabled(true);
        RequestDraft.BodyAccess access =
                repeaterOriginal == null
                        ? null
                        : RequestDraft.bodyAccess(
                                repeaterOriginal.content(), repeaterOriginal.headers());
        boolean locked = access != null && !access.editable();
        repeaterInfo.setVisibility(
                repeaterOriginal != null && (locked || !repeaterOriginal.trailers().isEmpty())
                        ? View.VISIBLE
                        : View.GONE);
        repeaterInfo.setText(
                locked
                        ? ToolMessageWorkspace.bodyRestrictionMessage(context, access)
                        : getString(R.string.repeater_connection_info));
        if (repeaterOriginal != null && !repeaterOriginal.trailers().isEmpty())
            repeaterInfo.append(
                    "\n"
                            + getString(R.string.http_trailers_preserved)
                            + "\n"
                            + headerText(repeaterOriginal.trailers()));
    }

    private void followRepeaterRedirect() {
        if (disposed
                || redirectRequest == null
                || replaying
                || session.changingProject
                || !owner.equals(session.projectId())
                || repeaterTabs != session.repeaterTabs()) return;
        Request next = redirectRequest;
        redirectRequest = null;
        repeaterFollow.setVisibility(View.GONE);
        replay(next);
    }

    private void replay() {
        replay(null);
    }

    private void replay(Request redirect) {
        if (disposed
                || session.changingProject
                || !owner.equals(session.projectId())
                || repeaterTabs != session.repeaterTabs()) {
            actions.refresh();
            return;
        }
        if (session.engine == null || replaying) return;
        Request request;
        try {
            Request parsed = redirect == null ? editedRequest() : redirect;
            request = NettyMessages.normalized(parsed, parsed.protocol());
        } catch (Exception e) {
            message(e.getMessage());
            return;
        }
        final RepeaterTabs model = repeaterTabs;
        final RepeaterTabs.Entry entry = model.selected();
        final String owner = this.owner;
        final Session.RepeaterDispatch dispatch =
                session.prepareRepeaterSend(owner, model, entry.id);
        if (dispatch == null) {
            actions.refresh();
            return;
        }
        if (redirect != null) repeaterUrl.setText(request.uri().toString());
        repeaterOriginal = request;
        repeaterWorkspace.setDraft(RequestDraft.display(request, repeaterWorkspace.draftMode()));
        configureRepeaterEditor();
        repeaterWorkspace.finishEditing();
        repeaterWorkspace.refreshRequest();
        repeaterWorkspace.selectResponse();
        actions.hideKeyboard();
        captureRepeaterTab();
        entry.startingSend();
        entry.busy = true;
        entry.response = "";
        entry.responseId = "";
        entry.error = "";
        entry.responseSelected = true;
        entry.revision++;
        refreshRepeaterResponse(entry);
        actions.persistWorkspace();
        final ProxyEngine ownerEngine = dispatch.engine();
        final String sendToken = dispatch.token();
        session.io.execute(
                () -> {
                    Exchange result = ownerEngine.replay(request);
                    String preview =
                            result.response() == null
                                    ? result.error()
                                    : result.response().preview();
                    runOnUiThread(
                            () -> {
                                String display =
                                        result.response() == null
                                                ? getString(R.string.ui_no_http_response)
                                                        + "\n\n"
                                                        + preview
                                                : preview;
                                if (!session.completeRepeaterSend(
                                        owner, model, entry, result, display, sendToken)) return;
                                if (!disposed
                                        && owner.equals(RepeaterScreen.this.owner)
                                        && model == repeaterTabs
                                        && entry.id.equals(shownRepeaterId)) {
                                    refreshRepeaterResponse(entry);
                                    if (result.response() != null) {
                                        repeaterMessageView.response(result.response());
                                    }
                                }
                            });
                });
    }

    private void sendHistoryToRepeater(Exchange row) {
        String owner = session.projectId();
        if (owner.isEmpty()) return;
        session.exchange(owner, row.id())
                .whenComplete(
                        (full, error) ->
                                runOnUiThread(
                                        () -> {
                                            if (disposed
                                                    || !owner.equals(session.projectId())
                                                    || !owner.equals(RepeaterScreen.this.owner))
                                                return;
                                            if (error != null) {
                                                message(cause(error));
                                                return;
                                            }
                                            var model = repeaterTabs;
                                            String previous = model.selected().id;
                                            var imported = newRepeaterTab(full.request());
                                            var baseline = imported.snapshot();
                                            long importedRevision = imported.revision;
                                            actions.notice(
                                                    getString(
                                                            R.string.shortcut_repeater_added,
                                                            imported.label()),
                                                    () -> {
                                                        if (disposed
                                                                || !owner.equals(
                                                                        session.projectId())
                                                                || repeaterTabs != model) return;
                                                        captureRepeaterTab();
                                                        var entry = model.find(imported.id);
                                                        if (entry == null) return;
                                                        if (entry.busy
                                                                || entry.revision
                                                                        != importedRevision
                                                                || !entry.responseId.isEmpty()
                                                                || !entry.raw.equals(baseline.raw())
                                                                || !entry.url.equals(baseline.url())
                                                                || !entry.name.equals(
                                                                        baseline.name())) {
                                                            message(
                                                                    getString(
                                                                            R.string
                                                                                    .shortcut_repeater_kept));
                                                            return;
                                                        }
                                                        boolean selected =
                                                                model.selected() == entry;
                                                        model.close(
                                                                entry.id,
                                                                RepeaterTabs.Close.CURRENT);
                                                        if (selected
                                                                && model.find(previous) != null)
                                                            model.select(previous);
                                                        if (!shownRepeaterId.equals(
                                                                model.selected().id))
                                                            loadRepeaterTab(model.selected());
                                                        renderRepeaterTabs(false);
                                                        actions.persistWorkspace();
                                                    });
                                        }));
    }

    private void setRepeaterText(String value) {
        responseText = value;
        if (repeaterMessageView != null) repeaterMessageView.text(value);
    }
}
