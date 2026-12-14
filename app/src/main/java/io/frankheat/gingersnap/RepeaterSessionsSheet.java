package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import androidx.recyclerview.widget.*;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;
import java.util.function.*;

/** Request selection and drag ordering are transient UI; the project owns every draft. */
final class RepeaterSessionsSheet extends BottomSheetDialog {
    private final Supplier<RepeaterTabs> model;
    private final Consumer<String> select;
    private final java.util.function.BiConsumer<String, View> options;
    private final java.util.function.BiConsumer<String, Integer> move;

    private record RowState(String id, String label, String url, boolean selected) {}

    private List<RowState> shown = List.of();

    private List<RowState> snapshot() {
        var current = model.get();
        return current.entries().stream()
                .map(e -> new RowState(e.id, e.label(), e.url, e == current.selected()))
                .toList();
    }

    private final OrderedSheetPanel panel;
    private final RecyclerView list;
    private final Rows rows = new Rows();
    private final ItemTouchHelper drag;
    private List<RepeaterTabs.Entry> entries = List.of();
    private List<String> initialOrder = List.of();
    private boolean dragging, cancelled;

    RepeaterSessionsSheet(
            Context context,
            Supplier<RepeaterTabs> model,
            Consumer<String> select,
            java.util.function.BiConsumer<String, View> options,
            java.util.function.BiConsumer<String, Integer> move) {
        super(context);
        this.model = model;
        this.select = select;
        this.options = options;
        this.move = move;
        panel =
                new OrderedSheetPanel(
                        context,
                        context.getString(R.string.repeater_requests),
                        context.getString(R.string.ui_close),
                        this::dismiss,
                        R.id.repeater_sessions_list);
        panel.setId(R.id.repeater_sessions_sheet);
        list = panel.list;
        list.setAdapter(rows);
        drag =
                new ItemTouchHelper(
                        new ItemTouchHelper.SimpleCallback(
                                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
                            public boolean isLongPressDragEnabled() {
                                return true;
                            }

                            public void onSelectedChanged(
                                    RecyclerView.ViewHolder holder, int state) {
                                if (state == ItemTouchHelper.ACTION_STATE_DRAG) {
                                    dragging = true;
                                    holder.itemView.setPressed(false);
                                    cancelled = false;
                                    initialOrder = entries.stream().map(e -> e.id).toList();
                                }
                                super.onSelectedChanged(holder, state);
                            }

                            public boolean onMove(
                                    RecyclerView view,
                                    RecyclerView.ViewHolder source,
                                    RecyclerView.ViewHolder target) {
                                int from = source.getBindingAdapterPosition(),
                                        to = target.getBindingAdapterPosition();
                                if (from < 0 || to < 0 || from == to) return false;
                                var moving = entries.get(from);
                                move.accept(moving.id, to);
                                entries = List.copyOf(model.get().entries());
                                shown = snapshot();
                                rows.notifyItemMoved(from, to);
                                return true;
                            }

                            public void onSwiped(RecyclerView.ViewHolder holder, int direction) {}

                            public void clearView(
                                    RecyclerView view, RecyclerView.ViewHolder holder) {
                                super.clearView(view, holder);
                                if (cancelled)
                                    for (int i = 0; i < initialOrder.size(); i++)
                                        move.accept(initialOrder.get(i), i);
                                dragging = false;
                                render();
                                rows.notifyItemRangeChanged(0, entries.size(), "positions");
                            }
                        });
        drag.attachToRecyclerView(list);
        list.setOnTouchListener(
                (view, event) -> {
                    if (dragging
                            && (event.getActionMasked() == MotionEvent.ACTION_CANCEL
                                    || event.getActionMasked() == MotionEvent.ACTION_UP
                                            && (event.getX() < 0
                                                    || event.getX() > list.getWidth()
                                                    || event.getY() < 0
                                                    || event.getY() > list.getHeight())))
                        cancelled = true;
                    return false;
                });
        panel.install(this);
    }

    @Override
    public void show() {
        render();
        super.show();
        panel.expand(this);
        panel.revealSelection(entries.indexOf(model.get().selected()));
    }

    void render() {
        List<RowState> before = shown, next = snapshot();
        if (before.equals(next)) return;
        DiffUtil.DiffResult changes =
                DiffUtil.calculateDiff(
                        new DiffUtil.Callback() {
                            public int getOldListSize() {
                                return before.size();
                            }

                            public int getNewListSize() {
                                return next.size();
                            }

                            public boolean areItemsTheSame(int old, int current) {
                                return before.get(old).id().equals(next.get(current).id());
                            }

                            public boolean areContentsTheSame(int old, int current) {
                                return before.get(old).equals(next.get(current));
                            }
                        });
        entries = List.copyOf(model.get().entries());
        shown = next;
        changes.dispatchUpdatesTo(rows);
    }

    private final class Rows extends RecyclerView.Adapter<Holder> {
        Rows() {
            setHasStableIds(true);
        }

        public long getItemId(int position) {
            return entries.get(position).number;
        }

        public int getItemCount() {
            return entries.size();
        }

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            var row = new OrderedSheetRow(getContext());
            row.more.setContentDescription(getContext().getString(R.string.repeater_tab_options));
            row.more.setTooltipText(row.more.getContentDescription());
            row.handle.setContentDescription(
                    getContext().getString(R.string.repeater_reorder_request));
            row.handle.setTooltipText(row.handle.getContentDescription());
            row.handle.setId(R.id.repeater_request_drag);
            return new Holder(row, row.radio, row.title, row.subtitle, row.more, row.handle);
        }

        public void onBindViewHolder(Holder holder, int position) {
            var entry = entries.get(position);
            boolean current = entry == model.get().selected();
            holder.itemView.setTag(entry.id);
            String host = "";
            try {
                host = HttpCodec.uri(entry.url).getHost();
            } catch (java.io.IOException ignored) {
            }
            ((OrderedSheetRow) holder.itemView).bind(entry.label(), host, current);
            holder.itemView.setContentDescription(
                    getContext().getString(R.string.repeater_tab_description, entry.label()));
            androidx.core.view.ViewCompat.setStateDescription(
                    holder.itemView,
                    current ? getContext().getString(R.string.repeater_current_request) : null);
            holder.itemView.setOnClickListener(
                    v -> {
                        select.accept(entry.id);
                        dismiss();
                    });
            holder.more.setOnClickListener(v -> options.accept(entry.id, holder.more));
            holder.handle.setOnTouchListener(
                    (v, event) -> {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            list.getParent().requestDisallowInterceptTouchEvent(true);
                            drag.startDrag(holder);
                        }
                        return false;
                    });
            androidx.core.view.ViewCompat.removeAccessibilityAction(
                    holder.itemView, R.id.repeater_move_before);
            androidx.core.view.ViewCompat.removeAccessibilityAction(
                    holder.itemView, R.id.repeater_move_after);
            if (position > 0)
                androidx.core.view.ViewCompat.replaceAccessibilityAction(
                        holder.itemView,
                        new androidx.core.view.accessibility.AccessibilityNodeInfoCompat
                                .AccessibilityActionCompat(
                                R.id.repeater_move_before,
                                getContext().getString(R.string.repeater_move_up)),
                        null,
                        (v, args) -> {
                            move.accept(entry.id, position - 1);
                            render();
                            return true;
                        });
            if (position < entries.size() - 1)
                androidx.core.view.ViewCompat.replaceAccessibilityAction(
                        holder.itemView,
                        new androidx.core.view.accessibility.AccessibilityNodeInfoCompat
                                .AccessibilityActionCompat(
                                R.id.repeater_move_after,
                                getContext().getString(R.string.repeater_move_down)),
                        null,
                        (v, args) -> {
                            move.accept(entry.id, position + 1);
                            render();
                            return true;
                        });
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final MaterialRadioButton radio;
        final MaterialTextView title, subtitle;
        final MaterialButton more, handle;

        Holder(
                View row,
                MaterialRadioButton radio,
                MaterialTextView title,
                MaterialTextView subtitle,
                MaterialButton more,
                MaterialButton handle) {
            super(row);
            this.radio = radio;
            this.title = title;
            this.subtitle = subtitle;
            this.more = more;
            this.handle = handle;
        }
    }
}
