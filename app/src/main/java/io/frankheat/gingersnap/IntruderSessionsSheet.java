package io.frankheat.gingersnap;

import android.content.Context;
import android.text.TextUtils;
import android.view.*;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.recyclerview.widget.*;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.IntStream;

final class IntruderSessionsSheet extends BottomSheetDialog {
    private final OrderedSheetPanel panel;
    private final String selected;
    private final List<IntruderStore.Tab> tabs;
    private final Consumer<List<IntruderStore.Tab>> reorder;
    private final ItemTouchHelper drag;
    private int dragStart = RecyclerView.NO_POSITION, dragPosition;
    private boolean dropped;
    private final BiConsumer<IntruderStore.Tab, View> options;

    IntruderSessionsSheet(
            Context context,
            IntruderManager manager,
            List<IntruderStore.Tab> tabs,
            String selected,
            IntruderSpec active,
            Consumer<List<IntruderStore.Tab>> reorder,
            BiConsumer<IntruderStore.Tab, View> options,
            Consumer<String> select) {
        super(context);
        panel =
                new OrderedSheetPanel(
                        context,
                        context.getString(R.string.intruder_sessions),
                        context.getString(R.string.ui_close),
                        this::dismiss,
                        R.id.intruder_sessions_list);
        this.options = options;
        panel.addCreateAction(
                this, View.NO_ID, R.string.intruder_new_session, () -> select.accept(null));
        this.selected = selected;
        this.tabs = new ArrayList<>(tabs);
        this.reorder = reorder;
        String current = IntruderSpec.preview(active.url(), active.template());
        panel.list.setAdapter(new Rows(manager, current, select));
        drag = new ItemTouchHelper(new Ordering());
        drag.attachToRecyclerView(panel.list);
        panel.install(this);
    }

    @Override
    public void show() {
        super.show();
        panel.expand(this);
        panel.revealSelection(
                IntStream.range(0, tabs.size())
                        .filter(i -> tabs.get(i).id().equals(selected))
                        .findFirst()
                        .orElse(-1));
    }

    @Override
    protected void onStop() {
        dragStart = RecyclerView.NO_POSITION;
        drag.attachToRecyclerView(null);
        panel.list.setAdapter(null);
        super.onStop();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (dragStart != RecyclerView.NO_POSITION
                && event.getActionMasked() == MotionEvent.ACTION_UP) {
            var bounds = new android.graphics.Rect();
            dropped =
                    panel.list.getGlobalVisibleRect(bounds)
                            && bounds.contains((int) event.getX(), (int) event.getY());
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean move(int from, int to) {
        if (from < 0 || from == to || to < 0 || to >= tabs.size()) return false;
        tabs.add(to, tabs.remove(from));
        panel.list.getAdapter().notifyItemMoved(from, to);
        if (dragStart == RecyclerView.NO_POSITION) saveOrder();
        else dragPosition = to;
        return true;
    }

    private void saveOrder() {
        reorder.accept(List.copyOf(tabs));
        panel.list.getAdapter().notifyItemRangeChanged(0, tabs.size(), "positions");
    }

    private final class Ordering extends ItemTouchHelper.SimpleCallback {
        Ordering() {
            super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
        }

        @Override
        public void onSelectedChanged(RecyclerView.ViewHolder holder, int state) {
            super.onSelectedChanged(holder, state);
            if (state == ItemTouchHelper.ACTION_STATE_DRAG) {
                dragStart = dragPosition = holder.getBindingAdapterPosition();
                dropped = false;
                holder.itemView.setPressed(false);
            } else if (dragStart != RecyclerView.NO_POSITION) {
                if (dragPosition != dragStart) {
                    if (dropped) saveOrder();
                    else move(dragPosition, dragStart);
                }
                dragStart = RecyclerView.NO_POSITION;
            }
        }

        public boolean onMove(
                RecyclerView list, RecyclerView.ViewHolder source, RecyclerView.ViewHolder target) {
            return move(source.getBindingAdapterPosition(), target.getBindingAdapterPosition());
        }

        public void onSwiped(RecyclerView.ViewHolder holder, int direction) {}
    }

    private final class Rows extends RecyclerView.Adapter<Holder> {
        private final IntruderManager manager;
        private final String current;
        private final Consumer<String> select;

        Rows(IntruderManager manager, String current, Consumer<String> select) {
            setHasStableIds(true);
            this.manager = manager;
            this.current = current;
            this.select = select;
        }

        public long getItemId(int position) {
            return tabs.get(position).number();
        }

        public int getItemCount() {
            return tabs.size();
        }

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            var row = new OrderedSheetRow(parent.getContext());
            var holder = new Holder(row);
            row.bindDrag(panel.list, holder, drag, R.id.intruder_drag, R.string.intruder_reorder);
            return holder;
        }

        public void onBindViewHolder(Holder holder, int position) {
            var tab = tabs.get(position);
            var row = (OrderedSheetRow) holder.itemView;
            row.setTag(tab.id());
            bindMoves(holder);
            boolean checked = tab.id().equals(selected);
            row.bind(tab.label(), checked ? current : "", checked);
            row.setSelected(checked);
            row.more.setContentDescription(
                    getContext().getString(R.string.intruder_session_actions, tab.label()));
            row.more.setTooltipText(row.more.getContentDescription());
            row.more.setOnClickListener(
                    v -> {
                        if (isShowing()) options.accept(tab, v);
                    });
            row.setOnClickListener(
                    v -> {
                        if (!isShowing()) return;
                        dismiss();
                        select.accept(tab.id());
                    });
            holder.cancel();
            if (checked) return;
            var preview = manager.preview(tab);
            holder.preview = preview;
            preview.whenCompleteAsync(
                    (detail, error) -> {
                        if (isShowing() && holder.preview == preview)
                            row.bind(tab.label(), detail, false);
                    },
                    ContextCompat.getMainExecutor(getContext()));
        }

        @Override
        public void onBindViewHolder(Holder holder, int position, List<Object> payloads) {
            if (payloads.isEmpty()) onBindViewHolder(holder, position);
            else bindMoves(holder);
        }

        private void bindMoves(Holder holder) {
            int position = holder.getBindingAdapterPosition();
            moveAction(holder, R.id.intruder_move_up, R.string.intruder_move_up, -1, position > 0);
            moveAction(
                    holder,
                    R.id.intruder_move_down,
                    R.string.intruder_move_down,
                    1,
                    position < tabs.size() - 1);
        }

        private void moveAction(Holder holder, int id, int label, int delta, boolean enabled) {
            ViewCompat.removeAccessibilityAction(holder.itemView, id);
            if (enabled)
                ViewCompat.replaceAccessibilityAction(
                        holder.itemView,
                        new AccessibilityActionCompat(id, getContext().getString(label)),
                        null,
                        (view, args) -> {
                            int from = holder.getBindingAdapterPosition();
                            return dragStart == RecyclerView.NO_POSITION
                                    && move(from, from + delta);
                        });
        }

        public void onViewRecycled(Holder holder) {
            holder.cancel();
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        CompletableFuture<String> preview;

        Holder(SheetChoiceRow row) {
            super(row);
            row.subtitle.setTextSize(14);
            row.subtitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        }

        void cancel() {
            if (preview != null) preview.cancel(false);
            preview = null;
        }
    }
}
