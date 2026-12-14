package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.*;
import androidx.recyclerview.widget.ListAdapter;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** A lazy tree and an independent, live metadata window; full messages load only on selection. */
@android.annotation.SuppressLint("ViewConstructor")
final class SitemapView extends LinearLayout {
    interface Actions {
        void exchange(Exchange value);

        void error(String message);
    }

    private record Row(
            SitemapNode node, int depth, boolean expanded, boolean more, SitemapNode parent) {}

    private final Session session;
    private final Actions actions;
    private final SitemapStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "gingersnap-sitemap");
                        t.setDaemon(true);
                        return t;
                    });
    private final HistoryFeed feed;
    private final Consumer<HistoryStore.Change> observer;
    private final LinearLayout panes, treePane, requestsPane;
    private final RecyclerView tree, requests;
    private final TreeAdapter treeAdapter = new TreeAdapter();
    private final RequestAdapter requestAdapter = new RequestAdapter();
    private final MaterialToolbar requestHeading;
    private final MaterialTextView treeEmpty, requestEmpty;
    private final EditText search;
    private final MaterialButton removeSelection;
    private final Set<String> expanded = new HashSet<>();
    private final Map<String, Integer> limits = new HashMap<>();
    private SitemapNode selected, actionSelection;
    private String owner = "";
    private long epoch, generation;
    private boolean wide, disposed, treeLoading, dirty = true, refreshQueued;
    private Parcelable treeScroll, requestScroll;
    private androidx.appcompat.app.AlertDialog removalDialog;
    private CancellationSignal cancellation;
    private Future<?> task;

    SitemapView(Context context, Session session, Actions actions) {
        super(context);
        this.session = session;
        this.actions = actions;
        store = session.sitemapStore();
        setOrientation(VERTICAL);
        setId(R.id.sitemap_screen);
        feed =
                new HistoryFeed(
                        store::requests,
                        actions::error,
                        () ->
                                main.post(
                                        () -> {
                                            if (!disposed) renderRequests();
                                        }));
        observer =
                change ->
                        main.post(
                                () -> {
                                    if (disposed) return;
                                    feed.saved(change);
                                    if (owner.equals(change.project())) {
                                        dirty = true;
                                        if (isShown()) invalidateTree(false);
                                    }
                                });
        session.observeHistory(observer);
        panes = column();
        panes.setOrientation(HORIZONTAL);
        addView(panes, new LayoutParams(-1, 0, 1));
        treePane = column();
        requestsPane = column();
        panes.addView(treePane);
        panes.addView(requestsPane);
        LinearLayout searchRow = new LinearLayout(context);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        int inset = getResources().getDimensionPixelSize(R.dimen.tool_search_inset);
        searchRow.setPadding(inset, inset, inset, dp(8));
        MaterialCardView searchBox = surface();
        searchBox.setRadius(dp(28));
        searchBox.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerHigh));
        search = new androidx.appcompat.widget.AppCompatEditText(context);
        search.setId(R.id.sitemap_search);
        search.setSaveEnabled(false);
        search.setHint(R.string.sitemap_search);
        search.setTextSize(16);
        search.setSingleLine(true);
        search.setBackground(null);
        search.setPadding(dp(16), 0, dp(16), 0);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        searchBox.addView(search, new FrameLayout.LayoutParams(-1, -1));
        searchRow.addView(searchBox, new LayoutParams(0, dp(48), 1));
        removeSelection =
                icon(
                        R.drawable.ic_delete,
                        R.string.sitemap_remove_selected,
                        () -> {
                            if (actionSelection != null) confirmRemove(owner, actionSelection);
                        });
        removeSelection.setId(R.id.sitemap_remove);
        removeSelection.setTooltipText(getContext().getString(R.string.sitemap_remove_selected));
        removeSelection.setVisibility(GONE);
        searchRow.addView(removeSelection, new LayoutParams(dp(48), dp(48)));
        MaterialButton menu = icon(R.drawable.ic_more, R.string.sitemap_options, () -> {});
        menu.setOnClickListener(
                v -> {
                    var popup = new androidx.appcompat.widget.PopupMenu(context, menu);
                    popup.getMenu()
                            .add(R.string.sitemap_collapse)
                            .setOnMenuItemClickListener(
                                    item -> {
                                        expanded.clear();
                                        actionSelect(null);
                                        invalidateTree(true);
                                        return true;
                                    });
                    popup.getMenu()
                            .add(R.string.sitemap_refresh)
                            .setOnMenuItemClickListener(
                                    item -> {
                                        invalidateTree(true);
                                        return true;
                                    });
                    popup.show();
                });
        searchRow.addView(menu, new LayoutParams(dp(48), dp(48)));
        treePane.addView(searchRow);
        FrameLayout treeBody = new FrameLayout(context);
        treePane.addView(treeBody, new LayoutParams(-1, 0, 1));
        tree = list(R.id.sitemap_tree);
        tree.setAdapter(treeAdapter);
        treeBody.addView(tree, new FrameLayout.LayoutParams(-1, -1));
        treeEmpty = empty(R.string.sitemap_empty);
        treeBody.addView(treeEmpty, new FrameLayout.LayoutParams(-1, -1));
        search.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int st, int count, int after) {}

                    public void onTextChanged(CharSequence s, int st, int before, int count) {
                        actionSelect(null);
                        expanded.clear();
                        limits.clear();
                        invalidateTree(true);
                    }

                    public void afterTextChanged(Editable e) {}
                });
        search.setOnClickListener(v -> actionSelect(null));
        search.setOnEditorActionListener(
                (v, action, event) -> {
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                            || event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                        hideKeyboard();
                        return true;
                    }
                    return false;
                });
        requestHeading = new MaterialToolbar(context);
        requestHeading.setTitle(R.string.sitemap_requests_title);
        requestHeading.setNavigationIconTint(
                color(com.google.android.material.R.attr.colorOnSurface));
        requestHeading.setNavigationContentDescription(R.string.sitemap_back);
        requestHeading.setNavigationOnClickListener(v -> back());
        requestsPane.addView(requestHeading, new LayoutParams(-1, -2));
        requestHeading.setMinimumHeight(dp(56));
        FrameLayout requestBody = new FrameLayout(context);
        requestsPane.addView(requestBody, new LayoutParams(-1, 0, 1));
        requests = list(R.id.sitemap_requests);
        requests.setAdapter(requestAdapter);
        requestBody.addView(requests, new FrameLayout.LayoutParams(-1, -1));
        requestEmpty = empty(R.string.sitemap_select);
        requestBody.addView(requestEmpty, new FrameLayout.LayoutParams(-1, -1));
        requests.addOnScrollListener(
                new RecyclerView.OnScrollListener() {
                    @Override
                    public void onScrolled(@NonNull RecyclerView view, int dx, int dy) {
                        if (dy >= 0) prefetch();
                    }
                });
        layoutPanes();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        boolean next = MeasureSpec.getSize(widthSpec) >= dp(840);
        if (next != wide) {
            wide = next;
            layoutPanes();
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(VERTICAL);
        return layout;
    }

    private RecyclerView list(int id) {
        RecyclerView list = new RecyclerView(getContext());
        list.setId(id);
        list.setLayoutManager(new LinearLayoutManager(getContext()));
        list.setPadding(dp(12), 0, dp(12), dp(12));
        list.setClipToPadding(false);
        if (list.getItemAnimator() instanceof SimpleItemAnimator animator)
            animator.setSupportsChangeAnimations(false);
        return list;
    }

    private MaterialTextView empty(int label) {
        MaterialTextView text = text(15, false);
        text.setText(label);
        text.setGravity(Gravity.CENTER);
        text.setPadding(dp(24), dp(32), dp(24), dp(32));
        return text;
    }

    private MaterialTextView text(int size, boolean title) {
        MaterialTextView text = new MaterialTextView(getContext());
        text.setTextSize(size);
        text.setTextColor(
                color(
                        title
                                ? com.google.android.material.R.attr.colorOnSurface
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        if (title) text.setTypeface(text.getTypeface(), android.graphics.Typeface.BOLD);
        return text;
    }

    private MaterialCardView surface() {
        MaterialCardView card = new MaterialCardView(getContext());
        card.setCardElevation(0);
        card.setRadius(dp(16));
        card.setStrokeWidth(0);
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        return card;
    }

    private MaterialButton icon(int drawable, int description, Runnable action) {
        MaterialButton button =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
        button.setText("");
        button.setIconResource(drawable);
        button.setIconSize(dp(22));
        button.setIconPadding(0);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setContentDescription(getContext().getString(description));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void layoutPanes() {
        treePane.setLayoutParams(new LayoutParams(wide ? 0 : -1, -1, wide ? 0.43f : 0));
        requestsPane.setLayoutParams(new LayoutParams(wide ? 0 : -1, -1, wide ? 0.57f : 0));
        boolean showTree = selected == null || actionSelection != null;
        treePane.setVisibility(wide || showTree ? VISIBLE : GONE);
        requestsPane.setVisibility(wide || !showTree ? VISIBLE : GONE);
        if (wide) requestHeading.setNavigationIcon((android.graphics.drawable.Drawable) null);
        else requestHeading.setNavigationIcon(R.drawable.ic_back);
    }

    void refresh() {
        if (disposed) return;
        String current = session.projectId();
        boolean changed = !current.equals(owner), cleared = epoch != session.historyEpoch();
        if (changed) {
            if (removalDialog != null) removalDialog.dismiss();
            owner = current;
            actionSelect(null);
            expanded.clear();
            limits.clear();
            selected = null;
            requestHeading.setTitle(R.string.sitemap_requests_title);
            requestHeading.setSubtitle(null);
            cancelTree();
            treeAdapter.submitList(List.of());
            feed.open(owner, new HistoryStore.Page(List.of(), false, 0, 0, null));
            search.setText("");
            layoutPanes();
            dirty = true;
        }
        if (cleared) {
            epoch = session.historyEpoch();
            dirty = true;
            feed.reload();
        }
        if (isShown() && dirty && !treeLoading && !refreshQueued) invalidateTree(false);
    }

    private final Runnable refreshTree =
            () -> {
                refreshQueued = false;
                if (treeLoading) return;
                loadTree();
            };

    private void invalidateTree(boolean immediate) {
        if (disposed) return;
        dirty = true;
        if (immediate) {
            cancelTree();
            main.removeCallbacks(refreshTree);
            refreshQueued = false;
            loadTree();
        } else if (!refreshQueued && !treeLoading) {
            refreshQueued = true;
            main.postDelayed(refreshTree, 250);
        }
    }

    private void cancelTree() {
        generation++;
        if (cancellation != null) cancellation.cancel();
        if (task != null) task.cancel(false);
        treeLoading = false;
    }

    private void loadTree() {
        if (owner.isEmpty() || disposed) return;
        dirty = false;
        treeLoading = true;
        long ticket = ++generation;
        String project = owner, term = search.getText().toString().trim();
        Set<String> opened = Set.copyOf(expanded);
        Map<String, Integer> sizes = Map.copyOf(limits);
        CancellationSignal signal = new CancellationSignal();
        cancellation = signal;
        task =
                reader.submit(
                        () -> {
                            try {
                                List<Row> rows = new ArrayList<>();
                                append(rows, project, null, term, 0, opened, sizes, signal);
                                main.post(
                                        () -> {
                                            if (disposed
                                                    || ticket != generation
                                                    || !project.equals(session.projectId())) return;
                                            treeLoading = false;
                                            treeAdapter.submitList(
                                                    List.copyOf(rows),
                                                    () -> {
                                                        if (actionSelection != null
                                                                && rows.stream()
                                                                        .noneMatch(
                                                                                row ->
                                                                                        row.node()
                                                                                                        != null
                                                                                                && row.node()
                                                                                                        .key()
                                                                                                        .equals(
                                                                                                                actionSelection
                                                                                                                        .key())))
                                                            actionSelect(null);
                                                        if (treeScroll != null) {
                                                            tree.getLayoutManager()
                                                                    .onRestoreInstanceState(
                                                                            treeScroll);
                                                            treeScroll = null;
                                                        }
                                                    });
                                            treeEmpty.setVisibility(
                                                    rows.isEmpty() ? VISIBLE : GONE);
                                            treeEmpty.setText(
                                                    term.isEmpty()
                                                            ? R.string.sitemap_empty
                                                            : R.string.sitemap_no_domains);
                                            if (dirty && isShown()) invalidateTree(false);
                                        });
                            } catch (OperationCanceledException ignored) {
                            } catch (Exception failure) {
                                main.post(
                                        () -> {
                                            if (disposed || ticket != generation) return;
                                            treeLoading = false;
                                            actions.error(
                                                    getContext().getString(R.string.sitemap_error)
                                                            + ": "
                                                            + failure.getMessage());
                                        });
                            }
                        });
    }

    private void append(
            List<Row> rows,
            String project,
            SitemapNode parent,
            String term,
            int depth,
            Set<String> opened,
            Map<String, Integer> sizes,
            CancellationSignal signal) {
        signal.throwIfCanceled();
        String key = parent == null ? "" : parent.key();
        var page =
                store.nodes(
                        project,
                        parent,
                        term,
                        "",
                        sizes.getOrDefault(key, SitemapStore.PAGE_SIZE),
                        signal);
        for (SitemapNode node : page.nodes()) {
            boolean open = opened.contains(node.key());
            rows.add(new Row(node, depth, open, false, parent));
            if (open && node.branch())
                append(rows, project, node, term, depth + 1, opened, sizes, signal);
        }
        if (page.more()) rows.add(new Row(null, depth, false, true, parent));
    }

    private void actionSelect(SitemapNode node) {
        actionSelection = node;
        removeSelection.setVisibility(node == null ? GONE : VISIBLE);
        removeSelection.setContentDescription(
                getContext().getString(R.string.sitemap_remove_selected)
                        + (node == null ? "" : " · " + node.origin() + node.path()));
        treeAdapter.notifyItemRangeChanged(0, treeAdapter.getItemCount());
        layoutPanes();
    }

    private void activate(SitemapNode node) {
        if (actionSelection == null) select(node);
        else actionSelect(actionSelection.key().equals(node.key()) ? null : node);
    }

    private void confirmRemove(String project, SitemapNode node) {
        if (removalDialog != null) removalDialog.dismiss();
        var dialog =
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.sitemap_remove_title)
                        .setMessage(
                                getContext()
                                        .getString(
                                                R.string.sitemap_remove_message,
                                                node.origin() + node.path()))
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(R.string.sitemap_remove, null)
                        .create();
        removalDialog = dialog;
        dialog.setOnDismissListener(
                d -> {
                    if (removalDialog == dialog) removalDialog = null;
                });
        dialog.show();
        dialog.getButton(-1)
                .setOnClickListener(
                        v -> {
                            if (!project.equals(session.projectId())) {
                                dialog.dismiss();
                                return;
                            }
                            dialog.setCancelable(false);
                            dialog.getButton(-1).setEnabled(false);
                            dialog.getButton(-2).setEnabled(false);
                            session.removeSitemap(project, node)
                                    .whenComplete(
                                            (removed, failure) ->
                                                    main.post(
                                                            () -> {
                                                                dialog.dismiss();
                                                                if (disposed
                                                                        || !project.equals(
                                                                                session
                                                                                        .projectId()))
                                                                    return;
                                                                if (failure != null) {
                                                                    actions.error(
                                                                            getContext()
                                                                                    .getString(
                                                                                            R.string
                                                                                                    .sitemap_remove_failed));
                                                                    return;
                                                                }
                                                                boolean removesSelection =
                                                                        selected != null
                                                                                && selected.origin()
                                                                                        .equals(
                                                                                                node
                                                                                                        .origin())
                                                                                && (node.path()
                                                                                                .isEmpty()
                                                                                        || node
                                                                                                        .branch()
                                                                                                && selected.path()
                                                                                                        .startsWith(
                                                                                                                node
                                                                                                                        .path())
                                                                                        || selected.path()
                                                                                                .equals(
                                                                                                        node
                                                                                                                .path()));
                                                                if (removesSelection) {
                                                                    selected = null;
                                                                    requestHeading.setTitle(
                                                                            R.string
                                                                                    .sitemap_requests_title);
                                                                    requestHeading.setSubtitle(
                                                                            null);
                                                                    layoutPanes();
                                                                    renderRequests();
                                                                }
                                                                actionSelect(null);
                                                                refresh();
                                                                invalidateTree(true);
                                                            }));
                        });
    }

    private void select(SitemapNode node) {
        selected = node;
        hideKeyboard();
        requestHeading.setTitle(node.path().isEmpty() ? node.origin() : node.path());
        requestHeading.setSubtitle(node.path().isEmpty() ? null : node.origin());
        feed.setQuery(node.query());
        requests.scrollToPosition(0);
        layoutPanes();
        treeAdapter.notifyItemRangeChanged(0, treeAdapter.getItemCount());
        renderRequests();
    }

    boolean back() {
        if (actionSelection != null) {
            actionSelect(null);
            return true;
        }
        if (!wide && selected != null) {
            selected = null;
            requestHeading.setTitle(R.string.sitemap_requests_title);
            requestHeading.setSubtitle(null);
            treeAdapter.notifyItemRangeChanged(0, treeAdapter.getItemCount());
            layoutPanes();
            renderRequests();
            return true;
        }
        return false;
    }

    void scrollToTop() {
        (treePane.getVisibility() == VISIBLE ? tree : requests).scrollToPosition(0);
    }

    private void renderRequests() {
        if (disposed) return;
        var snapshot = feed.snapshot();
        requestAdapter.submitList(
                selected == null ? List.of() : snapshot.items(),
                () -> {
                    if (requestScroll != null && !snapshot.items().isEmpty()) {
                        requests.getLayoutManager().onRestoreInstanceState(requestScroll);
                        requestScroll = null;
                    }
                    prefetch();
                });
        requestEmpty.setVisibility(selected == null || snapshot.items().isEmpty() ? VISIBLE : GONE);
        requestEmpty.setText(
                selected == null
                        ? R.string.sitemap_select
                        : snapshot.loading()
                                ? R.string.projects_loading
                                : R.string.sitemap_no_requests);
    }

    private void prefetch() {
        if (selected != null
                && requests.isShown()
                && requestAdapter.getItemCount() > 0
                && ((LinearLayoutManager) requests.getLayoutManager()).findLastVisibleItemPosition()
                        >= requestAdapter.getItemCount() - 15) feed.loadMore();
    }

    void saveUi(Bundle state) {
        state.putString("sitemap_owner", owner);
        state.putString("sitemap_search", search.getText().toString());
        state.putStringArrayList("sitemap_expanded", new ArrayList<>(expanded));
        Bundle sizes = new Bundle();
        limits.forEach(sizes::putInt);
        state.putBundle("sitemap_limits", sizes);
        state.putParcelable("sitemap_tree_scroll", tree.getLayoutManager().onSaveInstanceState());
        state.putParcelable(
                "sitemap_request_scroll", requests.getLayoutManager().onSaveInstanceState());
        if (actionSelection != null) {
            state.putString("sitemap_action_origin", actionSelection.origin());
            state.putString("sitemap_action_path", actionSelection.path());
            state.putBoolean("sitemap_action_branch", actionSelection.branch());
        }
        if (selected != null) {
            state.putString("sitemap_origin", selected.origin());
            state.putString("sitemap_path", selected.path());
            state.putBoolean("sitemap_branch", selected.branch());
        }
    }

    @SuppressWarnings("deprecation")
    void restoreUi(Bundle state) {
        if (state == null || !session.projectId().equals(state.getString("sitemap_owner"))) return;
        refresh();
        search.setText(state.getString("sitemap_search", ""));
        var opened = state.getStringArrayList("sitemap_expanded");
        if (opened != null) expanded.addAll(opened);
        Bundle sizes = state.getBundle("sitemap_limits");
        if (sizes != null)
            for (String key : sizes.keySet())
                limits.put(key, Math.max(SitemapStore.PAGE_SIZE, sizes.getInt(key)));
        String origin = state.getString("sitemap_origin");
        if (origin != null)
            select(
                    new SitemapNode(
                            origin,
                            state.getString("sitemap_path", ""),
                            state.getBoolean("sitemap_branch"),
                            0));
        String actionOrigin = state.getString("sitemap_action_origin");
        if (actionOrigin != null)
            actionSelect(
                    new SitemapNode(
                            actionOrigin,
                            state.getString("sitemap_action_path", ""),
                            state.getBoolean("sitemap_action_branch"),
                            0));
        treeScroll = state.getParcelable("sitemap_tree_scroll");
        requestScroll = state.getParcelable("sitemap_request_scroll");
        invalidateTree(true);
    }

    void dispose() {
        disposed = true;
        if (removalDialog != null) removalDialog.dismiss();
        session.removeHistoryObserver(observer);
        cancelTree();
        main.removeCallbacksAndMessages(null);
        feed.close();
        reader.shutdownNow();
    }

    private void hideKeyboard() {
        search.clearFocus();
        getContext()
                .getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(getWindowToken(), 0);
    }

    private String rowKey(Row row) {
        return row.more()
                ? "more:" + (row.parent() == null ? "" : row.parent().key())
                : row.node().key();
    }

    private final class TreeAdapter extends ListAdapter<Row, TreeHolder> {
        TreeAdapter() {
            super(
                    new DiffUtil.ItemCallback<Row>() {
                        public boolean areItemsTheSame(@NonNull Row a, @NonNull Row b) {
                            return rowKey(a).equals(rowKey(b));
                        }

                        public boolean areContentsTheSame(@NonNull Row a, @NonNull Row b) {
                            return a.equals(b);
                        }
                    });
        }

        @NonNull
        public TreeHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            MaterialCardView card = surface();
            LinearLayout row = new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(64));
            MaterialButton expand = icon(R.drawable.ic_down, R.string.sitemap_expand, () -> {});
            row.addView(expand, new LayoutParams(dp(48), dp(48)));
            ImageView symbol = new ImageView(getContext());
            symbol.setImageTintList(
                    ColorStateList.valueOf(
                            color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
            LayoutParams symbolParams = new LayoutParams(dp(22), dp(22));
            symbolParams.rightMargin = dp(12);
            row.addView(symbol, symbolParams);
            MaterialTextView title = text(14, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(title, new LayoutParams(0, -2, 1));
            MaterialTextView count = text(12, false);
            count.setPadding(dp(8), 0, dp(12), 0);
            row.addView(count);
            card.addView(row);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.bottomMargin = dp(3);
            card.setLayoutParams(params);
            return new TreeHolder(card, row, expand, symbol, title, count);
        }

        public void onBindViewHolder(@NonNull TreeHolder holder, int position) {
            Row row = getItem(position);
            holder.row.setPadding(dp(Math.min(80, row.depth() * 16)), 0, 0, 0);
            holder.itemView.setTag(rowKey(row));
            holder.itemView.setOnLongClickListener(null);
            holder.card.setStrokeWidth(0);
            holder.itemView.setSelected(false);
            if (row.more()) {
                holder.title.setText(R.string.sitemap_load_more);
                holder.count.setText("");
                holder.symbol.setVisibility(GONE);
                holder.expand.setVisibility(INVISIBLE);
                holder.itemView.setOnClickListener(
                        v -> {
                            String key = row.parent() == null ? "" : row.parent().key();
                            limits.put(
                                    key,
                                    limits.getOrDefault(key, SitemapStore.PAGE_SIZE)
                                            + SitemapStore.PAGE_SIZE);
                            invalidateTree(true);
                        });
                holder.card.setCardBackgroundColor(
                        color(com.google.android.material.R.attr.colorSurfaceContainerLow));
                return;
            }
            SitemapNode node = row.node();
            boolean chosen = actionSelection != null && actionSelection.key().equals(node.key());
            holder.itemView.setSelected(chosen);
            holder.card.setStrokeWidth(chosen ? dp(2) : 0);
            holder.card.setStrokeColor(color(androidx.appcompat.R.attr.colorPrimary));
            holder.itemView.setOnLongClickListener(
                    v -> {
                        hideKeyboard();
                        actionSelect(node);
                        return true;
                    });
            holder.title.setText(node.label());
            holder.count.setText(Long.toString(node.requests()));
            holder.symbol.setVisibility(VISIBLE);
            holder.symbol.setImageResource(
                    node.path().isEmpty()
                            ? (node.origin().startsWith("https:")
                                    ? R.drawable.ic_lock
                                    : R.drawable.ic_browser)
                            : node.branch() ? R.drawable.ic_folder : R.drawable.ic_document);
            holder.expand.setTag("expand:" + node.key());
            holder.expand.setVisibility(node.branch() ? VISIBLE : INVISIBLE);
            holder.expand.setRotation(row.expanded() ? 0 : -90);
            holder.expand.setContentDescription(
                    getContext()
                                    .getString(
                                            row.expanded()
                                                    ? R.string.sitemap_collapse_node
                                                    : R.string.sitemap_expand)
                            + " "
                            + node.label());
            holder.expand.setOnClickListener(
                    v -> {
                        if (!expanded.add(node.key())) expanded.remove(node.key());
                        invalidateTree(true);
                    });
            holder.itemView.setOnClickListener(v -> activate(node));
            holder.card.setCardBackgroundColor(
                    color(
                            chosen || selected != null && selected.key().equals(node.key())
                                    ? com.google.android.material.R.attr.colorPrimaryContainer
                                    : com.google.android.material.R.attr.colorSurfaceContainerLow));
        }
    }

    private static final class TreeHolder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final LinearLayout row;
        final MaterialButton expand;
        final ImageView symbol;
        final MaterialTextView title, count;

        TreeHolder(
                MaterialCardView card,
                LinearLayout row,
                MaterialButton expand,
                ImageView symbol,
                MaterialTextView title,
                MaterialTextView count) {
            super(card);
            this.card = card;
            this.row = row;
            this.expand = expand;
            this.symbol = symbol;
            this.title = title;
            this.count = count;
        }
    }

    private final class RequestAdapter extends ListAdapter<Exchange, RequestHolder> {
        RequestAdapter() {
            super(
                    new DiffUtil.ItemCallback<Exchange>() {
                        public boolean areItemsTheSame(@NonNull Exchange a, @NonNull Exchange b) {
                            return a.id().equals(b.id());
                        }

                        public boolean areContentsTheSame(
                                @NonNull Exchange a, @NonNull Exchange b) {
                            return a.equals(b);
                        }
                    });
        }

        @NonNull
        public RequestHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            MaterialCardView card = surface();
            LinearLayout content = column();
            content.setPadding(dp(16), dp(14), dp(16), dp(14));
            MaterialTextView title = text(14, true), path = text(14, false), meta = text(12, false);
            path.setMaxLines(2);
            path.setEllipsize(TextUtils.TruncateAt.END);
            content.addView(title);
            LayoutParams spacing = new LayoutParams(-1, -2);
            spacing.topMargin = dp(6);
            content.addView(path, spacing);
            LayoutParams metaParams = new LayoutParams(-1, -2);
            metaParams.topMargin = dp(6);
            content.addView(meta, metaParams);
            card.addView(content);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.bottomMargin = dp(4);
            card.setLayoutParams(params);
            return new RequestHolder(card, title, path, meta);
        }

        public void onBindViewHolder(@NonNull RequestHolder holder, int position) {
            Exchange value = getItem(position);
            holder.itemView.setTag("sitemap-request:" + value.id());
            holder.title.setText(
                    getContext()
                            .getString(
                                    R.string.sitemap_request_title,
                                    value.sequenceNumber(),
                                    value.request().method(),
                                    value.response() == null
                                            ? value.state()
                                            : value.response().status()));
            String query = HistoryQuery.query(value);
            String path = HistoryQuery.path(value);
            holder.path.setText(query.isEmpty() ? path : path + "?" + query);
            String duration =
                    getContext()
                            .getString(
                                    R.string.sitemap_duration, value.source(), value.durationMs());
            holder.meta.setText(
                    value.responseBytes() < 0
                            ? duration
                            : getContext()
                                    .getString(
                                            R.string.sitemap_with_size,
                                            duration,
                                            android.text.format.Formatter.formatShortFileSize(
                                                    getContext(), value.responseBytes())));
            holder.itemView.setOnClickListener(
                    v -> {
                        String project = owner;
                        session.exchange(project, value.id())
                                .whenComplete(
                                        (full, error) ->
                                                main.post(
                                                        () -> {
                                                            if (disposed
                                                                    || !project.equals(
                                                                            session.projectId()))
                                                                return;
                                                            if (error != null)
                                                                actions.error(
                                                                        error.getCause() == null
                                                                                ? error.getMessage()
                                                                                : error.getCause()
                                                                                        .getMessage());
                                                            else actions.exchange(full);
                                                        }));
                    });
        }
    }

    private static final class RequestHolder extends RecyclerView.ViewHolder {
        final MaterialTextView title, path, meta;

        RequestHolder(
                View view, MaterialTextView title, MaterialTextView path, MaterialTextView meta) {
            super(view);
            this.title = title;
            this.path = path;
            this.meta = meta;
        }
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
