package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.MatchReplace.*;

public class IntruderMatchReplaceTest {
    @Test
    public void workersTransformPayloadRequestsAndResponsesAndKeepOriginals() throws Exception {
        try (ServerSocket origin = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            CompletableFuture<Request> received = new CompletableFuture<>();
            Thread server =
                    new Thread(
                            () -> {
                                try (Socket socket = origin.accept()) {
                                    socket.setSoTimeout(5000);
                                    Head head = readHead(socket.getInputStream());
                                    received.complete(
                                            HttpCodec.request(
                                                    head,
                                                    readBody(
                                                            socket.getInputStream(),
                                                            head.headers(),
                                                            false),
                                                    null));
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    "original".getBytes(StandardCharsets.UTF_8)),
                                            false);
                                } catch (Exception e) {
                                    received.completeExceptionally(e);
                                }
                            });
            server.setDaemon(true);
            server.start();
            String url = "http://localhost:" + origin.getLocalPort() + "/";
            String template =
                    "POST / HTTP/1.1\nHost: localhost\nContent-Type: text/plain\n\n§original§";
            var payload =
                    new IntruderSpec.Payload(
                            IntruderSpec.Kind.LIST, "original", "", "1", "1", "1", 1, 1, List.of());
            var spec =
                    new IntruderSpec(
                            url,
                            template,
                            null,
                            IntruderSpec.Strategy.ALL,
                            List.of(payload),
                            List.of(),
                            1,
                            0,
                            true);
            var plan = new IntruderPlan(spec, id -> null);
            CompletableFuture<ProxyEngine.Exchange> result = new CompletableFuture<>();
            IntruderRun run =
                    new IntruderRun(
                            plan,
                            new Semaphore(1),
                            new IntruderRun.Sink() {
                                public void state(String state) {}

                                public void failed(String error) {
                                    result.completeExceptionally(new IOException(error));
                                }

                                public void result(
                                        long ordinal,
                                        ProxyEngine.Exchange e,
                                        List<String> payloads,
                                        List<String> extracts) {
                                    assertEquals(List.of("original"), payloads);
                                    result.complete(e);
                                }
                            });
            run.setMatchReplace(
                    MatchReplaceTest.rules(
                            MatchReplaceTest.rule(
                                    Operation.REPLACE,
                                    Location.BODY,
                                    Field.VALUE,
                                    "",
                                    "original",
                                    "modified")));
            try {
                run.start();
                var exchange = result.get(8, TimeUnit.SECONDS);
                assertEquals("Completed", exchange.state());
                assertEquals(
                        "modified",
                        new String(
                                received.get(5, TimeUnit.SECONDS).body(), StandardCharsets.UTF_8));
                assertEquals(
                        "modified", new String(exchange.response().body(), StandardCharsets.UTF_8));
                assertEquals(
                        "original",
                        new String(exchange.originalRequest().body(), StandardCharsets.UTF_8));
                assertEquals(
                        "original",
                        new String(exchange.originalResponse().body(), StandardCharsets.UTF_8));
            } finally {
                run.stop();
            }
        }
    }
}
