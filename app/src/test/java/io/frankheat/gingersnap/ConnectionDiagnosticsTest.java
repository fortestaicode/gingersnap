package io.frankheat.gingersnap;

import java.net.URI;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

public class ConnectionDiagnosticsTest {
    private static final String NOTE =
            "Response captured; browser connection closed before delivery finished: Browser stream closed";

    private Exchange exchange(String source, String state, Response response, String error) {
        return new Exchange(
                "id",
                1,
                source,
                new Request("GET", URI.create("https://example.com/"), List.of(), new byte[0]),
                response,
                state,
                1,
                error);
    }

    private Response response() {
        return new Response(200, "OK", List.of(), new byte[] {1, 2, 3});
    }

    @Test
    public void completeBrowserDisconnectIsDetailsOnlyAndPreservesDiagnostic() {
        var x = exchange("Browser", "Client disconnected", response(), NOTE);
        assertTrue(ConnectionDiagnostics.detailsOnly(x));
        assertTrue(ConnectionDiagnostics.text(x).contains("Response capture: Complete"));
        assertTrue(ConnectionDiagnostics.text(x).endsWith(NOTE));
        assertEquals(NOTE, x.error());
    }

    @Test
    public void absentAndIncompleteResponsesRemainVisible() {
        assertFalse(
                ConnectionDiagnostics.detailsOnly(
                        exchange("Browser", "Client disconnected", null, NOTE)));
        assertFalse(
                ConnectionDiagnostics.detailsOnly(
                        exchange(
                                "Browser",
                                "Error",
                                response(),
                                "Incomplete upstream response: 3 of 100 bytes")));
        Response partial =
                new Response(
                        200,
                        "OK",
                        List.of(),
                        MessageBody.of(new byte[] {1, 2, 3}).prefix(1, "Partial body capture"),
                        Protocol.HTTP_1_1,
                        List.of());
        assertFalse(
                ConnectionDiagnostics.detailsOnly(
                        exchange("Browser", "Client disconnected", partial, NOTE)));
    }

    @Test
    public void unrelatedFailuresWarningsAndToolsAreNeverHidden() {
        for (Exchange x :
                List.of(
                        exchange("Repeater", "Client disconnected", response(), NOTE),
                        exchange("Browser", "Error", response(), NOTE),
                        exchange("Browser", "Dropped", response(), NOTE),
                        exchange(
                                "Browser",
                                "Client disconnected",
                                response(),
                                "Browser stream closed"),
                        exchange(
                                "Browser",
                                "Client disconnected",
                                response(),
                                NOTE + "\nAdditional failure"),
                        exchange(
                                "Browser",
                                "Client disconnected",
                                response(),
                                "Response captured; delivery to browser failed: Broken pipe"))) {
            assertFalse(ConnectionDiagnostics.detailsOnly(x));
            assertEquals(x.error(), ConnectionDiagnostics.text(x));
        }
    }

    @Test
    public void zeroLengthAndRedirectResponsesAreStillValid() {
        for (int status : List.of(204, 301, 304)) {
            var x =
                    exchange(
                            "Browser",
                            "Client disconnected",
                            new Response(status, "", List.of(), new byte[0]),
                            NOTE);
            assertTrue(ConnectionDiagnostics.detailsOnly(x));
        }
    }
}
