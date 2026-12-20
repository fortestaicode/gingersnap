package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;
import java.text.DateFormat;
import java.util.*;

/** The whole project card opens it; maintenance actions remain separate. */
@android.annotation.SuppressLint("ViewConstructor")
final class ProjectsView extends ScrollView {
    interface Actions {
        void create();

        void open(HistoryStore.Project project);

        void delete(HistoryStore.Project project);

        void rename(HistoryStore.Project project);
    }

    private final LinearLayout content;
    private final Actions actions;
    private String signature = "";
    private boolean wasBusy;

    ProjectsView(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        setId(R.id.projects_screen);
        setFillViewport(true);
        var frame = new LinearLayout(context);
        frame.setOrientation(LinearLayout.VERTICAL);
        addView(frame, new ScrollView.LayoutParams(-1, -2));
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(24), dp(20), dp(24));
        frame.addView(content, new LinearLayout.LayoutParams(-1, -2));
        AdaptiveLayout.readable(frame, content);
    }

    void render(List<HistoryStore.Project> projects, String active, boolean busy) {
        String next = projects.toString() + active;
        if (next.equals(signature)) {
            if (wasBusy != busy) {
                enableActions(content, !busy);
                wasBusy = busy;
            }
            return;
        }
        signature = next;
        wasBusy = busy;
        content.removeAllViews();
        var title = text(R.string.projects_title, 32, true);
        title.setTextAppearance(R.style.TextAppearance_Gingersnap_HeadlineLarge_Emphasized);
        content.addView(title);
        if (!projects.isEmpty()) {
            gap(8);
            content.addView(text(R.string.ux_projects_help, 14, false));
        }
        gap(20);
        addCreateButton(busy);
        gap(24);
        if (projects.isEmpty()) {
            content.addView(text(R.string.ux_projects_empty_title, 20, true));
            gap(8);
            content.addView(text(R.string.ux_projects_empty_body, 14, false));
            return;
        }
        for (HistoryStore.Project project : projects) {
            MaterialCardView card = new MaterialCardView(getContext());
            card.setCardElevation(0);
            card.setRadius(dp(24));
            card.setCardBackgroundColor(
                    color(com.google.android.material.R.attr.colorSurfaceContainerLow));
            card.setStrokeWidth(project.id().equals(active) ? dp(2) : 0);
            card.setStrokeColor(color(androidx.appcompat.R.attr.colorPrimary));
            card.setTag("open:" + project.id());
            card.setEnabled(!busy);
            card.setFocusable(true);
            card.setClickable(true);
            card.setOnClickListener(v -> actions.open(project));
            card.setContentDescription(
                    getContext().getString(R.string.ux_open_project, project.name()));
            LinearLayout body = new LinearLayout(getContext());
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(16), dp(8), dp(8), dp(16));
            card.addView(body);
            LinearLayout heading = new LinearLayout(getContext());
            heading.setGravity(Gravity.CENTER_VERTICAL);
            body.addView(heading);
            MaterialTextView name = text(project.name(), 18, true);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            heading.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            MaterialButton more =
                    new MaterialButton(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
            more.setIconResource(R.drawable.ic_more);
            more.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
            more.setIconPadding(0);
            more.setPadding(dp(12), 0, dp(12), 0);
            more.setMinimumWidth(0);
            more.setMinWidth(0);
            more.setInsetTop(0);
            more.setInsetBottom(0);
            more.setContentDescription(
                    getContext().getString(R.string.ux_project_options, project.name()));
            more.setEnabled(!busy);
            more.setTag("options:" + project.id());
            more.setOnClickListener(
                    v -> {
                        var menu = new androidx.appcompat.widget.PopupMenu(getContext(), more);
                        menu.getMenu().add(0, 1, 0, R.string.projects_rename);
                        menu.getMenu().add(1, 2, 1, R.string.projects_delete);
                        androidx.core.view.MenuCompat.setGroupDividerEnabled(menu.getMenu(), true);
                        menu.setOnMenuItemClickListener(
                                item -> {
                                    if (item.getItemId() == 1) actions.rename(project);
                                    else actions.delete(project);
                                    return true;
                                });
                        menu.show();
                    });
            heading.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
            if (project.id().equals(active))
                body.addView(text(R.string.projects_current, 12, true));
            body.addView(
                    text(
                            getResources()
                                    .getQuantityString(
                                            R.plurals.projects_summary,
                                            (int) Math.min(project.count(), Integer.MAX_VALUE),
                                            project.count(),
                                            formatBytes(project.bytes())),
                            13,
                            false));
            LinearLayout foot = new LinearLayout(getContext());
            foot.setGravity(Gravity.CENTER_VERTICAL);
            var updated =
                    text(
                            getContext()
                                    .getString(
                                            R.string.projects_updated,
                                            DateFormat.getDateTimeInstance(
                                                            DateFormat.SHORT,
                                                            DateFormat.SHORT,
                                                            Locale.ENGLISH)
                                                    .format(new Date(project.updated()))),
                            12,
                            false);
            foot.addView(updated, new LinearLayout.LayoutParams(0, -2, 1));
            ImageView arrow = new ImageView(getContext());
            arrow.setImageResource(R.drawable.ic_forward);
            arrow.setImageTintList(
                    android.content.res.ColorStateList.valueOf(
                            color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
            arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var arrowParams = new LinearLayout.LayoutParams(dp(20), dp(20));
            arrowParams.setMarginEnd(dp(8));
            foot.addView(arrow, arrowParams);
            body.addView(foot);
            content.addView(card, new LinearLayout.LayoutParams(-1, -2));
            gap(12);
        }
    }

    private void addCreateButton(boolean busy) {
        MaterialButton create = new MaterialButton(getContext());
        create.setId(R.id.project_create);
        create.setText(R.string.projects_create);
        create.setAllCaps(false);
        create.setIconResource(R.drawable.ic_add);
        create.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        create.setMinHeight(dp(48));
        create.setEnabled(!busy);
        create.setOnClickListener(v -> actions.create());
        content.addView(create, new LinearLayout.LayoutParams(-1, -2));
    }

    private void enableActions(View view, boolean enabled) {
        if (view.isClickable()) view.setEnabled(enabled);
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                enableActions(group.getChildAt(i), enabled);
    }

    private String formatBytes(long bytes) {
        return bytes < 1024
                ? bytes + " B"
                : String.format(Locale.ENGLISH, "%.1f MiB", bytes / (1024.0 * 1024));
    }

    private MaterialTextView text(int id, int size, boolean bold) {
        return text(getContext().getString(id), size, bold);
    }

    private MaterialTextView text(String value, int size, boolean bold) {
        var view = new MaterialTextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(
                color(
                        bold
                                ? com.google.android.material.R.attr.colorOnSurface
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        if (bold) view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        view.setPadding(0, dp(3), 0, dp(3));
        return view;
    }

    private void gap(int size) {
        content.addView(new View(getContext()), new LinearLayout.LayoutParams(1, dp(size)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }
}
