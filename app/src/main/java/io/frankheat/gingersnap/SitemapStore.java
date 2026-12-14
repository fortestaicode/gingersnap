package io.frankheat.gingersnap;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.net.URI;
import java.util.*;

/** Lazy, indexed metadata queries. Never scans headers or opens message body files. */
final class SitemapStore {
    static final int PAGE_SIZE = 100;

    record Page(List<SitemapNode> nodes, boolean more) {}

    private final HistoryStore store;

    SitemapStore(HistoryStore store) {
        this.store = store;
    }

    static void create(SQLiteDatabase db) {
        Set<String> columns = new HashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(history)", null)) {
            while (c.moveToNext()) columns.add(c.getString(1));
        }
        if (!columns.contains("origin"))
            db.execSQL("ALTER TABLE history ADD COLUMN origin TEXT NOT NULL DEFAULT ''");
        if (!columns.contains("sitemap_visible"))
            db.execSQL("ALTER TABLE history ADD COLUMN sitemap_visible INTEGER NOT NULL DEFAULT 1");
        try (Cursor c = db.rawQuery("SELECT id,url FROM history", null)) {
            while (c.moveToNext())
                try {
                    ContentValues value = new ContentValues();
                    value.put(
                            "origin",
                            SitemapNode.origin(URI.create(Objects.toString(c.getString(1), ""))));
                    db.update("history", value, "id=?", new String[] {c.getString(0)});
                } catch (IllegalArgumentException ignored) {
                }
        }
        db.execSQL("DROP INDEX IF EXISTS history_project_origin_path");
        db.execSQL("DROP INDEX IF EXISTS history_project_origin_time");
        db.execSQL(
                "CREATE INDEX history_project_origin_path ON history(project_id,origin,path,sequence) WHERE sitemap_visible=1");
        db.execSQL(
                "CREATE INDEX history_project_origin_time ON history(project_id,origin,time DESC,sequence DESC) WHERE sitemap_visible=1");
    }

    HistoryStore.Page requests(
            String owner,
            HistoryQuery query,
            HistoryQuery.Position before,
            int limit,
            CancellationSignal signal) {
        return store.page(owner, query, before, limit, signal);
    }

    Page nodes(
            String owner,
            SitemapNode parent,
            String search,
            String after,
            int limit,
            CancellationSignal signal) {
        if (limit < 1 || limit == Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid sitemap page size");
        List<String> args = new ArrayList<>();
        String sql;
        if (parent == null) {
            sql =
                    "SELECT origin,COUNT(*) FROM history WHERE sitemap_visible=1 AND project_id=? AND origin<>'' AND origin>? AND instr(lower(origin),?)>0 GROUP BY origin ORDER BY origin LIMIT ?";
            args.add(owner);
            args.add(after);
            args.add(search.toLowerCase(Locale.ROOT));
            args.add(Integer.toString(limit + 1));
        } else {
            String prefix = parent.path().isEmpty() ? "/" : parent.path();
            if (!parent.branch()) return new Page(List.of(), false);
            sql =
                    "WITH entries AS (SELECT substr(path,?) AS tail FROM history WHERE sitemap_visible=1 AND project_id=? AND origin=? AND path>=? AND path<?"
                            + (parent.path().isEmpty() ? "" : " AND path<>?")
                            + "), nodes AS (SELECT CASE WHEN instr(tail,'/')>0 THEN substr(tail,1,instr(tail,'/')) ELSE tail END AS segment,COUNT(*) AS count FROM entries GROUP BY segment) SELECT segment,count FROM nodes WHERE segment>? ORDER BY segment LIMIT ?";
            // Empty is a valid root-document child; use a prefixed sort key for continuation.
            sql = sql.replace("WHERE segment>?", "WHERE ('/'||segment)>?");
            args.add(Integer.toString(prefix.codePointCount(0, prefix.length()) + 1));
            args.add(owner);
            args.add(parent.origin());
            args.add(prefix);
            args.add(SitemapNode.afterPrefix(prefix));
            if (!parent.path().isEmpty()) args.add(prefix);
            args.add(after);
            args.add(Integer.toString(limit + 1));
        }
        List<SitemapNode> result = new ArrayList<>();
        boolean more = false;
        try (Cursor c =
                store.getReadableDatabase().rawQuery(sql, args.toArray(new String[0]), signal)) {
            while (c.moveToNext()) {
                if (result.size() == limit) {
                    more = true;
                    break;
                }
                String segment = c.getString(0);
                if (parent == null) result.add(new SitemapNode(segment, "", true, c.getLong(1)));
                else {
                    String prefix = parent.path().isEmpty() ? "/" : parent.path();
                    result.add(
                            new SitemapNode(
                                    parent.origin(),
                                    prefix + segment,
                                    !segment.isEmpty() && segment.endsWith("/"),
                                    c.getLong(1)));
                }
            }
        }
        return new Page(List.copyOf(result), more);
    }

    int remove(String owner, SitemapNode node) {
        HistoryQuery.Sql scope = node.query().sql(owner, null);
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues value = new ContentValues();
            value.put("sitemap_visible", 0);
            int removed =
                    db.update(
                            "history",
                            value,
                            scope.where(),
                            scope.arguments().toArray(new String[0]));
            if (removed > 0)
                db.execSQL(
                        "UPDATE projects SET revision=revision+1,updated=? WHERE id=?",
                        new Object[] {System.currentTimeMillis(), owner});
            db.setTransactionSuccessful();
            return removed;
        } finally {
            db.endTransaction();
        }
    }

    static String cursor(SitemapNode parent, SitemapNode node) {
        if (parent == null) return node.origin();
        String prefix = parent.path().isEmpty() ? "/" : parent.path();
        return "/" + node.path().substring(prefix.length());
    }
}
