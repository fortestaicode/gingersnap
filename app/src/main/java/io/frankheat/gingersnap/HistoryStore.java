package io.frankheat.gingersnap;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import java.net.URI;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

final class HistoryStore extends SQLiteOpenHelper {
    private final File bodies;

    HistoryStore(Context context) {
        this(context, "history.db");
    }

    HistoryStore(Context context, String name) {
        super(context, name, null, 19);
        bodies = new File(context.getNoBackupFilesDir(), name + "-bodies");
        if (!bodies.isDirectory() && !bodies.mkdirs())
            throw new IllegalStateException("Body storage is unavailable");
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE history (id TEXT PRIMARY KEY, time INTEGER, source TEXT, method TEXT, url TEXT, request_headers TEXT, request_body BLOB, status INTEGER, reason TEXT, response_headers TEXT, response_body BLOB, state TEXT, duration INTEGER, error TEXT, bytes INTEGER, project_id TEXT NOT NULL DEFAULT 'default', sequence INTEGER NOT NULL, request_protocol TEXT NOT NULL DEFAULT 'HTTP/1.1', response_protocol TEXT NOT NULL DEFAULT 'HTTP/1.1', request_trailers TEXT NOT NULL DEFAULT '', response_trailers TEXT NOT NULL DEFAULT '', host TEXT NOT NULL DEFAULT '', extension TEXT NOT NULL DEFAULT '', search_text TEXT NOT NULL DEFAULT '', response_length INTEGER NOT NULL DEFAULT -1, path TEXT NOT NULL DEFAULT '/', query TEXT NOT NULL DEFAULT '', capture_policy TEXT)");
        createProjects(db);
        db.execSQL("CREATE UNIQUE INDEX history_project_sequence ON history(project_id,sequence)");
        createQueryIndexes(db);
        createSearch(db);
        IntruderStore.create(db);
        createBodyReferenceIndexes(db);
        SitemapStore.create(db);
        createHistoryCleanup(db);
        createSearchCleanup(db);
        createOriginals(db);
        createChangePresentation(db);
        NotesStore.create(db);
    }

    static String defaultProjectName(long time) {
        return "Project · "
                + new java.text.SimpleDateFormat("MMM d, yyyy, HH:mm", Locale.ENGLISH)
                        .format(new Date(time));
    }

    private void createProjects(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS projects (id TEXT PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, created INTEGER NOT NULL, updated INTEGER NOT NULL, next_sequence INTEGER NOT NULL DEFAULT 1,request_count INTEGER NOT NULL DEFAULT 0,total_bytes INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT 0)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_time ON history(project_id,time DESC,id DESC)");
        long now = System.currentTimeMillis();
        db.execSQL(
                "INSERT OR IGNORE INTO projects(id,name,created,updated) VALUES('default',?,?,?)",
                new Object[] {defaultProjectName(now), now, now});
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Version 2 already uses body files. Preserve every existing row when adding projects.
        if (oldVersion < 2)
            throw new IllegalStateException(
                    "Unsupported legacy storage version; database preserved");
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE history ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default'");
            createProjects(db);
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE history ADD COLUMN sequence INTEGER NOT NULL DEFAULT 0");
            if (oldVersion >= 3)
                db.execSQL(
                        "ALTER TABLE projects ADD COLUMN next_sequence INTEGER NOT NULL DEFAULT 1");
            // Number existing captures chronologically, with rowid resolving equal timestamps.
            try (Cursor c =
                    db.rawQuery(
                            "SELECT id,project_id FROM history ORDER BY project_id,time,rowid",
                            null)) {
                String project = null;
                long next = 1;
                while (c.moveToNext()) {
                    String owner = c.getString(1);
                    if (!owner.equals(project)) {
                        project = owner;
                        next = 1;
                    }
                    db.execSQL(
                            "UPDATE history SET sequence=? WHERE id=?",
                            new Object[] {next++, c.getString(0)});
                    db.execSQL(
                            "UPDATE projects SET next_sequence=? WHERE id=?",
                            new Object[] {next, owner});
                }
            }
            db.execSQL(
                    "CREATE UNIQUE INDEX history_project_sequence ON history(project_id,sequence)");
        }
        if (oldVersion < 5) {
            db.execSQL(
                    "ALTER TABLE history ADD COLUMN request_protocol TEXT NOT NULL DEFAULT 'HTTP/1.1'");
            db.execSQL(
                    "ALTER TABLE history ADD COLUMN response_protocol TEXT NOT NULL DEFAULT 'HTTP/1.1'");
            db.execSQL("ALTER TABLE history ADD COLUMN request_trailers TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE history ADD COLUMN response_trailers TEXT NOT NULL DEFAULT ''");
        }
        if (oldVersion < 6) migrateQueries(db);
        if (oldVersion < 7) migrateSearch(db);
        if (oldVersion < 8) IntruderStore.create(db);
        if (oldVersion < 9) createBodyReferenceIndexes(db);
        if (oldVersion < 11) SitemapStore.create(db);
        if (oldVersion < 12) createHistoryCleanup(db);
        if (oldVersion < 13) createSearchCleanup(db);
        if (oldVersion < 14) createOriginals(db);
        if (oldVersion < 15)
            for (String table : List.of("history", "intruder_results")) {
                boolean present = false;
                try (Cursor columns = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
                    while (columns.moveToNext())
                        present |= columns.getString(1).equals("capture_policy");
                }
                if (!present)
                    db.execSQL("ALTER TABLE " + table + " ADD COLUMN capture_policy TEXT");
            }
        if (oldVersion < 16) createChangePresentation(db);
        if (oldVersion < 17) NotesStore.create(db);
        else if (oldVersion < 18) NotesStore.migrateOrder(db);
        if (oldVersion >= 8 && oldVersion < 19) IntruderStore.migrateOrder(db);
    }

    private void createChangePresentation(SQLiteDatabase db) {
        for (String table : List.of("history", "intruder_results")) {
            Set<String> present = new HashSet<>();
            try (Cursor columns = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
                while (columns.moveToNext()) present.add(columns.getString(1));
            }
            for (String column : List.of("request_quiet", "response_quiet"))
                if (!present.contains(column))
                    db.execSQL(
                            "ALTER TABLE "
                                    + table
                                    + " ADD COLUMN "
                                    + column
                                    + " INTEGER NOT NULL DEFAULT 0");
        }
    }

    private static final List<String> HISTORY_BODIES =
            List.of(
                    "request_body",
                    "response_body",
                    "original_request_body",
                    "original_response_body");

    private void createOriginals(SQLiteDatabase db) {
        Set<String> columns = new HashSet<>();
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(history)", null)) {
            while (cursor.moveToNext()) columns.add(cursor.getString(1));
        }
        for (String kind : List.of("request", "response")) {
            for (String part : List.of("head", "body")) {
                String column = "original_" + kind + "_" + part;
                if (!columns.contains(column))
                    db.execSQL("ALTER TABLE history ADD COLUMN " + column + " TEXT");
            }
            db.execSQL(
                    "CREATE INDEX IF NOT EXISTS history_original_"
                            + kind
                            + "_body_ref ON history(original_"
                            + kind
                            + "_body)");
        }
    }

    private void createSearchCleanup(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS history_search_garbage(id TEXT PRIMARY KEY,project_id TEXT NOT NULL)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_search_garbage_project ON history_search_garbage(project_id)");
        db.execSQL("DROP TRIGGER IF EXISTS history_search_delete");
        db.execSQL(
                "CREATE TRIGGER history_search_delete AFTER DELETE ON history WHEN NOT EXISTS(SELECT 1 FROM history_search_garbage WHERE id=OLD.id) BEGIN DELETE FROM history_search WHERE history_id=OLD.id; END");
    }

    private void createHistoryCleanup(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS history_body_garbage(name TEXT PRIMARY KEY,project_id TEXT NOT NULL)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_garbage_project ON history_body_garbage(project_id)");
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS history_cleared(id TEXT PRIMARY KEY,project_id TEXT NOT NULL)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_cleared_project ON history_cleared(project_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS history_request_body_ref ON history(request_body)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_response_body_ref ON history(response_body)");
    }

    private void createBodyReferenceIndexes(SQLiteDatabase db) {
        db.execSQL("CREATE INDEX intruder_request_body_ref ON intruder_results(request_body)");
        db.execSQL("CREATE INDEX intruder_response_body_ref ON intruder_results(response_body)");
    }

    private void createSearch(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE history_search (history_id TEXT NOT NULL,part INTEGER NOT NULL,content TEXT NOT NULL,folded TEXT,PRIMARY KEY(history_id,part)) WITHOUT ROWID");
        db.execSQL(
                "CREATE TRIGGER history_search_delete AFTER DELETE ON history BEGIN DELETE FROM history_search WHERE history_id=OLD.id; END");
        for (String column : List.of("method", "path", "query", "extension", "source"))
            db.execSQL(
                    "CREATE INDEX history_project_"
                            + column
                            + "_sequence ON history(project_id,"
                            + column
                            + ",sequence)");
    }

    private void indexSearch(SQLiteDatabase db, Exchange x) {
        db.delete("history_search", "history_id=?", new String[] {x.id()});
        for (int part = 0; part < 5; part++) {
            String content = HistorySearch.part(x, part);
            if (content.isEmpty()) continue;
            String folded = content.toLowerCase(Locale.ROOT);
            ContentValues values = new ContentValues();
            values.put("history_id", x.id());
            values.put("part", part);
            values.put("content", content);
            if (!folded.equals(content)) values.put("folded", folded);
            db.insertOrThrow("history_search", null, values);
        }
    }

    private void migrateSearch(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE history ADD COLUMN path TEXT NOT NULL DEFAULT '/'");
        db.execSQL("ALTER TABLE history ADD COLUMN query TEXT NOT NULL DEFAULT ''");
        createSearch(db);
        // Select only references, then read one message at a time. Body bytes remain in their
        // original files.
        try (Cursor c = db.rawQuery("SELECT * FROM history", null)) {
            while (c.moveToNext())
                try {
                    Exchange x = readRow(c, true);
                    ContentValues values = new ContentValues();
                    values.put("path", HistoryQuery.path(x));
                    values.put("query", HistoryQuery.query(x));
                    db.update("history", values, "id=?", new String[] {x.id()});
                    indexSearch(db, x);
                } catch (IOException | IllegalArgumentException damaged) {
                    android.util.Log.w(
                            "GingersnapHistory",
                            "Unable to index damaged message " + s(c, "id"),
                            damaged);
                }
        }
    }

    private void createQueryIndexes(SQLiteDatabase db) {
        db.execSQL("DROP INDEX IF EXISTS history_project_time");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_time_sequence ON history(project_id,time DESC,sequence DESC)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_host ON history(project_id,host,sequence)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_status ON history(project_id,COALESCE(status,-1),sequence)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_length ON history(project_id,MAX(response_length,-1),sequence)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_duration ON history(project_id,duration,sequence)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_method_time ON history(project_id,method,time DESC,sequence DESC)");
        db.execSQL(
                "CREATE INDEX IF NOT EXISTS history_project_source_time ON history(project_id,source,time DESC,sequence DESC)");
    }

    private void migrateQueries(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE history ADD COLUMN host TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE history ADD COLUMN extension TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE history ADD COLUMN search_text TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE history ADD COLUMN response_length INTEGER NOT NULL DEFAULT -1");
        // createProjects already adds these columns for pre-project databases.
        Set<String> names = new HashSet<>();
        try (Cursor columns = db.rawQuery("PRAGMA table_info(projects)", null)) {
            while (columns.moveToNext()) names.add(columns.getString(1));
        }
        for (String column : List.of("request_count", "total_bytes", "revision"))
            if (!names.contains(column))
                db.execSQL(
                        "ALTER TABLE projects ADD COLUMN "
                                + column
                                + " INTEGER NOT NULL DEFAULT 0");
        try (Cursor c =
                db.rawQuery(
                        "SELECT id,url,method,status,state,source,response_body FROM history",
                        null)) {
            while (c.moveToNext()) {
                ContentValues v = new ContentValues();
                String url = s(c, "url"), state = englishState(s(c, "state"));
                try {
                    URI uri = URI.create(url);
                    v.put(
                            "host",
                            uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT));
                    v.put("extension", HistoryQuery.extension(uri));
                } catch (IllegalArgumentException ignored) {
                }
                v.put("state", state);
                v.put(
                        "search_text",
                        HistoryQuery.searchable(
                                s(c, "method"), url, s(c, "status"), state, s(c, "source")));
                v.put(
                        "response_length",
                        c.isNull(c.getColumnIndexOrThrow("status"))
                                ? -1
                                : bodyFileLength(s(c, "response_body")));
                db.update("history", v, "id=?", new String[] {s(c, "id")});
            }
        }
        db.execSQL(
                "UPDATE projects SET request_count=(SELECT COUNT(*) FROM history WHERE project_id=projects.id),total_bytes=COALESCE((SELECT SUM(bytes) FROM history WHERE project_id=projects.id),0)");
        createQueryIndexes(db);
    }

    record Project(String id, String name, long created, long updated, long count, long bytes) {}

    List<Project> projects() {
        List<Project> result = new ArrayList<>();
        try (Cursor c =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT id,name,created,updated,request_count,total_bytes FROM projects ORDER BY updated DESC,id",
                                null)) {
            while (c.moveToNext())
                result.add(
                        new Project(
                                c.getString(0),
                                c.getString(1),
                                c.getLong(2),
                                c.getLong(3),
                                c.getLong(4),
                                c.getLong(5)));
        }
        return List.copyOf(result);
    }

    ProjectInfo projectInfo(String owner, List<String> repeaterTabs) throws IOException {
        return projectInfo(owner, repeaterTabs, null);
    }

    ProjectInfo projectInfo(
            String owner, List<String> repeaterTabs, android.os.CancellationSignal cancellation)
            throws IOException {
        if (cancellation != null) cancellation.throwIfCanceled();
        SQLiteDatabase db = getReadableDatabase();
        Project project;
        try (Cursor c =
                db.rawQuery(
                        "SELECT id,name,created,updated,request_count,total_bytes FROM projects WHERE id=?",
                        new String[] {owner},
                        cancellation)) {
            if (!c.moveToFirst()) throw new IOException("Project no longer exists");
            project =
                    new Project(
                            c.getString(0),
                            c.getString(1),
                            c.getLong(2),
                            c.getLong(3),
                            c.getLong(4),
                            c.getLong(5));
        }
        long hosts, lastRequest = -1;
        try (Cursor c =
                db.rawQuery(
                        "SELECT COUNT(*) FROM (SELECT DISTINCT host FROM history WHERE project_id=? AND host!='')",
                        new String[] {owner},
                        cancellation)) {
            c.moveToFirst();
            hosts = c.getLong(0);
        }
        try (Cursor c =
                db.rawQuery(
                        "SELECT time FROM history WHERE project_id=? ORDER BY time DESC,sequence DESC LIMIT 1",
                        new String[] {owner},
                        cancellation)) {
            if (c.moveToFirst()) lastRequest = c.getLong(0);
        }
        Set<String> references = new HashSet<>();
        try (Cursor c =
                db.rawQuery(
                        "SELECT request_body,response_body FROM history WHERE project_id=? UNION ALL SELECT original_request_body,original_response_body FROM history WHERE project_id=? UNION ALL SELECT request_body,response_body FROM intruder_results WHERE project_id=?",
                        new String[] {owner, owner, owner},
                        cancellation)) {
            while (c.moveToNext())
                for (int i = 0; i < 2; i++) {
                    String name = c.getString(i);
                    if (name != null && name.matches("[a-zA-Z0-9-]+")) references.add(name);
                }
        }
        Set<String> inodes = new HashSet<>();
        long bodyStorage = 0;
        for (String name : references) {
            if (cancellation != null) cancellation.throwIfCanceled();
            bodyStorage += allocated(new File(bodies, name), inodes);
        }
        if (!owner.matches("[a-zA-Z0-9-]+")) throw new IOException("Invalid project identifier");
        long workspaceStorage =
                atomicStorage(new File(bodies, owner + "-workspace"), inodes)
                        + atomicStorage(new File(bodies, owner + "-workspace-scope"), inodes)
                        + atomicStorage(
                                new File(bodies, owner + "-workspace-match-replace"), inodes)
                        + atomicStorage(new File(bodies, owner + "-workspace-capture"), inodes);
        File[] repeaterFiles =
                bodies.listFiles((root, name) -> name.startsWith(owner + "-workspace-repeater-"));
        if (repeaterFiles != null)
            for (File file : repeaterFiles) {
                if (cancellation != null) cancellation.throwIfCanceled();
                workspaceStorage += allocated(file, inodes);
            }
        File[] sidecars =
                bodies.listFiles((root, name) -> name.startsWith(owner + "-workspace-body-"));
        if (sidecars != null)
            for (File file : sidecars) {
                if (cancellation != null) cancellation.throwIfCanceled();
                workspaceStorage += allocated(file, inodes);
            }
        File intruder = new File(new File(bodies, "intruder"), owner);
        if (intruder.exists())
            try (var paths = Files.walk(intruder.toPath())) {
                for (var path : paths.toList()) {
                    if (cancellation != null) cancellation.throwIfCanceled();
                    if (Files.isRegularFile(path))
                        workspaceStorage += allocated(path.toFile(), inodes);
                }
            }
        return new ProjectInfo(
                project,
                hosts,
                repeaterTabs.size(),
                lastRequest,
                bodyStorage,
                workspaceStorage,
                System.currentTimeMillis());
    }

    private long atomicStorage(File file, Set<String> inodes) throws IOException {
        return allocated(file, inodes)
                + allocated(new File(file.getPath() + ".bak"), inodes)
                + allocated(new File(file.getPath() + ".new"), inodes);
    }

    private long allocated(File file, Set<String> inodes) throws IOException {
        try {
            android.system.StructStat stat = android.system.Os.stat(file.getPath());
            return android.system.OsConstants.S_ISREG(stat.st_mode)
                            && inodes.add(stat.st_dev + ":" + stat.st_ino)
                    ? stat.st_blocks * 512L
                    : 0;
        } catch (android.system.ErrnoException e) {
            if (e.errno == android.system.OsConstants.ENOENT) return 0;
            throw new IOException("Cannot measure project files", e);
        }
    }

    boolean exists(String id) {
        try (Cursor c =
                getReadableDatabase()
                        .rawQuery("SELECT 1 FROM projects WHERE id=?", new String[] {id})) {
            return c.moveToFirst();
        }
    }

    Project createProject(String name) {
        name = name.trim();
        if (name.isEmpty() || name.length() > 80)
            throw new IllegalArgumentException("Use a project name between 1 and 80 characters");
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put("id", id);
        values.put("name", name);
        values.put("created", now);
        values.put("updated", now);
        try {
            getWritableDatabase().insertOrThrow("projects", null, values);
        } catch (SQLiteConstraintException e) {
            throw new IllegalArgumentException("A project with this name already exists");
        }
        return new Project(id, name, now, now, 0, 0);
    }

    void touchProject(String id) {
        getWritableDatabase()
                .execSQL(
                        "UPDATE projects SET updated=? WHERE id=?",
                        new Object[] {System.currentTimeMillis(), id});
    }

    void renameProject(String id, String name) {
        name = name.trim();
        if (name.isEmpty() || name.length() > 80)
            throw new IllegalArgumentException("Use a project name between 1 and 80 characters");
        ContentValues values = new ContentValues();
        values.put("name", name);
        try {
            if (getWritableDatabase().update("projects", values, "id=?", new String[] {id}) == 0)
                throw new IllegalArgumentException("Project no longer exists");
        } catch (SQLiteConstraintException e) {
            throw new IllegalArgumentException("A project with this name already exists");
        }
    }

    void deleteProject(String id) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("notes_current", "project_id=?", new String[] {id});
            db.delete("notes", "project_id=?", new String[] {id});
            db.delete("history", "project_id=?", new String[] {id});
            db.delete("projects", "id=?", new String[] {id});
            db.execSQL(
                    "DELETE FROM history_search WHERE history_id IN (SELECT id FROM history_cleared WHERE project_id=?)",
                    new Object[] {id});
            db.delete("history_search_garbage", "project_id=?", new String[] {id});
            db.delete("history_cleared", "project_id=?", new String[] {id});
            db.delete("history_body_garbage", "project_id=?", new String[] {id});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        new android.util.AtomicFile(new File(bodies, id + "-workspace")).delete();
        new android.util.AtomicFile(new File(bodies, id + "-workspace-scope")).delete();
        new android.util.AtomicFile(new File(bodies, id + "-workspace-match-replace")).delete();
        new android.util.AtomicFile(new File(bodies, id + "-workspace-capture")).delete();
        capturePolicies.remove(id);
        cleanupRepeaterResponses(id, Set.of());
        RequestFiles.cleanup(bodies, id + "-workspace-body-", Set.of());
        cleanup(db);
    }

    Exchange browserResource(String owner, String address) throws Exception {
        try (Cursor cursor =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT id FROM history WHERE project_id=? AND source='Browser' AND url=? AND method='GET' AND status BETWEEN 200 AND 299 ORDER BY sequence DESC LIMIT 1",
                                new String[] {owner, address})) {
            return cursor.moveToFirst() ? get(owner, cursor.getString(0)) : null;
        }
    }

    Exchange recentDownload(String owner, String address, long after) throws Exception {
        java.net.URI target = HttpCodec.uri(address);
        try (Cursor c =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT id,url FROM history WHERE project_id=? AND source='Browser' AND method!='HEAD' AND time>=? ORDER BY time DESC,sequence DESC",
                                new String[] {owner, String.valueOf(after)})) {
            while (c.moveToNext())
                if (DownloadController.sameResource(target, HttpCodec.uri(c.getString(1))))
                    return get(owner, c.getString(0));
        }
        return null;
    }

    void recoverInterrupted() {
        SQLiteDatabase db = getWritableDatabase();
        Set<String> owners = new HashSet<>();
        db.beginTransaction();
        try {
            try (Cursor c =
                    db.rawQuery(
                            "SELECT id,project_id,method,url,status,source FROM history WHERE state IN ('Pending','In progress')",
                            null)) {
                while (c.moveToNext()) {
                    ContentValues v = new ContentValues();
                    v.put("state", "Interrupted");
                    v.put("error", "Capture interrupted before completion");
                    v.put(
                            "search_text",
                            HistoryQuery.searchable(
                                    s(c, "method"),
                                    s(c, "url"),
                                    s(c, "status"),
                                    "Interrupted",
                                    s(c, "source")));
                    db.update("history", v, "id=?", new String[] {s(c, "id")});
                    owners.add(s(c, "project_id"));
                    String metadata =
                            s(c, "method")
                                    + " "
                                    + s(c, "url")
                                    + " "
                                    + s(c, "status")
                                    + " Interrupted "
                                    + s(c, "source");
                    ContentValues search = new ContentValues();
                    search.put("content", metadata);
                    search.put("folded", metadata.toLowerCase(Locale.ROOT));
                    db.update(
                            "history_search",
                            search,
                            "history_id=? AND part=4",
                            new String[] {s(c, "id")});
                }
            }
            for (String owner : owners)
                db.execSQL(
                        "UPDATE projects SET revision=revision+1 WHERE id=?", new Object[] {owner});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        cleanup(getWritableDatabase());
    }

    synchronized void storageInterrupted(String owner, long through) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("state", "Capture interrupted");
            values.put(
                    "error",
                    "Capture interrupted by insufficient device storage. The browser may have continued receiving the response.");
            int count =
                    db.update(
                            "history",
                            values,
                            "project_id=? AND time<=? AND state IN ('In progress','Pending')",
                            new String[] {owner, Long.toString(through)});
            if (count > 0)
                db.execSQL(
                        "UPDATE projects SET revision=revision+1 WHERE id=?", new Object[] {owner});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    long save(Exchange x) throws IOException {
        return save("default", x);
    }

    long save(String project, Exchange x) throws IOException {
        Change change = saveChange(project, x);
        return change.after() == null ? 0 : change.after().sequenceNumber();
    }

    record Change(
            String project,
            Exchange before,
            Exchange after,
            long revision,
            boolean sitemapVisible) {
        Change(String project, Exchange before, Exchange after, long revision) {
            this(project, before, after, revision, true);
        }
    }

    synchronized Change saveChange(String project, Exchange x) throws IOException {
        return saveChange(project, x, capturePolicy(project));
    }

    synchronized Change saveChange(String project, Exchange incoming, CapturePolicy policy)
            throws IOException {
        Exchange x = incoming;
        if (!exists(project) || wasCleared(project, x.id()))
            return new Change(
                    project, null, null, 0); // Late callbacks cannot resurrect a deleted project.
        ContentValues values = new ContentValues();
        values.put("id", x.id());
        values.put("project_id", project);
        values.put("time", x.time());
        values.put("source", x.source());
        values.put("request_protocol", x.request().protocol().text);
        values.put("request_trailers", headerText(x.request().trailers()));
        values.put("method", x.request().method());
        values.put("url", x.request().uri().toString());
        values.put("path", HistoryQuery.path(x));
        values.put("query", HistoryQuery.query(x));
        values.put("origin", SitemapNode.origin(x.request().uri()));
        values.put("host", HistoryQuery.host(x));
        values.put("extension", HistoryQuery.extension(x));
        values.put("search_text", HistoryQuery.searchable(x));
        values.put("response_length", x.responseBytes());
        List<String> previous = new ArrayList<>();
        Exchange before = null;
        boolean sitemapVisible = true, hasOriginalRequest = false, hasOriginalResponse = false;
        try (Cursor c =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT "
                                        + SUMMARY
                                        + ",request_body,response_body,sitemap_visible,original_request_head,original_response_head,capture_policy FROM history WHERE id=? AND project_id=?",
                                new String[] {x.id(), project})) {
            if (c.moveToFirst()) {
                policy =
                        c.isNull(c.getColumnIndexOrThrow("capture_policy"))
                                ? CapturePolicy.DEFAULT
                                : CapturePolicy.decode(s(c, "capture_policy"));
                hasOriginalRequest = !c.isNull(c.getColumnIndexOrThrow("original_request_head"));
                hasOriginalResponse = !c.isNull(c.getColumnIndexOrThrow("original_response_head"));
                sitemapVisible = c.getInt(c.getColumnIndexOrThrow("sitemap_visible")) != 0;
                before = readRow(c, false);
                previous.add(s(c, "request_body"));
                if (!c.isNull(c.getColumnIndexOrThrow("response_body")))
                    previous.add(s(c, "response_body"));
            }
        }
        x = policy.apply(incoming);
        values.put("capture_policy", policy.encode());
        values.put("request_quiet", x.quietRequest() ? 1 : 0);
        values.put("response_quiet", x.quietResponse() ? 1 : 0);
        String bodyRevision = x.id() + "-" + UUID.randomUUID();
        SQLiteDatabase db = getWritableDatabase();
        boolean committed = false;
        try {
            values.put("request_headers", headerText(x.request().headers()));
            values.put(
                    "request_body",
                    writeBody(bodyRevision + "-request", x.request().content(), x.id()));
            if (x.response() != null) {
                values.put("response_protocol", x.response().protocol().text);
                values.put("response_trailers", headerText(x.response().trailers()));
                values.put("status", x.response().status());
                values.put("reason", x.response().reason());
                values.put("response_headers", headerText(x.response().headers()));
                values.put(
                        "response_body",
                        writeBody(bodyRevision + "-response", x.response().content(), x.id()));
            } else {
                values.putNull("status");
                values.putNull("reason");
                values.putNull("response_headers");
                values.putNull("response_body");
                values.put("response_protocol", "HTTP/1.1");
                values.put("response_trailers", "");
            }
            if (x.originalRequest() != null && !hasOriginalRequest) {
                Request original = x.originalRequest();
                values.put("original_request_head", originalHead(original));
                values.put(
                        "original_request_body",
                        writeBody(bodyRevision + "-original-request", original.content(), x.id()));
            }
            if (x.originalResponse() != null && !hasOriginalResponse) {
                Response original = x.originalResponse();
                values.put("original_response_head", originalHead(original));
                values.put(
                        "original_response_body",
                        writeBody(bodyRevision + "-original-response", original.content(), x.id()));
            }
            values.put("bytes", x.bytes());
            values.put("state", x.state());
            values.put("duration", x.durationMs());
            values.put("error", x.error());
            long sequence = before == null ? 0 : before.sequenceNumber(), revision;
            db.beginTransaction();
            try {
                if (sequence == 0) {
                    try (Cursor c =
                            db.rawQuery(
                                    "SELECT next_sequence FROM projects WHERE id=?",
                                    new String[] {project})) {
                        if (!c.moveToFirst()) return new Change(project, null, null, 0);
                        sequence = c.getLong(0);
                    }
                    db.execSQL(
                            "UPDATE projects SET next_sequence=? WHERE id=?",
                            new Object[] {sequence + 1, project});
                }
                values.put("sequence", sequence);
                if (before == null) db.insertOrThrow("history", null, values);
                else
                    db.update(
                            "history",
                            values,
                            "id=? AND project_id=?",
                            new String[] {x.id(), project});
                indexSearch(db, x);
                db.execSQL(
                        "UPDATE projects SET updated=?,request_count=request_count+?,total_bytes=total_bytes+?,revision=revision+1 WHERE id=?",
                        new Object[] {
                            System.currentTimeMillis(),
                            before == null ? 1 : 0,
                            x.bytes() - (before == null ? 0 : before.bytes()),
                            project
                        });
                try (Cursor c =
                        db.rawQuery(
                                "SELECT revision FROM projects WHERE id=?",
                                new String[] {project})) {
                    c.moveToFirst();
                    revision = c.getLong(0);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            committed = true;
            // An enclosing transaction can still roll back. Its old files must remain intact.
            if (!db.inTransaction())
                for (String obsolete : previous) deleteObsoleteBody(db, x.id(), obsolete);
            return new Change(
                    project,
                    before,
                    x.summary().withSequenceNumber(sequence),
                    revision,
                    sitemapVisible);
        } finally {
            if (!committed && !db.inTransaction()) {
                deleteObsoleteBody(db, x.id(), bodyRevision + "-request");
                deleteObsoleteBody(db, x.id(), bodyRevision + "-response");
                deleteObsoleteBody(db, x.id(), bodyRevision + "-original-request");
                deleteObsoleteBody(db, x.id(), bodyRevision + "-original-response");
                for (String part :
                        List.of("request", "response", "original-request", "original-response"))
                    deleteObsoleteBody(db, x.id(), bodyRevision + "-" + part + "-capture");
            }
        }
    }

    private boolean wasCleared(String project, String id) {
        try (Cursor cursor =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT 1 FROM history_cleared WHERE id=? AND project_id=?",
                                new String[] {id, project})) {
            return cursor.moveToFirst();
        }
    }

    private void deleteObsoleteBody(SQLiteDatabase db, String id, String name) {
        if (name == null || name.isEmpty() || !name.matches("[a-zA-Z0-9-]+")) return;
        try {
            try (Cursor current =
                    db.rawQuery(
                            "SELECT 1 FROM history WHERE id=? AND (request_body=? OR response_body=? OR original_request_body=? OR original_response_body=?) LIMIT 1",
                            new String[] {id, name, name, name, name})) {
                if (current.moveToFirst()) return;
            }
            try (Cursor retained =
                    db.rawQuery(
                            "SELECT 1 FROM intruder_results WHERE request_body=? OR response_body=? LIMIT 1",
                            new String[] {name, name})) {
                if (!retained.moveToFirst())
                    new android.util.AtomicFile(new File(bodies, name)).delete();
            }
        } catch (android.database.sqlite.SQLiteException unavailable) {
            /* Keep files on ambiguous commit/cleanup failures; startup retries reclamation. */
        }
    }

    List<Exchange> load() {
        return read(
                "SELECT * FROM history WHERE project_id='default' ORDER BY time DESC,sequence DESC,id DESC",
                new String[] {},
                true);
    }

    static final String SUMMARY =
            "id,time,source,method,url,status,reason,state,duration,error,bytes,sequence,request_protocol,response_protocol,response_length";

    record Page(
            List<Exchange> items,
            boolean hasMore,
            long total,
            long revision,
            HistoryQuery.Position next) {}

    private record CountKey(String project, HistoryQuery query) {}

    private record QueryCount(long revision, long total) {}

    private final Map<CountKey, QueryCount> queryCounts =
            new LinkedHashMap<>(16, .75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<CountKey, QueryCount> entry) {
                    return size() > 32;
                }
            };

    long count(String project, String query) {
        return count(project, HistoryQuery.all().withText(query), null);
    }

    private long count(String project, HistoryQuery query, android.os.CancellationSignal signal) {
        var spec = query.sql(project, null);
        String sql =
                query.unfiltered()
                        ? "SELECT request_count FROM projects WHERE id=?"
                        : "SELECT COUNT(*) FROM history WHERE " + spec.where();
        try (Cursor c =
                getReadableDatabase()
                        .rawQuery(sql, spec.arguments().toArray(new String[0]), signal)) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        }
    }

    List<Exchange> page(String project, String text, Exchange before) {
        HistoryQuery query = HistoryQuery.all().withText(text);
        return page(project, query, before == null ? null : query.position(before), 100, null)
                .items();
    }

    Page page(
            String project,
            HistoryQuery query,
            HistoryQuery.Position before,
            int limit,
            android.os.CancellationSignal signal) {
        if (limit < 1 || limit == Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid history page size");
        SQLiteDatabase db = getReadableDatabase();
        // Never publish counts from a caller's transaction: it may still roll back.
        boolean filtered = !query.unfiltered();
        CountKey key = null;
        QueryCount cached = null;
        if (filtered && !db.inTransaction()) {
            key =
                    new CountKey(
                            project,
                            new HistoryQuery.Builder(query)
                                    .order(HistoryQuery.Sort.TIME, false)
                                    .build());
            synchronized (queryCounts) {
                cached = queryCounts.get(key);
            }
        }
        var window = query.sql(project, before);
        var filter = filtered && before != null ? query.sql(project, null) : window;
        String total =
                filtered
                        ? "(SELECT COUNT(*) FROM history WHERE " + filter.where() + ")"
                        : "request_count";
        if (cached != null) total = "CASE WHEN revision=? THEN ? ELSE " + total + " END";
        String sql =
                "WITH meta AS (SELECT revision AS archive_revision,"
                        + total
                        + " AS total FROM projects WHERE id=?),slice AS (SELECT "
                        + SUMMARY
                        + ","
                        + query.sort.column
                        + " AS sort_key FROM history WHERE "
                        + window.where()
                        + " ORDER BY "
                        + window.order()
                        + " LIMIT ?) SELECT slice.*,meta.total AS total,meta.archive_revision AS archive_revision"
                        + " FROM meta LEFT JOIN slice ON 1=1 ORDER BY sort_key"
                        + (query.ascending ? " ASC" : " DESC")
                        + ",sequence"
                        + (query.ascending ? " ASC" : " DESC");
        // Compare the revision inside the same SQLite snapshot as the page. Concurrent
        // captures/deletes force a recount instead of combining a stale total with fresh rows.
        List<String> args = new ArrayList<>();
        if (cached != null) {
            args.add(Long.toString(cached.revision()));
            args.add(Long.toString(cached.total()));
        }
        if (filtered) args.addAll(filter.arguments());
        args.add(project);
        args.addAll(window.arguments());
        args.add(Integer.toString(limit + 1));
        List<Exchange> items = new ArrayList<>();
        long totalCount = 0, revision = 0;
        int raw = 0;
        HistoryQuery.Position next = before;
        boolean more = false;
        try (Cursor c = db.rawQuery(sql, args.toArray(new String[0]), signal)) {
            while (c.moveToNext()) {
                totalCount = n(c, "total");
                revision = n(c, "archive_revision");
                if (c.isNull(c.getColumnIndexOrThrow("id"))) continue;
                if (++raw > limit) {
                    more = true;
                    break;
                }
                next = new HistoryQuery.Position(s(c, "sort_key"), n(c, "sequence"));
                try {
                    items.add(readRow(c, false));
                } catch (RuntimeException | IOException ignored) {
                }
            }
        }
        if (key != null)
            synchronized (queryCounts) {
                queryCounts.put(key, new QueryCount(revision, totalCount));
            }
        return new Page(List.copyOf(items), more, totalCount, revision, next);
    }

    Exchange get(String project, String id) throws IOException {
        Exchange item = find(project, id);
        if (item == null) throw new IOException("This request is no longer available");
        return item;
    }

    Exchange find(String project, String id) {
        List<Exchange> items =
                read(
                        "SELECT * FROM history WHERE project_id=? AND id=?",
                        new String[] {project, id},
                        true);
        return items.isEmpty() ? null : items.get(0);
    }

    private List<Exchange> read(String sql, String[] args, boolean full) {
        List<Exchange> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                try {
                    result.add(readRow(c, full));
                } catch (RuntimeException | IOException ignored) {
                    /* One damaged row must not prevent opening the project. */
                }
            }
        }
        return result;
    }

    Exchange readRow(Cursor c, boolean full) throws IOException {
        Request request =
                new Request(
                        s(c, "method"),
                        URI.create(s(c, "url")),
                        full ? headers(s(c, "request_headers")) : List.of(),
                        full ? readStoredBody(s(c, "request_body")) : MessageBody.of(new byte[0]),
                        Protocol.parse(s(c, "request_protocol")),
                        full ? headers(s(c, "request_trailers")) : List.of());
        Response response =
                c.isNull(c.getColumnIndexOrThrow("status"))
                        ? null
                        : new Response(
                                (int) n(c, "status"),
                                s(c, "reason"),
                                full ? headers(s(c, "response_headers")) : List.of(),
                                full
                                        ? readStoredBody(s(c, "response_body"))
                                        : MessageBody.of(new byte[0]),
                                Protocol.parse(s(c, "response_protocol")),
                                full ? headers(s(c, "response_trailers")) : List.of());
        return new Exchange(
                s(c, "id"),
                n(c, "time"),
                s(c, "source"),
                request,
                response,
                englishState(s(c, "state")),
                n(c, "duration"),
                s(c, "error"),
                n(c, "bytes"),
                response == null ? -1 : n(c, "response_length"),
                n(c, "sequence"),
                full ? originalRequest(c) : null,
                full ? originalResponse(c) : null,
                quiet(c, "request_quiet"),
                quiet(c, "response_quiet"));
    }

    private boolean quiet(Cursor c, String column) {
        int index = c.getColumnIndex(column);
        return index >= 0 && !c.isNull(index) && c.getInt(index) != 0;
    }

    private String originalHead(Request value) throws IOException {
        return originalHead(value.headers(), value.trailers(), value.protocol())
                .putValue("method", value.method())
                .putValue("url", value.uri().toString())
                .text();
    }

    private String originalHead(Response value) throws IOException {
        return originalHead(value.headers(), value.trailers(), value.protocol())
                .putValue("status", value.status())
                .putValue("reason", value.reason())
                .text();
    }

    private static final class OriginalHead {
        final org.json.JSONObject json = new org.json.JSONObject();

        OriginalHead putValue(String key, Object value) throws IOException {
            try {
                json.put(key, value);
                return this;
            } catch (org.json.JSONException error) {
                throw new IOException("Cannot save original message", error);
            }
        }

        String text() {
            return json.toString();
        }
    }

    private OriginalHead originalHead(
            List<Header> headers, List<Header> trailers, Protocol protocol) throws IOException {
        return new OriginalHead()
                .putValue("headers", headerText(headers))
                .putValue("trailers", headerText(trailers))
                .putValue("protocol", protocol.text);
    }

    private Request originalRequest(Cursor cursor) throws IOException {
        int column = cursor.getColumnIndex("original_request_head");
        if (column < 0 || cursor.isNull(column)) return null;
        try {
            var head = new org.json.JSONObject(s(cursor, "original_request_head"));
            return new Request(
                    head.getString("method"),
                    URI.create(head.getString("url")),
                    headers(head.getString("headers")),
                    readStoredBody(s(cursor, "original_request_body")),
                    Protocol.parse(head.getString("protocol")),
                    headers(head.getString("trailers")));
        } catch (org.json.JSONException | IllegalArgumentException error) {
            throw new IOException("Cannot read original request", error);
        }
    }

    private Response originalResponse(Cursor cursor) throws IOException {
        int column = cursor.getColumnIndex("original_response_head");
        if (column < 0 || cursor.isNull(column)) return null;
        try {
            var head = new org.json.JSONObject(s(cursor, "original_response_head"));
            return new Response(
                    head.getInt("status"),
                    head.getString("reason"),
                    headers(head.getString("headers")),
                    readStoredBody(s(cursor, "original_response_body")),
                    Protocol.parse(head.getString("protocol")),
                    headers(head.getString("trailers")));
        } catch (org.json.JSONException error) {
            throw new IOException("Cannot read original response", error);
        }
    }

    private long bodyFileLength(String name) {
        if ("".equals(name)) return 0;
        if (name == null || !name.matches("[a-zA-Z0-9-]+")) return -2;
        File file = new File(bodies, name);
        return file.isFile() ? file.length() : -2;
    }

    void saveWorkspace(String project, Workspace workspace) throws Exception {
        if (!exists(project)) return;
        android.util.AtomicFile file =
                new android.util.AtomicFile(new File(bodies, project + "-workspace"));
        byte[] encoded = workspace.encode(bodies, project);
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(encoded);
            file.finishWrite(stream);
        } catch (Exception e) {
            file.failWrite(stream);
            throw e;
        }
        Set<String> retained = new HashSet<>();
        for (var tab : workspace.repeater().tabs()) {
            retained.add(repeaterFile(project, tab.id()).getName());
            for (var version : tab.history())
                retained.add(repeaterFile(project, version.key()).getName());
            if (!tab.responseId().isEmpty() && !atomicExists(repeaterFile(project, tab.id()))) {
                Exchange capture = find(project, tab.responseId());
                if (capture != null && capture.response() != null)
                    saveRepeaterResponse(project, tab.id(), capture.response(), tab.responseId());
            }
        }
        cleanupRepeaterResponses(project, retained);
        RequestFiles.cleanup(
                bodies, project + "-workspace-body-", RequestFiles.references(encoded));
    }

    private File repeaterFile(String project, String tab) {
        if (!project.matches("[a-zA-Z0-9-]+") || !tab.matches("[a-zA-Z0-9-]+"))
            throw new IllegalArgumentException("Invalid Repeater identifier");
        return new File(bodies, project + "-workspace-repeater-" + tab);
    }

    private void cleanupRepeaterResponses(String project, Set<String> retained) {
        File[] files = bodies.listFiles();
        if (files != null)
            for (File f : files) {
                String base = f.getName().replaceFirst("\\.(?:bak|new)$", "");
                if (base.startsWith(project + "-workspace-repeater-") && !retained.contains(base))
                    new android.util.AtomicFile(new File(bodies, base)).delete();
            }
    }

    private static boolean atomicExists(File file) {
        return file.exists() || new File(file.getPath() + ".bak").exists();
    }

    void saveRepeaterResponse(String project, String tab, Response response) throws Exception {
        saveRepeaterResponse(project, tab, response, "");
    }

    void saveRepeaterResponse(String project, String tab, Response response, String exchangeId)
            throws Exception {
        android.util.AtomicFile file = new android.util.AtomicFile(repeaterFile(project, tab));
        if (response == null) {
            file.delete();
            return;
        }
        byte[] head =
                new org.json.JSONObject()
                        .put("exchangeId", exchangeId)
                        .put("status", response.status())
                        .put("reason", response.reason())
                        .put("headers", headerText(response.headers()))
                        .put("protocol", response.protocol().text)
                        .put("trailers", headerText(response.trailers()))
                        .toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        FileOutputStream stream = file.startWrite();
        try {
            DataOutputStream out = new DataOutputStream(stream);
            out.writeInt(head.length);
            out.write(head);
            if (response.content().length() > Integer.MAX_VALUE)
                throw new IOException("Response exceeds workspace file size limit");
            out.writeInt((int) response.content().length());
            response.content().copyTo(out);
            out.flush();
            file.finishWrite(stream);
        } catch (Exception e) {
            file.failWrite(stream);
            throw e;
        }
    }

    Response repeaterResponse(String project, String tab) throws Exception {
        return repeaterResponse(project, tab, "");
    }

    Response repeaterResponse(String project, String tab, String expectedId) throws Exception {
        android.util.AtomicFile file = new android.util.AtomicFile(repeaterFile(project, tab));
        if (!atomicExists(file.getBaseFile())) return null;
        try (DataInputStream in = new DataInputStream(file.openRead())) {
            int length = in.readInt();
            if (length < 0 || length > 1024 * 1024)
                throw new IOException("Invalid response headers");
            byte[] head = new byte[length];
            in.readFully(head);
            var json =
                    new org.json.JSONObject(
                            new String(head, java.nio.charset.StandardCharsets.UTF_8));
            // An atomic write failure can leave the previous sidecar intact while workspace
            // metadata advances. Never present that older body as the newer response.
            String savedId = json.optString("exchangeId", "");
            if (!savedId.isEmpty() && !expectedId.isEmpty() && !savedId.equals(expectedId))
                return null;
            int offset = 4 + length + 4;
            length = in.readInt();
            if (length < 0) throw new IOException("Invalid response body");
            MessageBody body = MessageBody.fileRange(file.getBaseFile(), offset, length);
            return new Response(
                    json.getInt("status"),
                    json.getString("reason"),
                    headers(json.getString("headers")),
                    body,
                    Protocol.parse(json.getString("protocol")),
                    headers(json.optString("trailers", "")));
        }
    }

    private final Map<String, CapturePolicy> capturePolicies = new HashMap<>();

    synchronized CapturePolicy capturePolicy(String project) throws IOException {
        CapturePolicy cached = capturePolicies.get(project);
        if (cached != null) return cached;
        var file = new android.util.AtomicFile(new File(bodies, project + "-workspace-capture"));
        CapturePolicy policy = CapturePolicy.DEFAULT;
        if (atomicExists(file.getBaseFile()))
            try {
                var json =
                        new org.json.JSONObject(
                                new String(
                                        file.readFully(), java.nio.charset.StandardCharsets.UTF_8));
                policy =
                        new CapturePolicy(
                                CapturePolicy.Bodies.valueOf(json.getString("bodies")),
                                json.getLong("limit"));
            } catch (org.json.JSONException | IllegalArgumentException invalid) {
                throw new IOException("Cannot read project capture settings", invalid);
            }
        capturePolicies.put(project, policy);
        return policy;
    }

    synchronized void saveCapturePolicy(String project, CapturePolicy policy) throws Exception {
        if (!exists(project)) throw new IOException("Project no longer exists");
        StorageGuard.requireWritable();
        var file = new android.util.AtomicFile(new File(bodies, project + "-workspace-capture"));
        byte[] bytes =
                new org.json.JSONObject()
                        .put("bodies", policy.bodies().name())
                        .put("limit", policy.limit())
                        .toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(bytes);
            file.finishWrite(stream);
        } catch (Exception error) {
            file.failWrite(stream);
            throw error;
        }
        capturePolicies.put(project, policy);
    }

    List<MatchReplace.Rule> matchReplace(String project) throws Exception {
        var file =
                new android.util.AtomicFile(new File(bodies, project + "-workspace-match-replace"));
        if (atomicExists(file.getBaseFile())) {
            String saved = new String(file.readFully(), java.nio.charset.StandardCharsets.UTF_8);
            if (saved.stripLeading().startsWith("{"))
                return MatchReplaceCodec.decode(
                        new org.json.JSONObject(saved).getJSONArray("rules"));
            List<MatchReplace.Rule> existing =
                    MatchReplaceCodec.decode(new org.json.JSONArray(saved));
            List<MatchReplace.Rule> migrated = MatchReplace.withPrivacyDefault(existing);
            try {
                new MatchReplace(migrated, ScopeRules.EMPTY);
            } catch (IllegalArgumentException full) {
                migrated = existing;
            }
            // Existing projects receive the preset once, without replacing their rules.
            saveInitialMatchReplace(project, migrated);
            return migrated;
        }
        List<MatchReplace.Rule> defaults = List.of(MatchReplace.privacyHeaderRule());
        saveInitialMatchReplace(project, defaults);
        return defaults;
    }

    private void saveInitialMatchReplace(String project, List<MatchReplace.Rule> rules)
            throws Exception {
        // Reading a project must remain possible when the device cannot persist the migration.
        // Explicit user saves still report errors; initialization retries on the next open.
        try {
            saveMatchReplace(project, rules);
        } catch (IOException failure) {
            StorageGuard.report(failure);
        }
    }

    void saveMatchReplace(String project, List<MatchReplace.Rule> rules) throws Exception {
        StorageGuard.requireWritable();
        var file =
                new android.util.AtomicFile(new File(bodies, project + "-workspace-match-replace"));
        byte[] bytes =
                new org.json.JSONObject()
                        .put("version", 1)
                        .put("rules", MatchReplaceCodec.encode(rules))
                        .toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(bytes);
            file.finishWrite(stream);
        } catch (Exception error) {
            file.failWrite(stream);
            throw error;
        }
    }

    record ProjectScope(
            ScopeRules rules,
            boolean intercept,
            InterceptFilters requestFilters,
            InterceptFilters responseFilters) {
        ProjectScope(ScopeRules rules, boolean intercept) {
            this(rules, intercept, InterceptFilters.ALL, InterceptFilters.ALL);
        }
    }

    ProjectScope projectScope(String project) throws Exception {
        var file = new android.util.AtomicFile(new File(bodies, project + "-workspace-scope"));
        if (!atomicExists(file.getBaseFile())) return new ProjectScope(ScopeRules.EMPTY, false);
        var json =
                new org.json.JSONObject(
                        new String(file.readFully(), java.nio.charset.StandardCharsets.UTF_8));
        List<String> included = new ArrayList<>(), excluded = new ArrayList<>();
        var in = json.getJSONArray("included");
        var out = json.getJSONArray("excluded");
        for (int i = 0; i < in.length(); i++) included.add(in.getString(i));
        for (int i = 0; i < out.length(); i++) excluded.add(out.getString(i));
        return new ProjectScope(
                new ScopeRules(included, excluded),
                json.optBoolean("intercept"),
                InterceptFiltersCodec.decode(json.optJSONObject("request_filters")),
                InterceptFiltersCodec.decode(json.optJSONObject("response_filters")));
    }

    void saveProjectScope(String project, ProjectScope scope) throws Exception {
        if (!exists(project)) throw new IllegalArgumentException("Project no longer exists");
        var json =
                new org.json.JSONObject()
                        .put("included", new org.json.JSONArray(scope.rules().included))
                        .put("excluded", new org.json.JSONArray(scope.rules().excluded))
                        .put("intercept", scope.intercept())
                        .put(
                                "request_filters",
                                InterceptFiltersCodec.encode(scope.requestFilters()))
                        .put(
                                "response_filters",
                                InterceptFiltersCodec.encode(scope.responseFilters()));
        var file = new android.util.AtomicFile(new File(bodies, project + "-workspace-scope"));
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(json.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (Exception e) {
            file.failWrite(stream);
            throw e;
        }
    }

    Workspace workspace(String project) throws Exception {
        android.util.AtomicFile file =
                new android.util.AtomicFile(new File(bodies, project + "-workspace"));
        if (!atomicExists(file.getBaseFile())) return Workspace.empty();
        return Workspace.decode(file.readFully(), bodies, project);
    }

    static List<Header> headers(String raw) {
        List<Header> result = new ArrayList<>();
        for (String line : raw.split("\n")) {
            int at = line.indexOf(':');
            if (at > 0)
                result.add(new Header(line.substring(0, at), line.substring(at + 1).trim()));
        }
        return List.copyOf(result);
    }

    private static String englishState(String value) {
        return switch (value) {
            case "In attesa" -> "Pending";
            case "In corso" -> "In progress";
            case "Completata" -> "Completed";
            case "Scartata" -> "Dropped";
            case "Errore" -> "Error";
            default -> value;
        };
    }

    private static String s(Cursor c, String key) {
        String value = c.getString(c.getColumnIndexOrThrow(key));
        return value == null ? "" : value;
    }

    private static long n(Cursor c, String key) {
        return c.getLong(c.getColumnIndexOrThrow(key));
    }

    private String writeBody(String name, MessageBody body, String exchange) throws IOException {
        if (!body.omission().isEmpty()) {
            if (body.length() == 0)
                return "@omitted:"
                        + Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(
                                        body.omission()
                                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            name += "-capture";
            var file = new android.util.AtomicFile(new File(bodies, name));
            FileOutputStream stream = file.startWrite();
            try {
                DataOutputStream out = new DataOutputStream(stream);
                out.writeInt(0x4c434150);
                out.writeUTF(body.omission());
                out.writeLong(body.length());
                body.copyTo(out);
                out.flush();
                file.finishWrite(stream);
                return name;
            } catch (IOException error) {
                file.failWrite(stream);
                throw error;
            }
        }
        String stored = body.storedName(bodies, exchange);
        if (stored != null) return stored;
        if (body.length() == 0) return "";
        if (body.promote(new File(bodies, name))) return name;
        android.util.AtomicFile file = new android.util.AtomicFile(new File(bodies, name));
        FileOutputStream stream = file.startWrite();
        try {
            body.copyTo(stream);
            file.finishWrite(stream);
            return name;
        } catch (IOException error) {
            file.failWrite(stream);
            throw error;
        }
    }

    private MessageBody readStoredBody(String name) throws IOException {
        if (name.startsWith("@omitted:")) {
            if (name.length() > 2048) throw new IOException("Invalid body omission metadata");
            try {
                return MessageBody.of(new byte[0])
                        .prefix(
                                0,
                                new String(
                                        Base64.getUrlDecoder().decode(name.substring(9)),
                                        java.nio.charset.StandardCharsets.UTF_8));
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid body omission metadata", invalid);
            }
        }
        if (name.isEmpty()) return MessageBody.of(new byte[0]);
        if (!name.matches("[a-zA-Z0-9-]+")) throw new IOException("Invalid body filename");
        File file = new File(bodies, name);
        if (name.endsWith("-capture"))
            try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                if (in.readInt() != 0x4c434150)
                    throw new IOException("Invalid captured body metadata");
                String note = in.readUTF();
                long size = in.readLong(), offset = file.length() - in.available();
                if (size < 0 || size != file.length() - offset)
                    throw new IOException("Invalid captured body length");
                return MessageBody.fileRange(file, offset, size, note);
            }
        return MessageBody.file(file);
    }

    File bodyDirectory() {
        return bodies;
    }

    void cleanupBodies() {
        cleanup(getWritableDatabase());
    }

    private void cleanup(SQLiteDatabase db) {
        Set<String> referenced = new HashSet<>();
        try (Cursor c =
                db.rawQuery(
                        "SELECT request_body,response_body FROM history UNION ALL SELECT original_request_body,original_response_body FROM history UNION ALL SELECT request_body,response_body FROM intruder_results",
                        null)) {
            while (c.moveToNext()) {
                referenced.add(c.getString(0));
                if (!c.isNull(1)) referenced.add(c.getString(1));
            }
        }
        Map<String, Set<String>> workspaceReferences = new HashMap<>();
        Set<String> owners = new HashSet<>();
        try (Cursor projects = db.rawQuery("SELECT id FROM projects", null)) {
            while (projects.moveToNext()) {
                String owner = projects.getString(0);
                owners.add(owner);
                var workspace = new android.util.AtomicFile(new File(bodies, owner + "-workspace"));
                try {
                    workspaceReferences.put(
                            owner,
                            atomicExists(workspace.getBaseFile())
                                    ? RequestFiles.references(workspace.readFully())
                                    : Set.of());
                } catch (Exception ambiguous) {
                    /* Keep sidecars if the committed workspace cannot be identified. */
                }
            }
        }
        File[] files = bodies.listFiles();
        if (files != null)
            for (File file : files)
                if (file.isFile()) {
                    String name = file.getName();
                    int sidecar = name.indexOf("-workspace-body-");
                    if (sidecar > 0) {
                        String owner = name.substring(0, sidecar);
                        Set<String> retained = workspaceReferences.get(owner);
                        if (!owners.contains(owner) || retained != null && !retained.contains(name))
                            file.delete();
                    } else if (!name.startsWith("gingersnap-body-")
                            && !name.contains("-workspace")
                            && !referenced.contains(name)) file.delete();
                }
    }

    record ClearResult(long requests, long work) {}

    record CleanupBatch(int processed, boolean hasMore) {}

    private static final java.util.regex.Pattern BODY_NAME =
            java.util.regex.Pattern.compile("[a-zA-Z0-9-]+");

    private static final String CLEARABLE =
            "project_id=? AND state NOT IN ('Pending','In progress')";

    synchronized ClearResult clearRecords(String project) {
        return clearRecords(project, null);
    }

    synchronized ClearResult clearRecords(String project, Collection<String> selected) {
        SQLiteDatabase db = getWritableDatabase();
        int removed = 0;
        db.beginTransaction();
        try {
            if (selected == null)
                removed = deleteHistoryRecords(db, CLEARABLE, new String[] {project});
            else {
                List<String> ids = new ArrayList<>(new LinkedHashSet<>(selected));
                // Bound placeholders independently of the size of the user's selection.
                for (int start = 0; start < ids.size(); start += 300) {
                    List<String> batch = ids.subList(start, Math.min(start + 300, ids.size()));
                    List<String> args = new ArrayList<>();
                    args.add(project);
                    args.addAll(batch);
                    removed +=
                            deleteHistoryRecords(
                                    db,
                                    CLEARABLE
                                            + " AND id IN ("
                                            + String.join(
                                                    ",", Collections.nCopies(batch.size(), "?"))
                                            + ")",
                                    args.toArray(new String[0]));
                }
            }
            if (removed > 0)
                db.execSQL(
                        "UPDATE projects SET request_count=(SELECT COUNT(*) FROM history WHERE project_id=?),total_bytes=COALESCE((SELECT SUM(bytes) FROM history WHERE project_id=?),0),revision=revision+1 WHERE id=?",
                        new Object[] {project, project, project});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return new ClearResult(removed, garbageCount(project));
    }

    private int deleteHistoryRecords(SQLiteDatabase db, String where, String[] args) {
        // Tombstones prevent delayed delivery callbacks from recreating removed messages.
        db.execSQL(
                "INSERT OR IGNORE INTO history_cleared SELECT id,project_id FROM history WHERE "
                        + where,
                args);
        for (String column : HISTORY_BODIES)
            db.execSQL(
                    "INSERT OR IGNORE INTO history_body_garbage SELECT "
                            + column
                            + ",project_id FROM history WHERE "
                            + where
                            + " AND "
                            + column
                            + " IS NOT NULL AND "
                            + column
                            + "!='' AND "
                            + column
                            + " NOT LIKE '@omitted:%'",
                    args);
        // Large search entries can make later deletions expensive as SQLite rebalances
        // the WITHOUT ROWID tree. Prioritize them using metadata, without reading any bodies.
        db.execSQL(
                "INSERT OR IGNORE INTO history_search_garbage SELECT id,project_id FROM history WHERE "
                        + where
                        + " ORDER BY bytes DESC",
                args);
        return db.delete("history", where, args);
    }

    private long garbageCount(String project) {
        try (Cursor cursor =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT (SELECT COUNT(*) FROM history_body_garbage WHERE project_id=?)+(SELECT COUNT(*) FROM history_search_garbage WHERE project_id=?)",
                                new String[] {project, project})) {
            cursor.moveToFirst();
            return cursor.getLong(0);
        }
    }

    Map<String, Long> pendingHistoryCleanup() {
        Map<String, Long> counts = new HashMap<>();
        try (Cursor cursor =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT project_id,COUNT(*) FROM (SELECT project_id FROM history_body_garbage UNION ALL SELECT project_id FROM history_search_garbage) GROUP BY project_id",
                                null)) {
            while (cursor.moveToNext()) counts.put(cursor.getString(0), cursor.getLong(1));
        }
        return counts;
    }

    static final int CLEANUP_BATCH_SIZE = 128;

    // Body revisions are immutable. Once queued, a revision has no writer that can create
    // new AtomicFile sidecars. Keep the snapshot local to one clear, never across retries.
    record Cleanup(String project, Set<String> sidecars) {
        private void removeSidecar(String path) throws IOException {
            if (sidecars == null || sidecars.contains(path)) removeIfPresent(path);
        }
    }

    Cleanup prepareCleanup(String project) throws IOException {
        // Small deletions should not walk a directory shared by all projects.
        try (Cursor cursor =
                getReadableDatabase()
                        .rawQuery(
                                "SELECT 1 FROM history_body_garbage WHERE project_id=? LIMIT 1 OFFSET ?",
                                new String[] {project, Integer.toString(CLEANUP_BATCH_SIZE)})) {
            if (!cursor.moveToFirst()) return new Cleanup(project, null);
        }
        Set<String> sidecars = new HashSet<>();
        try (var files = Files.newDirectoryStream(bodies.toPath())) {
            for (var file : files) {
                String path = file.toString();
                if (path.endsWith(".bak") || path.endsWith(".new")) sidecars.add(path);
            }
        } catch (java.nio.file.DirectoryIteratorException error) {
            throw error.getCause();
        }
        return new Cleanup(project, sidecars);
    }

    synchronized CleanupBatch cleanupClearedHistory(Cleanup cleanup, int limit) throws IOException {
        String project = cleanup.project();
        SQLiteDatabase db = getWritableDatabase();
        if (db.inTransaction())
            throw new IllegalStateException(
                    "Body cleanup must run after the clearing transaction commits");
        int batchSize = Math.max(1, Math.min(limit, CLEANUP_BATCH_SIZE));
        List<String> searches = new ArrayList<>(), candidates = new ArrayList<>();
        boolean more;
        db.beginTransaction();
        try {
            // Read one extra item to detect more work without counting both queues on every pass.
            String limitPlusOne = Integer.toString(batchSize + 1);
            try (Cursor cursor =
                    db.rawQuery(
                            "SELECT id,0 FROM (SELECT id FROM history_search_garbage WHERE project_id=? ORDER BY rowid LIMIT ?) "
                                    + "UNION ALL SELECT name,1 FROM history_body_garbage WHERE project_id=? LIMIT ?",
                            new String[] {project, limitPlusOne, project, limitPlusOne})) {
                more = cursor.getCount() > batchSize;
                while (cursor.moveToNext() && cursor.getPosition() < batchSize) {
                    (cursor.getInt(1) == 0 ? searches : candidates).add(cursor.getString(0));
                }
            }
            if (!searches.isEmpty()) {
                String placeholders = String.join(",", Collections.nCopies(searches.size(), "?"));
                String[] arguments = searches.toArray(new String[0]);
                db.delete("history_search", "history_id IN (" + placeholders + ")", arguments);
                db.delete("history_search_garbage", "id IN (" + placeholders + ")", arguments);
            }
            if (!candidates.isEmpty()) {
                String placeholders = String.join(",", Collections.nCopies(candidates.size(), "?"));
                List<String> arguments = new ArrayList<>();
                List<String> queries = new ArrayList<>();
                for (String table : List.of("history", "intruder_results"))
                    for (String column :
                            table.equals("history")
                                    ? HISTORY_BODIES
                                    : List.of("request_body", "response_body")) {
                        queries.add(
                                "SELECT "
                                        + column
                                        + " FROM "
                                        + table
                                        + " WHERE "
                                        + column
                                        + " IN ("
                                        + placeholders
                                        + ")");
                        arguments.addAll(candidates);
                    }
                Set<String> referenced = new HashSet<>();
                // One indexed query per batch, under the writer lock, protects shared Intruder
                // bodies.
                try (Cursor cursor =
                        db.rawQuery(
                                String.join(" UNION ALL ", queries),
                                arguments.toArray(new String[0]))) {
                    while (cursor.moveToNext()) referenced.add(cursor.getString(0));
                }
                for (String name : candidates) {
                    if (name.startsWith("@omitted:"))
                        continue; // Inline metadata has no file to reclaim.
                    if (!BODY_NAME.matcher(name).matches())
                        throw new IOException("Invalid body cleanup reference");
                    if (!referenced.contains(name)) {
                        String path = new File(bodies, name).getPath();
                        removeIfPresent(path);
                        cleanup.removeSidecar(path + ".bak");
                        cleanup.removeSidecar(path + ".new");
                    }
                }
                db.delete(
                        "history_body_garbage",
                        "name IN (" + placeholders + ")",
                        candidates.toArray(new String[0]));
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return new CleanupBatch(searches.size() + candidates.size(), more);
    }

    // A previous attempt may already have removed the file before its transaction rolled back.
    private static void removeIfPresent(String path) throws IOException {
        try {
            android.system.Os.remove(path);
        } catch (android.system.ErrnoException error) {
            if (error.errno != android.system.OsConstants.ENOENT) throw new IOException(error);
        }
    }

    void clear() {
        clear("default");
    }

    void clear(String project) {
        clearRecords(project);
        if (getWritableDatabase().inTransaction()) return;
        try {
            var cleanup = prepareCleanup(project);
            while (cleanupClearedHistory(cleanup, CLEANUP_BATCH_SIZE).hasMore()) {
                /* Bounded batches also support recovery after interruption. */
            }
        } catch (IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }
}
