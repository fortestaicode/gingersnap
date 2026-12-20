package io.frankheat.gingersnap;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.util.AtomicFile;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Shares History's transaction and body references; clearing History never destroys retained run messages. */
final class IntruderStore {
    record Tab(String id, String project, long number, String name) {
        String label() {
            return name.isBlank() ? Long.toString(number) : name;
        }
    }

    record Workspace(List<Tab> tabs, String selected) {}

    record Run(
            String id,
            String tab,
            String project,
            long created,
            String state,
            long total,
            long completed,
            long errors,
            List<String> columns) {
        boolean active() {
            return List.of("Queued", "Running", "Paused").contains(state);
        }
    }

    record Result(long ordinal, Exchange exchange, List<String> payloads, List<String> extracts) {}

    enum Sort {
        ID("ordinal"),
        STATUS("COALESCE(status,-1)"),
        LENGTH("response_length"),
        TIME("duration");
        final String column;

        Sort(String column) {
            this.column = column;
        }
    }

    record Page(List<Result> rows, boolean more, long total, Run run) {}

    record Wordlist(String id, String name, long items) {}

    private final HistoryStore history;
    private final File root;

    IntruderStore(HistoryStore history) {
        this.history = history;
        root = new File(history.bodyDirectory(), "intruder");
    }

    static void create(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE intruder_state(project_id TEXT PRIMARY KEY,selected TEXT NOT NULL DEFAULT '',next_number INTEGER NOT NULL DEFAULT 1)");
        db.execSQL(
                "CREATE TABLE intruder_tabs(id TEXT PRIMARY KEY,project_id TEXT NOT NULL,number INTEGER NOT NULL,name TEXT NOT NULL,position INTEGER)");
        db.execSQL("CREATE INDEX intruder_tabs_project ON intruder_tabs(project_id,number)");
        db.execSQL(
                "CREATE TABLE intruder_runs(id TEXT PRIMARY KEY,tab_id TEXT NOT NULL,project_id TEXT NOT NULL,created INTEGER NOT NULL,state TEXT NOT NULL,total INTEGER NOT NULL,completed INTEGER NOT NULL DEFAULT 0,errors INTEGER NOT NULL DEFAULT 0,columns TEXT NOT NULL DEFAULT '[]')");
        db.execSQL("CREATE INDEX intruder_runs_tab ON intruder_runs(tab_id,created DESC,id)");
        db.execSQL(
                "CREATE TABLE intruder_results AS SELECT '' AS run_id,CAST(0 AS INTEGER) AS ordinal,'' AS payloads,'' AS extracts,'' AS result_search,history.* FROM history WHERE 0");
        db.execSQL(
                "CREATE UNIQUE INDEX intruder_result_position ON intruder_results(run_id,ordinal)");
        for (String column : List.of("COALESCE(status,-1)", "response_length", "duration"))
            db.execSQL(
                    "CREATE INDEX intruder_result_"
                            + (column.startsWith("COALESCE") ? "status" : column)
                            + " ON intruder_results(run_id,"
                            + column
                            + ",ordinal)");
        db.execSQL(
                "CREATE TABLE intruder_wordlists(id TEXT PRIMARY KEY,project_id TEXT NOT NULL,name TEXT NOT NULL,items INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX intruder_wordlists_project ON intruder_wordlists(project_id)");
    }

    private SQLiteDatabase db() {
        return history.getWritableDatabase();
    }

    private File directory(String project) throws IOException {
        if (!project.matches("[a-zA-Z0-9-]+")) throw new IOException("Invalid project identifier");
        File dir = new File(root, project);
        if (!dir.isDirectory() && !dir.mkdirs())
            throw new IOException("Intruder storage is unavailable");
        return dir;
    }

    private File file(String project, String id) throws IOException {
        if (!id.matches("[a-zA-Z0-9-]+")) throw new IOException("Invalid Intruder identifier");
        return new File(directory(project), id);
    }

    private synchronized void write(String project, String id, byte[] data) throws IOException {
        AtomicFile file = new AtomicFile(file(project, id));
        FileOutputStream out = file.startWrite();
        try {
            out.write(data);
            file.finishWrite(out);
        } catch (IOException e) {
            file.failWrite(out);
            throw e;
        }
    }

    private synchronized byte[] read(String project, String id) throws IOException {
        return new AtomicFile(file(project, id)).readFully();
    }

    void recover() throws IOException {
        db().execSQL(
                        "UPDATE intruder_runs SET state='Interrupted' WHERE state IN ('Queued','Running','Paused')");
        Set<String> referenced = new HashSet<>();
        for (var entry :
                Map.of(
                                "intruder_tabs",
                                "draft-",
                                "intruder_runs",
                                "run-",
                                "intruder_wordlists",
                                "wordlist-")
                        .entrySet())
            try (Cursor c = db().rawQuery("SELECT project_id,id FROM " + entry.getKey(), null)) {
                while (c.moveToNext())
                    referenced.add(c.getString(0) + "/" + entry.getValue() + c.getString(1));
            }
        File[] projects = root.listFiles();
        if (projects != null)
            for (File folder : projects) {
                File[] files = folder.listFiles();
                if (files != null) {
                    for (File spec : files) {
                        String base = spec.getName().replaceFirst("\\.(bak|new)$", "");
                        if (spec.isFile()
                                && (base.startsWith("draft-") || base.startsWith("run-"))
                                && referenced.contains(folder.getName() + "/" + base))
                            try {
                                for (String body :
                                        RequestFiles.references(Files.readAllBytes(spec.toPath())))
                                    referenced.add(folder.getName() + "/" + body);
                            } catch (Exception damaged) {
                                for (File body : files)
                                    if (body.getName().startsWith("body-"))
                                        referenced.add(folder.getName() + "/" + body.getName());
                            }
                    }
                }
                if (files != null)
                    for (File file : files) {
                        String key =
                                folder.getName()
                                        + "/"
                                        + file.getName().replaceFirst("\\.(bak|new)$", "");
                        if (file.isFile() && !referenced.contains(key))
                            Files.deleteIfExists(file.toPath());
                    }
            }
    }

    static void migrateOrder(SQLiteDatabase db) {
        try (Cursor columns = db.rawQuery("PRAGMA table_info(intruder_tabs)", null)) {
            while (columns.moveToNext()) if ("position".equals(columns.getString(1))) return;
        }
        db.execSQL("ALTER TABLE intruder_tabs ADD COLUMN position INTEGER");
    }

    // Until the first move, creation numbers already give the correct order. New sessions
    // always have a larger number than any saved position.
    void reorder(String project, List<Tab> tabs) {
        SQLiteDatabase db = db();
        db.beginTransaction();
        try (var update =
                db.compileStatement(
                        "UPDATE intruder_tabs SET position=? WHERE project_id=? AND id=?")) {
            update.bindString(2, project);
            for (int i = 0; i < tabs.size(); i++) {
                update.bindLong(1, i + 1);
                update.bindString(3, tabs.get(i).id());
                if (update.executeUpdateDelete() != 1)
                    throw new IllegalStateException("Intruder session no longer exists");
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    Workspace workspace(String project) {
        List<Tab> tabs = new ArrayList<>();
        String selected = "";
        try (Cursor c =
                db().rawQuery(
                                "SELECT id,project_id,number,name FROM intruder_tabs WHERE project_id=? ORDER BY COALESCE(position,number)",
                                new String[] {project})) {
            while (c.moveToNext())
                tabs.add(new Tab(c.getString(0), c.getString(1), c.getLong(2), c.getString(3)));
        }
        try (Cursor c =
                db().rawQuery(
                                "SELECT selected FROM intruder_state WHERE project_id=?",
                                new String[] {project})) {
            if (c.moveToFirst()) selected = c.getString(0);
        }
        boolean found = false;
        for (Tab tab : tabs) if (tab.id().equals(selected)) found = true;
        if (!found && !tabs.isEmpty()) selected = tabs.get(0).id();
        return new Workspace(List.copyOf(tabs), selected);
    }

    Tab create(String project, IntruderSpec spec) throws Exception {
        if (!history.exists(project)) throw new IOException("Project no longer exists");
        String id = UUID.randomUUID().toString();
        write(project, "draft-" + id, IntruderCodec.encode(spec, directory(project)));
        long number;
        SQLiteDatabase db = db();
        db.beginTransaction();
        try {
            db.execSQL(
                    "INSERT OR IGNORE INTO intruder_state(project_id) VALUES(?)",
                    new Object[] {project});
            try (Cursor c =
                    db.rawQuery(
                            "SELECT next_number FROM intruder_state WHERE project_id=?",
                            new String[] {project})) {
                c.moveToFirst();
                number = c.getLong(0);
            }
            db.execSQL(
                    "INSERT INTO intruder_tabs(id,project_id,number,name) VALUES(?,?,?,'')",
                    new Object[] {id, project, number});
            db.execSQL(
                    "UPDATE intruder_state SET next_number=?,selected=? WHERE project_id=?",
                    new Object[] {number + 1, id, project});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return new Tab(id, project, number, "");
    }

    void select(String project, String tab) {
        db().execSQL(
                        "UPDATE intruder_state SET selected=? WHERE project_id=? AND EXISTS(SELECT 1 FROM intruder_tabs WHERE project_id=? AND id=?)",
                        new Object[] {tab, project, project, tab});
    }

    IntruderSpec draft(String project, String tab) throws Exception {
        if (!tabExists(project, tab)) throw new IOException("Intruder session no longer exists");
        return IntruderCodec.decode(read(project, "draft-" + tab), directory(project));
    }

    // Read just the draft fields needed by the picker, without decoding payloads or original
    // bodies.
    synchronized String preview(Tab tab) throws IOException {
        var draft = new AtomicFile(file(tab.project(), "draft-" + tab.id()));
        try (var json =
                new android.util.JsonReader(
                        new InputStreamReader(
                                draft.openRead(), java.nio.charset.StandardCharsets.UTF_8))) {
            String url = null, template = null;
            json.beginObject();
            while (json.hasNext()) {
                switch (json.nextName()) {
                    case "url" -> url = json.nextString();
                    case "template" -> template = json.nextString();
                    default -> json.skipValue();
                }
                if (url != null && template != null) return IntruderSpec.preview(url, template);
            }
            return null;
        }
    }

    void save(String project, String tab, IntruderSpec spec) throws Exception {
        if (tabExists(project, tab))
            write(project, "draft-" + tab, IntruderCodec.encode(spec, directory(project)));
    }

    private boolean tabExists(String project, String tab) {
        try (Cursor c =
                db().rawQuery(
                                "SELECT 1 FROM intruder_tabs WHERE project_id=? AND id=?",
                                new String[] {project, tab})) {
            return c.moveToFirst();
        }
    }

    void rename(String project, String tab, String name) {
        name = name.trim();
        if (name.isEmpty() || name.length() > 80)
            throw new IllegalArgumentException("Session name must contain 1–80 characters");
        db().execSQL(
                        "UPDATE intruder_tabs SET name=? WHERE project_id=? AND id=?",
                        new Object[] {name, project, tab});
    }

    Run createRun(String project, String tab, IntruderSpec spec, long total) throws Exception {
        if (!tabExists(project, tab)) throw new IOException("Intruder session no longer exists");
        String id = UUID.randomUUID().toString();
        write(project, "run-" + id, IntruderCodec.encode(spec, directory(project)));
        long now = System.currentTimeMillis();
        db().execSQL(
                        "INSERT INTO intruder_runs(id,tab_id,project_id,created,state,total,columns) VALUES(?,?,?,?,'Queued',?,?)",
                        new Object[] {
                            id,
                            tab,
                            project,
                            now,
                            total,
                            IntruderCodec.strings(
                                    spec.extractors().stream()
                                            .map(IntruderSpec.Extractor::name)
                                            .toList())
                        });
        return new Run(
                id,
                tab,
                project,
                now,
                "Queued",
                total,
                0,
                0,
                spec.extractors().stream().map(IntruderSpec.Extractor::name).toList());
    }

    List<Run> runs(String project, String tab) {
        List<Run> rows = new ArrayList<>();
        try (Cursor c =
                db().rawQuery(
                                "SELECT * FROM intruder_runs WHERE project_id=? AND tab_id=? ORDER BY created DESC,id DESC",
                                new String[] {project, tab})) {
            while (c.moveToNext()) rows.add(run(c));
        }
        return List.copyOf(rows);
    }

    Run run(String project, String id) {
        try (Cursor c =
                db().rawQuery(
                                "SELECT * FROM intruder_runs WHERE project_id=? AND id=?",
                                new String[] {project, id})) {
            return c.moveToFirst() ? run(c) : null;
        }
    }

    private Run run(Cursor c) {
        return new Run(
                s(c, "id"),
                s(c, "tab_id"),
                s(c, "project_id"),
                n(c, "created"),
                s(c, "state"),
                n(c, "total"),
                n(c, "completed"),
                n(c, "errors"),
                IntruderCodec.strings(s(c, "columns")));
    }

    IntruderSpec spec(String project, String run) throws Exception {
        if (run(project, run) == null) throw new IOException("Intruder run no longer exists");
        return IntruderCodec.decode(read(project, "run-" + run), directory(project));
    }

    void state(String project, String run, String state) {
        db().execSQL(
                        "UPDATE intruder_runs SET state=? WHERE project_id=? AND id=?",
                        new Object[] {state, project, run});
    }

    private String snapshotColumns;

    private String snapshotColumns() {
        if (snapshotColumns == null) {
            List<String> columns = new ArrayList<>();
            Set<String> runFields =
                    Set.of("run_id", "ordinal", "payloads", "extracts", "result_search");
            try (Cursor cursor = db().rawQuery("PRAGMA table_info(intruder_results)", null)) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(1);
                    if (!runFields.contains(name))
                        columns.add("\"" + name.replace("\"", "\"\"") + "\"");
                }
            }
            snapshotColumns = String.join(",", columns);
        }
        return snapshotColumns;
    }

    void result(
            String run,
            long ordinal,
            Exchange exchange,
            List<String> payloads,
            List<String> extracts) {
        String p = IntruderCodec.strings(payloads),
                e = IntruderCodec.strings(extracts),
                search =
                        (p + " " + e + " " + exchange.request().uri() + " " + exchange.error())
                                .toLowerCase(Locale.ROOT);
        String columns = snapshotColumns();
        db().execSQL(
                        "INSERT INTO intruder_results(run_id,ordinal,payloads,extracts,result_search,"
                                + columns
                                + ") SELECT ?,?,?,?, ?,"
                                + columns
                                + " FROM history WHERE id=?",
                        new Object[] {run, ordinal, p, e, search, exchange.id()});
        db().execSQL(
                        "UPDATE intruder_runs SET completed=completed+1,errors=errors+? WHERE id=?",
                        new Object[] {
                            exchange.response() == null || exchange.state().equals("Error") ? 1 : 0,
                            run
                        });
    }

    Page page(
            String project,
            String run,
            Sort sort,
            boolean ascending,
            String search,
            int limit,
            CancellationSignal signal)
            throws IOException {
        if (limit < 1 || limit == Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid result page size");
        String normalized = search.trim().toLowerCase(Locale.ROOT),
                where = "project_id=? AND run_id=?";
        List<String> filter = new ArrayList<>(List.of(project, run));
        if (!normalized.isEmpty()) {
            where += " AND instr(result_search,?)>0";
            filter.add(normalized);
        }
        String
                count =
                        normalized.isEmpty()
                                ? "completed"
                                : "(SELECT COUNT(*) FROM intruder_results WHERE " + where + ")",
                direction = ascending ? " ASC" : " DESC";
        String sql =
                "WITH meta AS(SELECT *,"
                        + count
                        + " AS result_total FROM intruder_runs WHERE project_id=? AND id=?),slice AS(SELECT "
                        + HistoryStore.SUMMARY
                        + ",ordinal,payloads,extracts,"
                        + sort.column
                        + " AS sort_key FROM intruder_results WHERE "
                        + where
                        + " ORDER BY "
                        + sort.column
                        + direction
                        + ",ordinal"
                        + direction
                        + " LIMIT ?) SELECT slice.*,meta.id AS meta_id,meta.tab_id AS meta_tab,meta.project_id AS meta_project,meta.created AS meta_created,meta.state AS meta_state,meta.total AS meta_total,meta.completed AS meta_completed,meta.errors AS meta_errors,meta.columns AS meta_columns,meta.result_total FROM meta LEFT JOIN slice ON 1=1 ORDER BY sort_key"
                        + direction
                        + ",ordinal"
                        + direction;
        List<String> args = new ArrayList<>();
        if (!normalized.isEmpty()) args.addAll(filter);
        args.add(project);
        args.add(run);
        args.addAll(filter);
        args.add(Integer.toString(limit + 1));
        List<Result> rows = new ArrayList<>();
        boolean more = false;
        Run meta = null;
        long total = 0;
        try (Cursor c = db().rawQuery(sql, args.toArray(new String[0]), signal)) {
            while (c.moveToNext()) {
                if (meta == null) {
                    meta =
                            new Run(
                                    s(c, "meta_id"),
                                    s(c, "meta_tab"),
                                    s(c, "meta_project"),
                                    n(c, "meta_created"),
                                    s(c, "meta_state"),
                                    n(c, "meta_total"),
                                    n(c, "meta_completed"),
                                    n(c, "meta_errors"),
                                    IntruderCodec.strings(s(c, "meta_columns")));
                    total = n(c, "result_total");
                }
                if (c.isNull(c.getColumnIndexOrThrow("id"))) continue;
                if (rows.size() == limit) {
                    more = true;
                    break;
                }
                rows.add(
                        new Result(
                                n(c, "ordinal"),
                                history.readRow(c, false),
                                IntruderCodec.strings(s(c, "payloads")),
                                IntruderCodec.strings(s(c, "extracts"))));
            }
        }
        return new Page(List.copyOf(rows), more, total, meta);
    }

    Exchange exchange(String project, String run, long ordinal) throws IOException {
        try (Cursor c =
                db().rawQuery(
                                "SELECT * FROM intruder_results WHERE project_id=? AND run_id=? AND ordinal=CAST(? AS INTEGER)",
                                new String[] {project, run, Long.toString(ordinal)})) {
            if (!c.moveToFirst()) throw new IOException("Intruder result no longer exists");
            return history.readRow(c, true);
        }
    }

    List<Wordlist> wordlists(String project) {
        List<Wordlist> lists = new ArrayList<>();
        try (Cursor c =
                db().rawQuery(
                                "SELECT id,name,items FROM intruder_wordlists WHERE project_id=? ORDER BY name,id",
                                new String[] {project})) {
            while (c.moveToNext())
                lists.add(new Wordlist(c.getString(0), c.getString(1), c.getLong(2)));
        }
        return List.copyOf(lists);
    }

    Wordlist copyWordlist(String project, String name, InputStream input) throws IOException {
        if (!history.exists(project)) throw new IOException("Project no longer exists");
        String id = UUID.randomUUID().toString();
        File target = file(project, "wordlist-" + id);
        boolean success = false;
        try {
            try (OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int read, total = 0;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > IntruderWordlist.MAX_BYTES)
                        throw new IOException("Wordlist exceeds 16 MiB");
                    out.write(buffer, 0, read);
                }
            }
            long items;
            try (IntruderWordlist words = new IntruderWordlist(target)) {
                items = words.size();
                if (items == 0) throw new IOException("The wordlist is empty");
                for (long i = 0; i < items; i++) words.get(i);
            }
            success = true;
            return new Wordlist(id, name, items);
        } finally {
            if (!success) target.delete();
        }
    }

    void registerWordlist(String project, Wordlist wordlist) throws IOException {
        if (!history.exists(project)) {
            new File(new File(root, project), "wordlist-" + wordlist.id()).delete();
            throw new IOException("Project no longer exists");
        }
        db().execSQL(
                        "INSERT INTO intruder_wordlists VALUES(?,?,?,?)",
                        new Object[] {wordlist.id(), project, wordlist.name(), wordlist.items()});
    }

    IntruderPlan.Values wordlist(String project, String id) throws IOException {
        try (Cursor c =
                db().rawQuery(
                                "SELECT 1 FROM intruder_wordlists WHERE project_id=? AND id=?",
                                new String[] {project, id})) {
            if (!c.moveToFirst()) throw new IOException("Select a wordlist file");
        }
        return new IntruderWordlist(file(project, "wordlist-" + id));
    }

    void deleteTab(String project, String tab) throws IOException {
        deleteTabs(project, Set.of(tab), null);
    }

    void deleteTabs(String project, Set<String> tabs, String fallback) throws IOException {
        List<String> runs = new ArrayList<>();
        SQLiteDatabase db = db();
        db.beginTransaction();
        try {
            for (String tab : tabs) {
                String[] args = {project, tab};
                try (Cursor c =
                        db.rawQuery(
                                "SELECT id FROM intruder_runs WHERE project_id=? AND tab_id=?",
                                args)) {
                    while (c.moveToNext()) runs.add(c.getString(0));
                }
                db.delete(
                        "intruder_results",
                        "project_id=? AND run_id IN (SELECT id FROM intruder_runs WHERE tab_id=?)",
                        args);
                db.delete("intruder_runs", "project_id=? AND tab_id=?", args);
                if (db.delete("intruder_tabs", "project_id=? AND id=?", args) != 1)
                    throw new IOException("Intruder session no longer exists");
            }
            if (fallback != null) select(project, fallback);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        for (String run : runs) new AtomicFile(file(project, "run-" + run)).delete();
        for (String tab : tabs) new AtomicFile(file(project, "draft-" + tab)).delete();
        cleanupRequestBodies(project);
        history.cleanupBodies();
    }

    private void cleanupRequestBodies(String project) throws IOException {
        File folder = directory(project);
        Set<String> retained = new HashSet<>();
        File[] files = folder.listFiles();
        if (files != null)
            for (File file : files)
                if (file.getName().startsWith("draft-") || file.getName().startsWith("run-"))
                    try {
                        retained.addAll(RequestFiles.references(Files.readAllBytes(file.toPath())));
                    } catch (Exception ambiguous) {
                        return;
                    }
        RequestFiles.cleanup(folder, "body-", retained);
    }

    void deleteProject(String project) throws IOException {
        for (String table :
                List.of(
                        "intruder_results",
                        "intruder_runs",
                        "intruder_tabs",
                        "intruder_state",
                        "intruder_wordlists"))
            db().delete(table, "project_id=?", new String[] {project});
        File folder = new File(root, project);
        if (folder.exists())
            try (var files = Files.walk(folder.toPath())) {
                for (var path : files.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
    }

    private static String s(Cursor c, String name) {
        return c.getString(c.getColumnIndexOrThrow(name));
    }

    private static long n(Cursor c, String name) {
        return c.getLong(c.getColumnIndexOrThrow(name));
    }
}
