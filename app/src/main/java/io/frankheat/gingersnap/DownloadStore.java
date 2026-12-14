package io.frankheat.gingersnap;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;

final class DownloadStore extends SQLiteOpenHelper {
    record Item(
            String id,
            String url,
            String name,
            String mime,
            String state,
            long received,
            long total,
            long created,
            String error,
            String project,
            String exchange) {
        boolean active() {
            return List.of("Queued", "Connecting", "Downloading", "Saving").contains(state);
        }
    }

    DownloadStore(Context context) {
        this(context, "downloads.db");
    }

    DownloadStore(Context context, String name) {
        super(context, name, null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE downloads(id TEXT PRIMARY KEY,url TEXT NOT NULL,name TEXT NOT NULL,mime TEXT NOT NULL,state TEXT NOT NULL,received INTEGER NOT NULL,total INTEGER NOT NULL,created INTEGER NOT NULL,error TEXT NOT NULL,project TEXT NOT NULL,exchange_id TEXT NOT NULL)");
    }

    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported downloads database version");
    }

    synchronized List<Item> list() {
        List<Item> result = new ArrayList<>();
        try (Cursor c =
                getReadableDatabase()
                        .rawQuery("SELECT * FROM downloads ORDER BY created DESC,id", null)) {
            while (c.moveToNext()) result.add(read(c));
        }
        return List.copyOf(result);
    }

    synchronized Item get(String id) {
        try (Cursor c =
                getReadableDatabase()
                        .rawQuery("SELECT * FROM downloads WHERE id=?", new String[] {id})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    private Item read(Cursor c) {
        return new Item(
                c.getString(0),
                c.getString(1),
                c.getString(2),
                c.getString(3),
                c.getString(4),
                c.getLong(5),
                c.getLong(6),
                c.getLong(7),
                c.getString(8),
                c.getString(9),
                c.getString(10));
    }

    synchronized void create(Item i) {
        ContentValues v = values(i);
        getWritableDatabase().insertOrThrow("downloads", null, v);
    }

    synchronized void update(Item i) {
        getWritableDatabase().update("downloads", values(i), "id=?", new String[] {i.id});
    }

    private ContentValues values(Item i) {
        ContentValues v = new ContentValues();
        v.put("id", i.id);
        v.put("url", i.url);
        v.put("name", i.name);
        v.put("mime", i.mime);
        v.put("state", i.state);
        v.put("received", i.received);
        v.put("total", i.total);
        v.put("created", i.created);
        v.put("error", i.error);
        v.put("project", i.project);
        v.put("exchange_id", i.exchange);
        return v;
    }

    synchronized void delete(String id) {
        getWritableDatabase().delete("downloads", "id=?", new String[] {id});
    }

    synchronized void recover() {
        recover(null);
    }

    synchronized void recover(java.io.File directory) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Item item : list())
                if (item.active()) {
                    // The final name is published only after the complete .part file is closed.
                    // A process death between that rename and the state update must not lose it.
                    java.io.File completed = null;
                    if (directory != null)
                        try {
                            completed =
                                    new java.io.File(
                                            directory,
                                            UUID.fromString(item.id()).toString() + ".download");
                        } catch (IllegalArgumentException invalid) {
                            /* No valid final file can belong to this record. */
                        }
                    boolean finished = completed != null && completed.isFile();
                    long received = finished ? completed.length() : item.received();
                    update(
                            new Item(
                                    item.id(),
                                    item.url(),
                                    item.name(),
                                    item.mime(),
                                    finished ? "Completed" : "Interrupted",
                                    received,
                                    finished ? received : item.total(),
                                    item.created(),
                                    finished ? "" : "Download interrupted. Retry to start again.",
                                    item.project(),
                                    item.exchange()));
                }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
