package io.frankheat.gingersnap;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.graphics.*;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.*;

/** Independent browser library; never deletes or edits HTTP captures, project workspaces, or CA. */
public final class BrowserLibrary extends SQLiteOpenHelper {
    public enum Kind {
        HISTORY,
        BOOKMARKS
    }

    public record Entry(long id, String url, String title, long time, Bitmap favicon) {}

    public record Page(List<Entry> entries, int total) {}

    public record Suggestions(List<String> searches, List<Entry> pages) {}

    private static BrowserLibrary instance;
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    public static synchronized BrowserLibrary get(Context context) {
        if (instance == null) instance = new BrowserLibrary(context.getApplicationContext());
        return instance;
    }

    private BrowserLibrary(Context context) {
        this(context, "browser-library.db");
    }

    BrowserLibrary(Context context, String database) {
        super(context, database, null, 3);
    }

    @Override
    public void close() {
        io.shutdown();
        super.close();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE visits(id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT NOT NULL,title TEXT NOT NULL,time INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX visits_recent ON visits(time DESC,id DESC)");
        db.execSQL(
                "CREATE TABLE bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT UNIQUE NOT NULL,title TEXT NOT NULL,time INTEGER NOT NULL)");
        createFavicons(db);
        createSearches(db);
    }

    private void createFavicons(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE favicons(origin TEXT PRIMARY KEY NOT NULL,image BLOB NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) createFavicons(db);
        if (oldVersion < 3) createSearches(db);
    }

    private void createSearches(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE searches(query TEXT PRIMARY KEY COLLATE NOCASE NOT NULL,time INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX visits_url_recent ON visits(url,time DESC,id DESC)");
    }

    public CompletableFuture<Void> searched(String query) {
        return submit(
                () -> {
                    if (StorageGuard.paused()) return null;
                    String value = query.trim();
                    if (value.isEmpty()) return null;
                    ContentValues values = new ContentValues();
                    values.put("query", value.substring(0, Math.min(value.length(), 8192)));
                    values.put("time", System.currentTimeMillis());
                    getWritableDatabase()
                            .insertWithOnConflict(
                                    "searches", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                    return null;
                });
    }

    CompletableFuture<Void> deleteSearch(String query) {
        return submit(
                () -> {
                    getWritableDatabase().delete("searches", "query=?", new String[] {query});
                    return null;
                });
    }

    private static String containsPattern(String value) {
        return "%" + value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    public CompletableFuture<Suggestions> suggestions(String query) {
        return submit(
                () -> {
                    SQLiteDatabase db = getReadableDatabase();
                    String match = containsPattern(query.trim());
                    List<String> searches = new ArrayList<>();
                    try (Cursor c =
                            db.rawQuery(
                                    "SELECT query FROM searches WHERE query LIKE ? ESCAPE '\\' ORDER BY time DESC LIMIT 6",
                                    new String[] {match})) {
                        while (c.moveToNext()) searches.add(c.getString(0));
                    }
                    String sql =
                            "SELECT * FROM (SELECT v.url,(SELECT t.title FROM visits t WHERE t.url=v.url ORDER BY t.time DESC,t.id DESC LIMIT 1) AS title,MAX(v.time) AS time,COUNT(*) AS frequency,MAX(v.id) AS id FROM visits v GROUP BY v.url) WHERE title LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\' ORDER BY frequency DESC,time DESC LIMIT 8";
                    List<Entry> pages = new ArrayList<>();
                    try (Cursor c = db.rawQuery(sql, new String[] {match, match})) {
                        while (c.moveToNext()) pages.add(entry(c));
                    }
                    return new Suggestions(
                            List.copyOf(searches), List.copyOf(withFavicons(db, pages)));
                });
    }

    private String origin(String url) throws java.io.IOException {
        var uri = HttpCodec.uri(BrowserAddress.withoutFragment(url));
        int port = uri.getPort();
        return uri.getScheme().toLowerCase(Locale.ROOT)
                + "://"
                + uri.getHost().toLowerCase(Locale.ROOT)
                + ":"
                + (port < 0 ? (uri.getScheme().equalsIgnoreCase("https") ? 443 : 80) : port);
    }

    public CompletableFuture<Void> favicon(String url, Bitmap icon) {
        return submit(
                () -> {
                    if (StorageGuard.paused()) return null;
                    String key = origin(url);
                    if (icon == null) return null;
                    Bitmap small = Bitmap.createScaledBitmap(icon, 64, 64, true);
                    ByteArrayOutputStream png = new ByteArrayOutputStream();
                    small.compress(Bitmap.CompressFormat.PNG, 100, png);
                    ContentValues values = new ContentValues();
                    values.put("origin", key);
                    values.put("image", png.toByteArray());
                    getWritableDatabase()
                            .insertWithOnConflict(
                                    "favicons", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                    return null;
                });
    }

    private List<Entry> withFavicons(SQLiteDatabase db, List<Entry> entries) {
        if (entries.isEmpty()) return entries;
        Map<String, String> origins = new HashMap<>();
        for (Entry entry : entries) {
            if (origins.containsKey(entry.url())) continue;
            try {
                origins.put(entry.url(), origin(entry.url()));
            } catch (java.io.IOException ignored) {
                // Older entries with invalid URLs have no favicon.
            }
        }
        Map<String, Bitmap> icons = new HashMap<>();
        List<String> keys = new ArrayList<>(new HashSet<>(origins.values()));
        for (int start = 0; start < keys.size(); start += 900) {
            List<String> batch = keys.subList(start, Math.min(start + 900, keys.size()));
            String placeholders = String.join(",", Collections.nCopies(batch.size(), "?"));
            try (Cursor c =
                    db.query(
                            "favicons",
                            new String[] {"origin", "image"},
                            "origin IN (" + placeholders + ")",
                            batch.toArray(new String[0]),
                            null,
                            null,
                            null)) {
                while (c.moveToNext()) {
                    byte[] data = c.getBlob(1);
                    icons.put(c.getString(0), BitmapFactory.decodeByteArray(data, 0, data.length));
                }
            }
        }
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries) {
            Bitmap icon = icons.get(origins.get(entry.url()));
            result.add(new Entry(entry.id(), entry.url(), entry.title(), entry.time(), icon));
        }
        return result;
    }

    private <T> CompletableFuture<T> submit(Callable<T> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        io.execute(
                () -> {
                    try {
                        result.complete(operation.call());
                    } catch (Exception e) {
                        StorageGuard.report(e);
                        result.completeExceptionally(e);
                    }
                });
        return result;
    }

    private String table(Kind kind) {
        return kind == Kind.HISTORY ? "visits" : "bookmarks";
    }

    public CompletableFuture<Void> visit(String url, String title) {
        return submit(
                () -> {
                    if (StorageGuard.paused()) return null;
                    HttpCodec.uri(BrowserAddress.withoutFragment(url));
                    ContentValues values = values(url, title);
                    getWritableDatabase().insertOrThrow("visits", null, values);
                    return null;
                });
    }

    private ContentValues values(String url, String title) {
        ContentValues v = new ContentValues();
        v.put("url", url);
        v.put(
                "title",
                title == null || title.isBlank()
                        ? url
                        : title.substring(0, Math.min(title.length(), 512)));
        v.put("time", System.currentTimeMillis());
        return v;
    }

    public CompletableFuture<Void> bookmark(String url, String title) {
        return submit(
                () -> {
                    StorageGuard.requireWritable();
                    HttpCodec.uri(BrowserAddress.withoutFragment(url));
                    SQLiteDatabase db = getWritableDatabase();
                    ContentValues v = values(url, title);
                    if (db.update("bookmarks", v, "url=?", new String[] {url}) == 0)
                        db.insertOrThrow("bookmarks", null, v);
                    return null;
                });
    }

    public CompletableFuture<Entry> bookmark(String url) {
        return submit(
                () -> {
                    try (Cursor c =
                            getReadableDatabase()
                                    .query(
                                            "bookmarks",
                                            null,
                                            "url=?",
                                            new String[] {url},
                                            null,
                                            null,
                                            null)) {
                        return c.moveToFirst() ? entry(c) : null;
                    }
                });
    }

    public CompletableFuture<Page> page(Kind kind, String query, int limit) {
        return submit(
                () -> {
                    String where = null;
                    String[] args = null;
                    if (!query.isEmpty()) {
                        where = "title LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\'";
                        String match = containsPattern(query);
                        args = new String[] {match, match};
                    }
                    SQLiteDatabase db = getReadableDatabase();
                    int total =
                            (int)
                                    android.database.DatabaseUtils.queryNumEntries(
                                            db, table(kind), where, args);
                    List<Entry> entries = new ArrayList<>();
                    try (Cursor c =
                            db.query(
                                    table(kind),
                                    null,
                                    where,
                                    args,
                                    null,
                                    null,
                                    "time DESC,id DESC",
                                    Integer.toString(Math.max(1, limit)))) {
                        while (c.moveToNext()) entries.add(entry(c));
                    }
                    return new Page(List.copyOf(withFavicons(db, entries)), total);
                });
    }

    private Entry entry(Cursor c) {
        return new Entry(
                c.getLong(c.getColumnIndexOrThrow("id")),
                c.getString(c.getColumnIndexOrThrow("url")),
                c.getString(c.getColumnIndexOrThrow("title")),
                c.getLong(c.getColumnIndexOrThrow("time")),
                null);
    }

    public CompletableFuture<Void> delete(Kind kind, long id) {
        return submit(
                () -> {
                    getWritableDatabase()
                            .delete(table(kind), "id=?", new String[] {Long.toString(id)});
                    return null;
                });
    }

    CompletableFuture<Void> deleteVisits(Set<Long> selected) {
        var ids = Set.copyOf(selected);
        return submit(
                () -> {
                    SQLiteDatabase db = getWritableDatabase();
                    db.beginTransaction();
                    try (var delete = db.compileStatement("DELETE FROM visits WHERE id=?")) {
                        for (long id : ids) {
                            delete.bindLong(1, id);
                            delete.executeUpdateDelete();
                        }
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                    return null;
                });
    }

    public CompletableFuture<Void> clearHistory() {
        return submit(
                () -> {
                    SQLiteDatabase db = getWritableDatabase();
                    db.beginTransaction();
                    try {
                        Set<String> retained = new HashSet<>();
                        try (Cursor c = db.rawQuery("SELECT url FROM bookmarks", null)) {
                            while (c.moveToNext())
                                try {
                                    retained.add(origin(c.getString(0)));
                                } catch (java.io.IOException ignored) {
                                }
                        }
                        db.delete("visits", null, null);
                        db.delete("searches", null, null);
                        List<String> obsolete = new ArrayList<>();
                        try (Cursor c = db.rawQuery("SELECT origin FROM favicons", null)) {
                            while (c.moveToNext()) {
                                String key = c.getString(0);
                                if (!retained.contains(key)) obsolete.add(key);
                            }
                        }
                        for (String key : obsolete)
                            db.delete("favicons", "origin=?", new String[] {key});
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                    return null;
                });
    }

    CompletableFuture<Void> deleteFavicon(String url) {
        return submit(
                () -> {
                    getWritableDatabase()
                            .delete("favicons", "origin=?", new String[] {origin(url)});
                    return null;
                });
    }

    public CompletableFuture<Void> flush() {
        return submit(() -> null);
    }
}
