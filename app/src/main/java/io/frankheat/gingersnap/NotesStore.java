package io.frankheat.gingersnap;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Project-owned notes share the project's transactional database; traffic deletion never touches them. */
final class NotesStore {
    static final int TEXT_LIMIT = 256 * 1024;

    record Note(
            String id, String title, String body, int cursor, int end, int scroll, long updated) {}

    record Entry(String id, String title, long updated) {}

    private final HistoryStore history;

    NotesStore(HistoryStore history) {
        this.history = history;
    }

    static void create(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE notes(id TEXT PRIMARY KEY,project_id TEXT NOT NULL,title TEXT NOT NULL,body TEXT NOT NULL,cursor INTEGER NOT NULL DEFAULT 0,selection_end INTEGER NOT NULL DEFAULT 0,scroll INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL,position INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX notes_project_position ON notes(project_id,position,id)");
        db.execSQL("CREATE TABLE notes_current(project_id TEXT PRIMARY KEY,note_id TEXT NOT NULL)");
    }

    private void requireProject(String owner) {
        if (owner.isEmpty() || !history.exists(owner))
            throw new IllegalStateException("Project no longer exists");
    }

    Note open(String owner, String id) {
        requireProject(owner);
        SQLiteDatabase db = history.getWritableDatabase();
        db.beginTransaction();
        try {
            Note note = null;
            if (id != null) {
                note = get(owner, id);
                if (note == null) throw new IllegalStateException("Note no longer exists");
            } else
                try (Cursor c =
                        db.rawQuery(
                                "SELECT n.id FROM notes n LEFT JOIN notes_current s ON s.project_id=n.project_id WHERE n.project_id=? ORDER BY CASE WHEN n.id=s.note_id THEN 0 ELSE 1 END,n.position,n.id LIMIT 1",
                                new String[] {owner})) {
                    if (c.moveToFirst()) note = get(owner, c.getString(0));
                }
            if (note == null) note = insert(owner);
            select(owner, note.id());
            db.setTransactionSuccessful();
            return note;
        } finally {
            db.endTransaction();
        }
    }

    Note add(String owner) {
        requireProject(owner);
        SQLiteDatabase db = history.getWritableDatabase();
        db.beginTransaction();
        try {
            Note note = insert(owner);
            select(owner, note.id());
            db.setTransactionSuccessful();
            return note;
        } finally {
            db.endTransaction();
        }
    }

    private Note insert(String owner) {
        try {
            StorageGuard.requireWritable();
        } catch (java.io.IOException error) {
            throw new IllegalStateException(error.getMessage(), error);
        }
        var existing = list(owner);
        int number = 1;
        Set<String> names = new HashSet<>();
        for (var entry : existing) names.add(entry.title());
        while (names.contains("Note " + number)) number++;
        Note note =
                new Note(
                        UUID.randomUUID().toString(),
                        "Note " + number,
                        "",
                        0,
                        0,
                        0,
                        System.currentTimeMillis());
        ContentValues values = values(note);
        values.put("project_id", owner);
        try (Cursor last =
                history.getReadableDatabase()
                        .rawQuery(
                                "SELECT COALESCE(MAX(position),-1)+1 FROM notes WHERE project_id=?",
                                new String[] {owner})) {
            last.moveToFirst();
            values.put("position", last.getLong(0));
        }
        history.getWritableDatabase().insertOrThrow("notes", null, values);
        return note;
    }

    private void select(String owner, String id) {
        ContentValues values = new ContentValues();
        values.put("project_id", owner);
        values.put("note_id", id);
        history.getWritableDatabase()
                .insertWithOnConflict(
                        "notes_current", null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }

    Note get(String owner, String id) {
        try (Cursor c =
                history.getReadableDatabase()
                        .rawQuery(
                                "SELECT id,title,body,cursor,selection_end,scroll,updated FROM notes WHERE project_id=? AND id=?",
                                new String[] {owner, id})) {
            return c.moveToFirst()
                    ? new Note(
                            c.getString(0),
                            c.getString(1),
                            c.getString(2),
                            c.getInt(3),
                            c.getInt(4),
                            c.getInt(5),
                            c.getLong(6))
                    : null;
        }
    }

    List<Entry> list(String owner) {
        List<Entry> notes = new ArrayList<>();
        try (Cursor c =
                history.getReadableDatabase()
                        .rawQuery(
                                "SELECT id,title,updated FROM notes WHERE project_id=? ORDER BY position,id",
                                new String[] {owner})) {
            while (c.moveToNext())
                notes.add(new Entry(c.getString(0), c.getString(1), c.getLong(2)));
        }
        return List.copyOf(notes);
    }

    static void migrateOrder(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE notes ADD COLUMN position INTEGER NOT NULL DEFAULT 0");
        try (Cursor rows =
                db.rawQuery(
                        "SELECT id,project_id FROM notes ORDER BY project_id,updated DESC,id",
                        null)) {
            String project = null;
            int position = 0;
            while (rows.moveToNext()) {
                if (!rows.getString(1).equals(project)) {
                    project = rows.getString(1);
                    position = 0;
                }
                db.execSQL(
                        "UPDATE notes SET position=? WHERE id=?",
                        new Object[] {position++, rows.getString(0)});
            }
        }
        db.execSQL("DROP INDEX IF EXISTS notes_project_updated");
        db.execSQL("CREATE INDEX notes_project_position ON notes(project_id,position,id)");
    }

    void move(String owner, String id, int position) {
        requireProject(owner);
        SQLiteDatabase db = history.getWritableDatabase();
        db.beginTransaction();
        try {
            List<Entry> ordered = new ArrayList<>(list(owner));
            int from = -1;
            for (int i = 0; i < ordered.size(); i++)
                if (ordered.get(i).id().equals(id)) {
                    from = i;
                    break;
                }
            if (from < 0) throw new IllegalStateException("Note no longer exists");
            if (position < 0 || position >= ordered.size())
                throw new IllegalArgumentException("Invalid note position");
            ordered.add(position, ordered.remove(from));
            for (int i = 0; i < ordered.size(); i++)
                db.execSQL(
                        "UPDATE notes SET position=? WHERE project_id=? AND id=?",
                        new Object[] {i, owner, ordered.get(i).id()});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void save(String owner, Note note) {
        requireProject(owner);
        if (note.body().length() > TEXT_LIMIT || note.title().length() > 80)
            throw new IllegalArgumentException("Note exceeds its size limit");
        if (history.getWritableDatabase()
                        .update(
                                "notes",
                                values(note),
                                "project_id=? AND id=?",
                                new String[] {owner, note.id()})
                == 0) throw new IllegalStateException("Note no longer exists");
    }

    private ContentValues values(Note note) {
        ContentValues v = new ContentValues();
        v.put("id", note.id());
        v.put("title", note.title().isBlank() ? "Untitled" : note.title());
        v.put("body", note.body());
        v.put("cursor", Math.max(0, Math.min(note.cursor(), note.body().length())));
        v.put("selection_end", Math.max(0, Math.min(note.end(), note.body().length())));
        v.put("scroll", Math.max(0, note.scroll()));
        v.put("updated", note.updated());
        return v;
    }

    Note delete(String owner, String id) {
        requireProject(owner);
        SQLiteDatabase db = history.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("notes", "project_id=? AND id=?", new String[] {owner, id});
            Note next = open(owner, null);
            db.setTransactionSuccessful();
            return next;
        } finally {
            db.endTransaction();
        }
    }
}
