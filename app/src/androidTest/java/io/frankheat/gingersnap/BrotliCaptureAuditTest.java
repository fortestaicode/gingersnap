package io.frankheat.gingersnap;

import android.os.Bundle;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.TimeUnit;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Opt-in, read-only audit of existing captures; does not navigate or change the project. */
@RunWith(AndroidJUnit4.class)
public class BrotliCaptureAuditTest {
    @Test
    public void capturedCssDecodesOnDevice() throws Exception {
        Assume.assumeTrue(
                "true".equals(InstrumentationRegistry.getArguments().getString("captured_brotli")));
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Session session = Session.get(instrumentation.getTargetContext());
        session.ready.get(20, TimeUnit.SECONDS);
        int checked = 0;
        try (HistoryStore store = new HistoryStore(instrumentation.getTargetContext());
                var rows =
                        store.getReadableDatabase()
                                .rawQuery(
                                        "SELECT project_id,id FROM history WHERE response_headers LIKE ? AND response_headers LIKE ? ORDER BY time DESC LIMIT 100",
                                        new String[] {"%br%", "%text/css%"})) {
            while (rows.moveToNext()) {
                var exchange = store.get(rows.getString(0), rows.getString(1));
                var response = exchange.response();
                if (response == null
                        || !header(response.headers(), "Content-Encoding").equalsIgnoreCase("br")
                        || !header(response.headers(), "Content-Type").startsWith("text/css"))
                    continue;
                byte[] decoded = BodyContent.decode(response.body(), response.headers(), MAX_BODY);
                assertTrue(decoded.length > 0);
                assertTrue(BodyContent.textual(decoded, BodyContent.charset(response.headers())));
                for (var mode :
                        new HttpMessageDocument.Mode[] {
                            HttpMessageDocument.Mode.PRETTY, HttpMessageDocument.Mode.RAW
                        })
                    assertFalse(
                            HttpMessageDocument.response(response, mode)
                                    .allText()
                                    .contains("Content decoding unavailable"));
                Bundle report = new Bundle();
                report.putString(
                        "stream",
                        "Brotli CSS capture: "
                                + response.body().length
                                + " captured bytes → "
                                + decoded.length
                                + " decoded bytes; editable="
                                + ResponseDraft.bodyEditable(response)
                                + "\n");
                instrumentation.sendStatus(0, report);
                checked++;
                if (checked == 3) break;
            }
        }
        assertTrue("No saved Brotli CSS response found", checked > 0);
    }
}
