package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.*;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.*;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.ToolLayout.Tool;

/** Small, accessible tool list. Visibility changes apply immediately; ordering saves at drag end. */
@android.annotation.SuppressLint(
        "ViewConstructor") // Created programmatically with its preference callback.
final class ToolTabsSettingsView extends LinearLayout {
    private ToolLayout layout;
    private final List<Tool> rows = new ArrayList<>();
    private final Consumer<ToolLayout> changed;
    private final RecyclerView list;
    private final Adapter adapter;
    private final ItemTouchHelper drag;
    private boolean dragging, disposed;

    ToolTabsSettingsView(
            Context context, ToolLayout initial, Consumer<ToolLayout> changed, Runnable back) {
        super(context);
        this.layout = initial;
        this.changed = changed;
        rows.addAll(initial.order());
        setOrientation(VERTICAL);
        setId(R.id.tool_tabs_settings);
        MaterialToolbar toolbar = new MaterialToolbar(context);
        toolbar.setTitle(R.string.settings_tool_tabs);
        toolbar.setTitleTextAppearance(
                context, R.style.TextAppearance_Gingersnap_TitleLarge_Emphasized);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(v -> back.run());
        addView(toolbar, new LayoutParams(-1, dp(56)));
        MaterialTextView help = new MaterialTextView(context);
        help.setText(R.string.tool_tabs_help);
        help.setTextSize(14);
        help.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        help.setPadding(0, dp(16), 0, dp(20));
        addView(help, new LayoutParams(-1, -2));
        list = new RecyclerView(context);
        list.setId(R.id.tool_tabs_settings_list);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setNestedScrollingEnabled(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        if (list.getItemAnimator() instanceof SimpleItemAnimator animator)
            animator.setSupportsChangeAnimations(false);
        addView(list, new LayoutParams(-1, -2));
        // ItemTouchHelper owns the long-press gesture and its drag-start haptic.
        drag =
                new ItemTouchHelper(
                        new ItemTouchHelper.SimpleCallback(
                                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
                            @Override
                            public boolean isLongPressDragEnabled() {
                                return true;
                            }

                            @Override
                            public boolean onMove(
                                    @NonNull RecyclerView recycler,
                                    @NonNull RecyclerView.ViewHolder source,
                                    @NonNull RecyclerView.ViewHolder target) {
                                return move(
                                        source.getBindingAdapterPosition(),
                                        target.getBindingAdapterPosition());
                            }

                            @Override
                            public void onSwiped(
                                    @NonNull RecyclerView.ViewHolder holder, int direction) {}

                            @Override
                            public void onSelectedChanged(
                                    RecyclerView.ViewHolder holder, int state) {
                                super.onSelectedChanged(holder, state);
                                if (state == ItemTouchHelper.ACTION_STATE_DRAG && holder != null) {
                                    dragging = true;
                                    holder.itemView.setPressed(false);
                                    if (holder instanceof Holder row) row.title.setPressed(false);
                                    ((MaterialCardView) holder.itemView).setStrokeWidth(dp(2));
                                } else if (state == ItemTouchHelper.ACTION_STATE_IDLE
                                        && dragging
                                        && !disposed) {
                                    dragging = false;
                                    save();
                                }
                            }

                            @Override
                            public void clearView(
                                    @NonNull RecyclerView recycler,
                                    @NonNull RecyclerView.ViewHolder holder) {
                                super.clearView(recycler, holder);
                                ((MaterialCardView) holder.itemView).setStrokeWidth(0);
                                if (dragging && !disposed) {
                                    dragging = false;
                                    save();
                                }
                                refreshAccessibility();
                            }
                        });
        drag.attachToRecyclerView(list);
        View divider = new View(context);
        divider.setBackgroundColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        LayoutParams dividerParams = new LayoutParams(-1, dp(1));
        dividerParams.topMargin = dp(20);
        addView(divider, dividerParams);
        MaterialButton reset =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        reset.setId(R.id.tool_tabs_reset);
        reset.setText(R.string.history_reset_preferences);
        reset.setAllCaps(false);
        reset.setIconResource(R.drawable.ic_refresh);
        reset.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        reset.setIconGravity(MaterialButton.ICON_GRAVITY_START);
        reset.setOnClickListener(
                v -> {
                    dragging = false;
                    layout = ToolLayout.defaults();
                    for (int i = 0; i < layout.order().size(); i++)
                        move(rows.indexOf(layout.order().get(i)), i);
                    adapter.notifyItemRangeChanged(0, rows.size());
                    changed.accept(layout);
                    list.post(this::refreshAccessibility);
                });
        addView(reset, new LayoutParams(-1, dp(56)));
    }

    private boolean move(int from, int to) {
        if (from < 0 || to < 0 || from >= rows.size() || to >= rows.size() || from == to)
            return false;
        Tool tool = rows.remove(from);
        rows.add(to, tool);
        adapter.notifyItemMoved(from, to);
        list.post(this::refreshAccessibility);
        return true;
    }

    private void save() {
        ToolLayout next = new ToolLayout(rows, layout.visible());
        if (!next.equals(layout)) {
            layout = next;
            changed.accept(layout);
        }
    }

    private void refreshAccessibility() {
        for (int i = 0; i < list.getChildCount(); i++) {
            Holder holder = (Holder) list.getChildViewHolder(list.getChildAt(i));
            holder.actions();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        disposed = true;
        drag.attachToRecyclerView(null);
        super.onDetachedFromWindow();
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        @Override
        public int getItemCount() {
            return rows.size();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            MaterialCardView card = new MaterialCardView(getContext());
            card.setCardElevation(0);
            card.setRadius(dp(20));
            card.setStrokeWidth(0);
            card.setStrokeColor(color(androidx.appcompat.R.attr.colorPrimary));
            card.setCardBackgroundColor(
                    color(com.google.android.material.R.attr.colorSurfaceContainerLow));
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.bottomMargin = dp(4);
            card.setLayoutParams(params);
            LinearLayout body = new LinearLayout(getContext());
            body.setGravity(Gravity.CENTER_VERTICAL);
            body.setPadding(dp(8), dp(8), dp(8), dp(8));
            body.setMinimumHeight(dp(72));
            MaterialCheckBox check = new MaterialCheckBox(getContext());
            body.addView(check, new LayoutParams(dp(48), dp(48)));
            MaterialTextView title = new MaterialTextView(getContext());
            title.setTextSize(17);
            title.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
            body.addView(title, new LayoutParams(0, -2, 1));
            MaterialButton handle =
                    new MaterialButton(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
            handle.setText("");
            handle.setIconResource(R.drawable.ic_drag_handle);
            handle.setIconSize(dp(24));
            handle.setIconPadding(0);
            handle.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
            handle.setIconTint(
                    ColorStateList.valueOf(
                            color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
            handle.setMinWidth(0);
            handle.setMinimumWidth(0);
            handle.setPadding(dp(12), 0, dp(12), 0);
            body.addView(handle, new LayoutParams(dp(48), dp(48)));
            card.addView(body);
            return new Holder(card, check, title, handle);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Tool tool = rows.get(position);
            holder.itemView.setTag("tool-row:" + tool.name());
            holder.title.setText(tool.label);
            holder.check.setOnCheckedChangeListener(null);
            holder.check.setTag("tool-visible:" + tool.name());
            holder.check.setContentDescription(
                    getContext()
                            .getString(
                                    R.string.tool_tabs_show, getContext().getString(tool.label)));
            holder.check.setChecked(layout.visible().contains(tool));
            holder.check.setEnabled(!tool.required);
            holder.handle.setTag("tool-drag:" + tool.name());
            holder.handle.setContentDescription(
                    getContext()
                            .getString(
                                    R.string.tool_tabs_reorder,
                                    getContext().getString(tool.label)));
            holder.check.setOnCheckedChangeListener(
                    (button, checked) -> {
                        layout = new ToolLayout(rows, layout.visibility(tool, checked).visible());
                        changed.accept(layout);
                    });
            holder.title.setOnClickListener(
                    v -> {
                        if (holder.check.isEnabled()) holder.check.toggle();
                    });
            holder.actions();
        }
    }

    private final class Holder extends RecyclerView.ViewHolder {
        final MaterialCheckBox check;
        final MaterialTextView title;
        final MaterialButton handle;
        final List<Integer> actionIds = new ArrayList<>();

        Holder(View root, MaterialCheckBox check, MaterialTextView title, MaterialButton handle) {
            super(root);
            this.check = check;
            this.title = title;
            this.handle = handle;
            handle.setOnTouchListener(
                    (view, event) -> {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN)
                            drag.startDrag(this);
                        else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            view.performClick();
                            return true;
                        }
                        return false;
                    });
        }

        void actions() {
            for (int id : actionIds) ViewCompat.removeAccessibilityAction(handle, id);
            actionIds.clear();
            int position = getBindingAdapterPosition();
            if (position > 0)
                actionIds.add(
                        ViewCompat.addAccessibilityAction(
                                handle,
                                getContext().getString(R.string.tool_tabs_move_up),
                                (v, args) -> {
                                    int from = getBindingAdapterPosition();
                                    if (move(from, from - 1)) {
                                        save();
                                        return true;
                                    }
                                    return false;
                                }));
            if (position >= 0 && position < rows.size() - 1)
                actionIds.add(
                        ViewCompat.addAccessibilityAction(
                                handle,
                                getContext().getString(R.string.tool_tabs_move_down),
                                (v, args) -> {
                                    int from = getBindingAdapterPosition();
                                    if (move(from, from + 1)) {
                                        save();
                                        return true;
                                    }
                                    return false;
                                }));
        }
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
