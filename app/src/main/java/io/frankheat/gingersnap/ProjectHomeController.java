package io.frankheat.gingersnap;

import android.text.InputFilter;
import android.widget.LinearLayout;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/** Owns project-home prompts and actions; Session owns project data and transitions. */
final class ProjectHomeController implements ProjectsView.Actions {
    interface Actions {
        boolean confirmSwitch();

        void beforeSwitch();

        void beforeDeleteActive();

        void opened();

        void refresh();

        void error(String message);
    }

    private final AppCompatActivity activity;
    private final Session session;
    private final ScreenWidgets widgets;
    private final Actions actions;
    private AlertDialog dialog;
    private boolean disposed;

    ProjectHomeController(
            AppCompatActivity activity, Session session, ScreenWidgets widgets, Actions actions) {
        this.activity = activity;
        this.session = session;
        this.widgets = widgets;
        this.actions = actions;
    }

    @Override
    public void create() {
        if (disposed || session.changingProject || !session.projectId().isEmpty()) return;
        String base = HistoryStore.defaultProjectName(System.currentTimeMillis());
        var names = new HashSet<String>();
        for (HistoryStore.Project project : session.projects())
            names.add(project.name().toLowerCase(Locale.ROOT));
        String suggested = base;
        int suffix = 2;
        while (names.contains(suggested.toLowerCase(Locale.ROOT)))
            suggested = base + " (" + suffix++ + ")";
        editName(suggested, R.string.projects_create, true, session::createAndOpenProject);
    }

    @Override
    public void rename(HistoryStore.Project project) {
        if (disposed || session.changingProject) return;
        editName(
                project.name(),
                R.string.projects_rename,
                false,
                name -> session.renameProject(project.id(), name));
    }

    private void editName(
            String initial,
            int title,
            boolean creating,
            Function<String, CompletableFuture<?>> submit) {
        var box = widgets.input(activity.getString(R.string.projects_name));
        var name = box.getEditText();
        name.setId(R.id.project_name);
        name.setSingleLine(true);
        name.setFilters(new InputFilter[] {new InputFilter.LengthFilter(80)});
        name.setText(initial);
        name.selectAll();
        LinearLayout body = widgets.column(20);
        if (creating) body.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        body.addView(box);
        AlertDialog prompt =
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(title)
                        .setView(body)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(title, null)
                        .create();
        prompt.setOnShowListener(
                d ->
                        prompt.getButton(AlertDialog.BUTTON_POSITIVE)
                                .setOnClickListener(
                                        v -> {
                                            if (!current(prompt)
                                                    || !prompt.getButton(
                                                                    AlertDialog.BUTTON_POSITIVE)
                                                            .isEnabled()) return;
                                            String value = name.getText().toString();
                                            if (creating && value.trim().isEmpty()) {
                                                box.setError("Enter a project name");
                                                return;
                                            }
                                            prompt.getButton(AlertDialog.BUTTON_POSITIVE)
                                                    .setEnabled(false);
                                            if (creating) prompt.setCancelable(false);
                                            complete(
                                                    submit.apply(value),
                                                    error -> {
                                                        if (dialog != prompt) return;
                                                        if (error != null) {
                                                            if (creating)
                                                                prompt.setCancelable(true);
                                                            box.setError(errorMessage(error));
                                                            prompt.getButton(
                                                                            AlertDialog
                                                                                    .BUTTON_POSITIVE)
                                                                    .setEnabled(true);
                                                        } else {
                                                            InputDialogs.dismiss(prompt, name);
                                                            if (creating) actions.opened();
                                                            else actions.refresh();
                                                        }
                                                    });
                                        }));
        track(prompt);
        InputDialogs.show(prompt, name);
    }

    @Override
    public void open(HistoryStore.Project project) {
        if (disposed || session.changingProject) return;
        if (project.id().equals(session.projectId())) {
            actions.opened();
            return;
        }
        long version = session.projectVersion();
        Runnable switchProject =
                () -> {
                    if (session.changingProject || version != session.projectVersion()) return;
                    actions.beforeSwitch();
                    complete(
                            session.openProject(project.id()),
                            error -> {
                                if (error != null) actions.error(errorMessage(error));
                                else if (project.id().equals(session.projectId())) actions.opened();
                            });
                };
        if (actions.confirmSwitch())
            confirm(
                    activity.getString(R.string.projects_switch_title, project.name()),
                    activity.getString(R.string.projects_switch_message),
                    R.string.projects_open,
                    switchProject);
        else switchProject.run();
    }

    @Override
    public void delete(HistoryStore.Project project) {
        if (disposed || session.changingProject) return;
        confirm(
                activity.getString(R.string.projects_delete_named, project.name()),
                activity.getString(R.string.projects_delete_message, project.name()),
                R.string.projects_delete,
                () -> {
                    if (disposed || session.changingProject) return;
                    if (project.id().equals(session.projectId())) actions.beforeDeleteActive();
                    complete(
                            session.deleteProject(project.id()),
                            error -> {
                                if (error != null) actions.error(errorMessage(error));
                                actions.refresh();
                            });
                });
    }

    private void confirm(String title, String message, int action, Runnable confirmed) {
        long activation = session.projectVersion();
        var prompt =
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(title)
                        .setMessage(message)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(
                                action,
                                (d, w) -> {
                                    if (d == dialog
                                            && current(dialog)
                                            && activation == session.projectVersion())
                                        confirmed.run();
                                })
                        .create();
        track(prompt);
        prompt.show();
    }

    private boolean current(AlertDialog prompt) {
        return !disposed
                && prompt != null
                && dialog == prompt
                && prompt.isShowing()
                && !session.changingProject;
    }

    private void track(AlertDialog prompt) {
        if (dialog != null) dialog.dismiss();
        dialog = prompt;
        prompt.setOnDismissListener(
                dismissed -> {
                    if (dialog == dismissed) dialog = null;
                });
    }

    private void complete(CompletableFuture<?> operation, Consumer<Throwable> callback) {
        operation.whenComplete(
                (unused, error) ->
                        activity.runOnUiThread(
                                () -> {
                                    if (!disposed && !activity.isDestroyed())
                                        callback.accept(error);
                                }));
    }

    void dispose() {
        disposed = true;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    static String errorMessage(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getMessage() == null ? "Project operation failed" : error.getMessage();
    }
}
