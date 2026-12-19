package io.frankheat.gingersnap;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserFileChooserTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test
    public void translatesWebAcceptHintsWithoutPassingPathsOrTitles() {
        var single = BrowserFileChooser.documents(new String[] {".PDF"}, false);
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, single.getAction());
        assertTrue(single.hasCategory(Intent.CATEGORY_OPENABLE));
        assertEquals("application/pdf", single.getType());
        assertFalse(single.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
        assertNull(single.getData());
        assertNull(single.getStringExtra(Intent.EXTRA_TITLE));

        var many = BrowserFileChooser.documents(new String[] {"image/*, .TXT", "text/plain"}, true);
        assertEquals("*/*", many.getType());
        assertArrayEquals(
                new String[] {"image/*", "text/plain"},
                many.getStringArrayExtra(Intent.EXTRA_MIME_TYPES));
        assertTrue(many.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
        assertEquals("*/*", BrowserFileChooser.documents(new String[] {""}, false).getType());
    }

    @Test
    public void rejectsNonDocumentsTreesAndMissingOrExcessiveGrants() {
        assertNull(BrowserFileChooser.selection(context, null, false));
        var data = new Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        for (String value :
                new String[] {
                    "file:///private",
                    "https://example.org/document/1",
                    "content://" + context.getPackageName() + ".downloads/document/1",
                    "content://" + context.getPackageName() + ".clipboard/document/1"
                }) {
            assertNull(
                    BrowserFileChooser.selection(context, data.setData(Uri.parse(value)), false));
        }
        String authority = "com.android.externalstorage.documents";
        data.setData(DocumentsContract.buildTreeDocumentUri(authority, "primary:"));
        assertNull(BrowserFileChooser.selection(context, data, true));
        data.setData(DocumentsContract.buildDocumentUri(authority, "primary:missing"));
        assertNull(BrowserFileChooser.selection(context, data, false));
        assertNull(BrowserFileChooser.selection(context, data.setFlags(0), false));
    }
}
