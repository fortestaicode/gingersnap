package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserLibraryTest {
    @Test
    public void clearingVisitsRetainsBookmarkFaviconsButDeletesOtherOrigins() throws Exception {
        library.bookmark("https://saved.example/page", "Saved").get();
        var icon =
                android.graphics.Bitmap.createBitmap(
                        16, 16, android.graphics.Bitmap.Config.ARGB_8888);
        icon.eraseColor(android.graphics.Color.RED);
        library.favicon("https://saved.example/", icon).get();
        library.favicon("https://visited.example/", icon).get();
        library.visit("https://visited.example/", "Visited").get();
        library.clearHistory().get();
        assertNotNull(
                library.page(BrowserLibrary.Kind.BOOKMARKS, "", 100)
                        .get()
                        .entries()
                        .get(0)
                        .favicon());
        library.visit("https://visited.example/again", "Again").get();
        assertNull(
                library.page(BrowserLibrary.Kind.HISTORY, "", 100)
                        .get()
                        .entries()
                        .get(0)
                        .favicon());
    }

    private BrowserLibrary library;
    private Context context;
    private String database;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = "library-test-" + UUID.randomUUID() + ".db";
        library = new BrowserLibrary(context, database);
    }

    @After
    public void cleanup() throws Exception {
        library.flush().get(10, TimeUnit.SECONDS);
        library.close();
        context.deleteDatabase(database);
    }

    @Test
    public void searchesAndFrequentPagesPersistAndClearWithHistory() throws Exception {
        library.visit("https://example.org/popular", "Old title").get();
        library.visit("https://example.org/popular", "Latest title").get();
        library.visit("https://example.org/once", "Other page").get();
        library.searched("android proxy").get();
        library.searched("Android proxy").get();
        library.searched("100%_done").get();
        var suggestions = library.suggestions("").get();
        assertEquals(2, suggestions.searches().size());
        assertEquals("https://example.org/popular", suggestions.pages().get(0).url());
        assertEquals("Latest title", suggestions.pages().get(0).title());
        assertEquals(2, suggestions.pages().size());
        assertEquals(List.of("100%_done"), library.suggestions("%_").get().searches());
        assertEquals(1, library.suggestions("Latest title").get().pages().size());
        library.close();
        library = new BrowserLibrary(context, database);
        assertEquals(2, library.suggestions("").get().searches().size());
        library.clearHistory().get();
        assertTrue(library.suggestions("").get().searches().isEmpty());
        assertTrue(library.suggestions("").get().pages().isEmpty());
    }

    @Test
    public void faviconPersistsAndIsSharedOnlyWithinTheSameOrigin() throws Exception {
        library.visit("https://example.org/old", "Old").get();
        library.visit("http://example.org/other", "Other protocol").get();
        android.graphics.Bitmap icon =
                android.graphics.Bitmap.createBitmap(
                        16, 16, android.graphics.Bitmap.Config.ARGB_8888);
        icon.eraseColor(android.graphics.Color.RED);
        library.favicon("https://EXAMPLE.org:443/new", icon).get();
        library.close();
        library = new BrowserLibrary(context, database);
        var entries = library.page(BrowserLibrary.Kind.HISTORY, "", 100).get().entries();
        for (var entry : entries)
            if (entry.url().startsWith("https:")) {
                assertNotNull(entry.favicon());
                assertEquals(android.graphics.Color.RED, entry.favicon().getPixel(20, 20));
            } else assertNull(entry.favicon());
        library.clearHistory().get();
        library.visit("https://example.org/after-clear", "Cleared").get();
        assertNull(
                library.page(BrowserLibrary.Kind.HISTORY, "", 100)
                        .get()
                        .entries()
                        .get(0)
                        .favicon());
    }

    @Test
    public void versionOneMigrationPreservesVisitsAndBookmarks() throws Exception {
        var db = context.openOrCreateDatabase(database, 0, null);
        db.execSQL(
                "CREATE TABLE visits(id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT NOT NULL,title TEXT NOT NULL,time INTEGER NOT NULL)");
        db.execSQL(
                "CREATE TABLE bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT UNIQUE NOT NULL,title TEXT NOT NULL,time INTEGER NOT NULL)");
        db.execSQL("INSERT INTO visits VALUES(1,'https://example.org/old','Old',123)");
        db.execSQL("INSERT INTO bookmarks VALUES(1,'https://example.org/saved','Saved',456)");
        db.setVersion(1);
        db.close();
        assertEquals(
                123,
                library.page(BrowserLibrary.Kind.HISTORY, "", 100).get().entries().get(0).time());
        assertEquals("Saved", library.bookmark("https://example.org/saved").get().title());
        android.graphics.Bitmap icon =
                android.graphics.Bitmap.createBitmap(
                        16, 16, android.graphics.Bitmap.Config.ARGB_8888);
        icon.eraseColor(android.graphics.Color.BLUE);
        library.favicon("https://example.org/", icon).get();
        assertNotNull(
                library.page(BrowserLibrary.Kind.HISTORY, "", 100)
                        .get()
                        .entries()
                        .get(0)
                        .favicon());
    }

    @Test
    public void visitPagingSearchAndDeletionAreIndependentOfBookmarks() throws Exception {
        for (int i = 0; i < 105; i++)
            library.visit("https://example.org/" + i, "Page " + i).get(10, TimeUnit.SECONDS);
        library.bookmark("https://example.org/saved", "Saved").get(10, TimeUnit.SECONDS);
        var first = library.page(BrowserLibrary.Kind.HISTORY, "", 100).get(10, TimeUnit.SECONDS);
        assertEquals(105, first.total());
        assertEquals(100, first.entries().size());
        assertEquals(
                105,
                library.page(BrowserLibrary.Kind.HISTORY, "", 200)
                        .get(10, TimeUnit.SECONDS)
                        .entries()
                        .size());
        library.delete(BrowserLibrary.Kind.HISTORY, first.entries().get(0).id())
                .get(10, TimeUnit.SECONDS);
        assertEquals(104, library.page(BrowserLibrary.Kind.HISTORY, "", 100).get().total());
        library.clearHistory().get();
        assertEquals(0, library.page(BrowserLibrary.Kind.HISTORY, "", 100).get().total());
        assertEquals(1, library.page(BrowserLibrary.Kind.BOOKMARKS, "", 100).get().total());
    }

    @Test
    public void bookmarksUpsertPersistAndTreatSearchWildcardsLiterally() throws Exception {
        library.bookmark("https://example.org/bookmark", "Unicode café 100%_done").get();
        library.bookmark("https://example.org/bookmark", "Updated café 100%_done").get();
        assertEquals(1, library.page(BrowserLibrary.Kind.BOOKMARKS, "", 100).get().total());
        assertEquals(1, library.page(BrowserLibrary.Kind.BOOKMARKS, "%_", 100).get().total());
        assertEquals(
                0, library.page(BrowserLibrary.Kind.BOOKMARKS, "' OR 1=1 --", 100).get().total());
        library.flush().get();
        library.close();
        library = new BrowserLibrary(context, database);
        var bookmark = library.bookmark("https://example.org/bookmark").get();
        assertEquals("Updated café 100%_done", bookmark.title());
        library.delete(BrowserLibrary.Kind.BOOKMARKS, bookmark.id()).get();
        assertNull(library.bookmark(bookmark.url()).get());
    }
}
