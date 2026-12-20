package io.frankheat.gingersnap;

import android.content.Context;
import android.text.TextUtils;
import android.view.ViewGroup;
import androidx.recyclerview.widget.*;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.ProxyEngine.Pending;

/** Only presentation data crosses into the list. Selection is by message key, never position. */
final class InterceptQueueSheet extends BottomSheetDialog {
    private record Row(String key, String title, String detail, boolean selected) {}

    private final OrderedSheetPanel panel;
    private final Rows rows = new Rows();
    private final Consumer<String> select;

    InterceptQueueSheet(Context context, Consumer<String> select) {
        super(context);
        this.select = select;
        panel =
                new OrderedSheetPanel(
                        context,
                        context.getString(R.string.editor_queue),
                        context.getString(R.string.ui_close),
                        this::dismiss,
                        R.id.intercept_queue_list);
        panel.list.setAdapter(rows);
        panel.install(this, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    void render(List<Pending> pending, String selected) {
        var items = new ArrayList<Row>(pending.size());
        for (var item : pending) {
            var request = item.exchange().request();
            String stage =
                    getContext()
                            .getString(
                                    item.responseStage()
                                            ? R.string.ui_response
                                            : R.string.ui_request);
            String title = item.number() + " · " + stage + " · " + HttpCodec.host(request.uri());
            String detail = request.method() + " " + HistoryQuery.path(item.exchange());
            String key = item.key();
            items.add(new Row(key, title, detail, key.equals(selected)));
        }
        rows.submitList(items);
    }

    @Override
    public void show() {
        super.show();
        panel.expand(this);
        for (int i = 0; i < rows.getItemCount(); i++)
            if (rows.getCurrentList().get(i).selected()) {
                panel.revealSelection(i);
                break;
            }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        Holder(SheetChoiceRow row) {
            super(row);
            row.title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.subtitle.setTextSize(14);
            row.subtitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.setPaddingRelative(
                    row.getPaddingStart(), row.getPaddingTop(), row.dp(16), row.getPaddingBottom());
        }
    }

    private final class Rows extends ListAdapter<Row, Holder> {
        Rows() {
            super(
                    new DiffUtil.ItemCallback<>() {
                        public boolean areItemsTheSame(Row a, Row b) {
                            return a.key().equals(b.key());
                        }

                        public boolean areContentsTheSame(Row a, Row b) {
                            return a.equals(b);
                        }
                    });
        }

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            return new Holder(new SheetChoiceRow(parent.getContext()));
        }

        public void onBindViewHolder(Holder holder, int position) {
            Row item = getItem(position);
            var row = (SheetChoiceRow) holder.itemView;
            row.bind(item.title(), item.detail(), item.selected());
            row.setSelected(item.selected());
            row.setOnClickListener(
                    v -> {
                        if (!isShowing()) return;
                        dismiss();
                        select.accept(item.key());
                    });
        }
    }
}
