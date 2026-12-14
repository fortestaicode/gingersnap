package io.frankheat.gingersnap;

import android.content.*;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;

@android.annotation.SuppressLint("ViewConstructor")
final class DownloadsView extends LinearLayout {
    interface Actions {
        void save(DownloadStore.Item item);

        void message(String text);
    }

    private final DownloadController controller;
    private final Actions actions;
    private final RecyclerView list;
    private final MaterialTextView empty;
    private final Adapter adapter = new Adapter();
    private List<DownloadStore.Item> items = List.of();
    private final Runnable observer = this::refresh;

    DownloadsView(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        controller = DownloadController.get(context);
        setOrientation(VERTICAL);
        setId(R.id.downloads_screen);
        MaterialTextView help =
                text(
                        "Files are stored in Gingersnap. Use Save a copy to choose a device folder.",
                        13);
        help.setPadding(dp(16), dp(8), dp(16), dp(12));
        addView(help);
        FrameLayout frame = new FrameLayout(context);
        addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        list = new RecyclerView(context);
        list.setId(R.id.downloads_list);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(adapter);
        list.setItemAnimator(null);
        frame.addView(list);
        empty = text("No downloads yet", 18);
        empty.setGravity(Gravity.CENTER);
        frame.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        empty.setVisibility(VISIBLE);
        refresh();
    }

    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        controller.observe(observer);
        refresh();
    }

    protected void onDetachedFromWindow() {
        controller.remove(observer);
        super.onDetachedFromWindow();
    }

    private void refresh() {
        List<DownloadStore.Item> before = items, next = controller.items();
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
        items = next;
        changes.dispatchUpdatesTo(adapter);
        empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
    }

    private void options(View anchor, DownloadStore.Item item) {
        androidx.appcompat.widget.PopupMenu menu =
                new androidx.appcompat.widget.PopupMenu(getContext(), anchor);
        if (item.active()) menu.getMenu().add("Cancel");
        else if (item.state().equals("Completed")) {
            menu.getMenu().add("Open");
            menu.getMenu().add("Share");
            menu.getMenu().add("Save a copy");
        } else menu.getMenu().add("Retry");
        menu.getMenu().add("Delete");
        menu.setOnMenuItemClickListener(
                action -> {
                    switch (action.getTitle().toString()) {
                        case "Cancel" -> controller.cancel(item.id());
                        case "Retry" -> {
                            try {
                                controller.retry(item.id());
                                actions.message("Download queued");
                            } catch (Exception e) {
                                actions.message(e.getMessage());
                            }
                        }
                        case "Open" -> open(item, false);
                        case "Share" -> open(item, true);
                        case "Save a copy" -> actions.save(item);
                        case "Delete" ->
                                new MaterialAlertDialogBuilder(getContext())
                                        .setTitle("Delete download?")
                                        .setMessage(
                                                "Delete “"
                                                        + item.name()
                                                        + "” and its file from Gingersnap? Copies already saved elsewhere will remain.")
                                        .setNegativeButton(R.string.ui_cancel, null)
                                        .setPositiveButton(
                                                "Delete",
                                                (d, w) ->
                                                        Session.get(getContext())
                                                                .io
                                                                .execute(
                                                                        () ->
                                                                                controller.delete(
                                                                                        item.id())))
                                        .show();
                    }
                    return true;
                });
        menu.show();
    }

    private void open(DownloadStore.Item item, boolean share) {
        try {
            var uri = controller.uriFor(item);
            Intent intent = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW);
            if (share) {
                intent.setType(item.mime());
                intent.putExtra(Intent.EXTRA_STREAM, uri);
                intent.putExtra(Intent.EXTRA_TITLE, item.name());
            } else intent.setDataAndType(uri, item.mime());
            intent.setClipData(ClipData.newRawUri(item.name(), uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getContext()
                    .startActivity(share ? Intent.createChooser(intent, "Share download") : intent);
        } catch (ActivityNotFoundException e) {
            actions.message("No app can open this file. Use Save a copy or Share.");
        } catch (Exception e) {
            actions.message(e.getMessage());
        }
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        public int getItemCount() {
            return items.size();
        }

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            MaterialCardView card = new MaterialCardView(getContext());
            card.setCardElevation(0);
            card.setRadius(dp(16));
            card.setStrokeWidth(dp(1));
            card.setStrokeColor(color(com.google.android.material.R.attr.colorOutlineVariant));
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.setMargins(dp(12), dp(6), dp(12), dp(6));
            card.setLayoutParams(params);
            LinearLayout body = new LinearLayout(getContext());
            body.setPadding(dp(16), dp(12), dp(8), dp(12));
            body.setOrientation(VERTICAL);
            card.addView(body);
            LinearLayout row = new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout labels = new LinearLayout(getContext());
            labels.setOrientation(VERTICAL);
            MaterialTextView name = text("", 16);
            name.setTypeface(name.getTypeface(), android.graphics.Typeface.BOLD);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            MaterialTextView status = text("", 13);
            labels.addView(name);
            labels.addView(status);
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            MaterialButton more =
                    new MaterialButton(
                            getContext(),
                            null,
                            com.google.android.material.R.attr.materialButtonOutlinedStyle);
            more.setText("");
            more.setIconResource(R.drawable.ic_more);
            more.setIconPadding(0);
            more.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
            more.setMinWidth(0);
            more.setPadding(dp(12), 0, dp(12), 0);
            row.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
            body.addView(row);
            LinearProgressIndicator progress = new LinearProgressIndicator(getContext());
            body.addView(progress, new LinearLayout.LayoutParams(-1, dp(4)));
            MaterialTextView error = text("", 13);
            error.setTextColor(color(androidx.appcompat.R.attr.colorError));
            body.addView(error);
            return new Holder(card, name, status, more, progress, error);
        }

        public void onBindViewHolder(Holder h, int position) {
            var item = items.get(position);
            h.name.setText(item.name());
            String size =
                    bytes(item.received()) + (item.total() >= 0 ? " / " + bytes(item.total()) : "");
            h.status.setText(
                    getContext().getString(R.string.status_with_detail, item.state(), size));
            h.more.setContentDescription("Download options: " + item.name());
            h.more.setTag("download:" + item.id());
            h.more.setOnClickListener(v -> options(h.more, item));
            h.itemView.setOnClickListener(
                    v -> {
                        if (item.state().equals("Completed")) open(item, false);
                        else options(h.more, item);
                    });
            h.error.setText(item.error());
            h.error.setVisibility(item.error().isBlank() ? GONE : VISIBLE);
            h.progress.setVisibility(item.active() ? VISIBLE : GONE);
            if (item.active()) {
                boolean unknown =
                        item.total() <= 0
                                || item.state().equals("Connecting")
                                || item.state().equals("Queued");
                h.progress.setIndeterminate(unknown);
                if (!unknown) {
                    h.progress.setMax(10000);
                    h.progress.setProgressCompat(
                            (int) Math.min(10000, item.received() * 10000 / item.total()), false);
                }
            }
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final MaterialTextView name, status, error;
        final MaterialButton more;
        final LinearProgressIndicator progress;

        Holder(
                View view,
                MaterialTextView name,
                MaterialTextView status,
                MaterialButton more,
                LinearProgressIndicator progress,
                MaterialTextView error) {
            super(view);
            this.name = name;
            this.status = status;
            this.more = more;
            this.progress = progress;
            this.error = error;
        }
    }

    private String bytes(long count) {
        return count < 1024
                ? count + " B"
                : count < 1024 * 1024
                        ? String.format(Locale.ENGLISH, "%.1f KiB", count / 1024.0)
                        : String.format(Locale.ENGLISH, "%.1f MiB", count / (1024.0 * 1024));
    }

    private MaterialTextView text(String value, int size) {
        MaterialTextView t = new MaterialTextView(getContext());
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        t.setPadding(0, dp(3), 0, dp(3));
        return t;
    }

    private int color(int attr) {
        return MaterialColors.getColor(getContext(), attr, "Material theme required");
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
