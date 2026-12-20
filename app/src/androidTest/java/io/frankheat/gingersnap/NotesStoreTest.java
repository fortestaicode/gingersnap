package io.frankheat.gingersnap;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class NotesStoreTest {
    private HistoryStore history;
    private NotesStore notes;
    private String database;

    @Before
    public void setup() {
        database = "notes-audit-" + UUID.randomUUID() + ".db";
        history =
                new HistoryStore(
                        InstrumentationRegistry.getInstrumentation().getTargetContext(), database);
        notes = new NotesStore(history);
    }

    @After
    public void cleanup() {
        history.close();
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.deleteDatabase(database);
        new java.io.File(context.getNoBackupFilesDir(), database + "-bodies").delete();
    }

    @Test
    public void opensDirectlyAndRestoresSelectionAndBody() {
        var first = notes.open("default", null);
        assertEquals("", first.body());
        notes.save(
                "default",
                new NotesStore.Note(first.id(), "Research", "# Hello\nNeedle", 2, 5, 120, 10));
        var second = notes.add("default");
        assertEquals(second.id(), notes.open("default", null).id());
        assertEquals(2, notes.list("default").size());
        assertEquals(first.id(), notes.list("default").get(0).id());
        notes.open("default", first.id());
        history.close();
        history =
                new HistoryStore(
                        InstrumentationRegistry.getInstrumentation().getTargetContext(), database);
        notes = new NotesStore(history);
        var restored = notes.open("default", null);
        assertEquals(first.id(), restored.id());
        assertEquals(2, restored.cursor());
        assertEquals(5, restored.end());
        assertEquals(120, restored.scroll());
        assertEquals("# Hello\nNeedle", restored.body());
    }

    @Test
    public void projectDeletionAndLateWritesCannotResurrectNotes() {
        var other = history.createProject("Other");
        var a = notes.open("default", null);
        var b = notes.open(other.id(), null);
        assertEquals(1, notes.list("default").size());
        history.deleteProject(other.id());
        assertTrue(notes.list(other.id()).isEmpty());
        assertThrows(IllegalStateException.class, () -> notes.save(other.id(), b));
        assertNotNull(notes.get("default", a.id()));
        notes.delete("default", a.id());
        assertNull(notes.get("default", a.id()));
        assertThrows(IllegalStateException.class, () -> notes.save("default", a));
        assertEquals(1, notes.list("default").size());
        assertEquals("", notes.open("default", null).body());
    }

    @Test
    public void migrationFromSchema16PreservesExistingProject() {
        var project = history.createProject("Preserved");
        var db = history.getWritableDatabase();
        db.execSQL("DROP TABLE notes_current");
        db.execSQL("DROP TABLE notes");
        db.setVersion(16);
        history.close();
        history =
                new HistoryStore(
                        InstrumentationRegistry.getInstrumentation().getTargetContext(), database);
        notes = new NotesStore(history);
        assertTrue(history.exists(project.id()));
        assertEquals("", notes.open(project.id(), null).body());
        assertEquals(19, history.getReadableDatabase().getVersion());
    }

    @Test
    public void orderPersistsIndependentlyOfEditsAndKeepsTheCurrentNote() {
        var a = notes.open("default", null);
        var b = notes.add("default");
        var c = notes.add("default");
        notes.move("default", c.id(), 0);
        assertEquals(
                List.of(c.id(), a.id(), b.id()),
                notes.list("default").stream().map(NotesStore.Entry::id).toList());
        notes.save(
                "default",
                new NotesStore.Note(
                        a.id(), "Changed", "Body", 2, 2, 0, System.currentTimeMillis() + 10000));
        assertEquals(c.id(), notes.list("default").get(0).id());
        assertEquals(c.id(), notes.open("default", null).id());
        var other = history.createProject("Isolated");
        var foreign = notes.open(other.id(), null);
        assertThrows(IllegalStateException.class, () -> notes.move("default", foreign.id(), 0));
        assertThrows(IllegalArgumentException.class, () -> notes.move("default", a.id(), 99));
        history.close();
        history =
                new HistoryStore(
                        InstrumentationRegistry.getInstrumentation().getTargetContext(), database);
        notes = new NotesStore(history);
        assertEquals(
                List.of(c.id(), a.id(), b.id()),
                notes.list("default").stream().map(NotesStore.Entry::id).toList());
        var added = notes.add("default");
        assertEquals(added.id(), notes.list("default").get(3).id());
    }

    @Test
    public void migrationFromSchema17PreservesOrderContentsAndSelection() {
        var db = history.getWritableDatabase();
        db.execSQL("DROP TABLE notes");
        db.execSQL(
                "CREATE TABLE notes(id TEXT PRIMARY KEY,project_id TEXT NOT NULL,title TEXT NOT NULL,body TEXT NOT NULL,cursor INTEGER NOT NULL DEFAULT 0,selection_end INTEGER NOT NULL DEFAULT 0,scroll INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX notes_project_updated ON notes(project_id,updated DESC,id)");
        db.execSQL("INSERT INTO notes VALUES('a','default','First','body a',1,2,20,20)");
        db.execSQL("INSERT INTO notes VALUES('b','default','Second','body b',3,4,40,10)");
        db.execSQL("INSERT INTO notes_current VALUES('default','b')");
        db.setVersion(17);
        history.close();
        history =
                new HistoryStore(
                        InstrumentationRegistry.getInstrumentation().getTargetContext(), database);
        notes = new NotesStore(history);
        assertEquals(
                List.of("a", "b"),
                notes.list("default").stream().map(NotesStore.Entry::id).toList());
        var current = notes.open("default", null);
        assertEquals("b", current.id());
        assertEquals("body b", current.body());
        assertEquals(3, current.cursor());
        assertEquals(4, current.end());
        assertEquals(40, current.scroll());
    }
}
