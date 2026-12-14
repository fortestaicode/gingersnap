package io.frankheat.gingersnap;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Editable status/headers and bounded decoded text; binary bodies/trailers retain exact captured bytes. */
final class ResponseDraft {
    static RequestDraft.BodyAccess bodyAccess(Response response) {
        return response.content().length() > MAX_BODY
                ? new RequestDraft.BodyAccess(RequestDraft.BodyRestriction.TOO_LARGE, "")
                : RequestDraft.bodyAccess(response.content(), response.headers());
    }

    static boolean bodyEditable(Response response) {
        return bodyAccess(response).editable();
    }

    static String display(Response response, HttpMessageDocument.Mode mode) {
        if (!bodyEditable(response))
            return response.protocol().text
                    + " "
                    + response.status()
                    + (response.reason().isEmpty() ? "" : " " + response.reason())
                    + "\n"
                    + headerText(response.headers())
                    + "\n";
        return HttpMessageDocument.response(
                        new Response(
                                response.status(),
                                response.reason(),
                                response.headers(),
                                response.content(),
                                response.protocol(),
                                List.of()),
                        mode)
                .allText();
    }

    static Response resolve(
            Response original, String text, HttpMessageDocument.Mode mode, boolean head)
            throws IOException {
        if (text.equals(display(original, mode))) return original;
        int bodyStart = RequestDraft.bodyStart(text);
        String headerPart = text.substring(0, bodyStart).replace("\r\n", "\n");
        Head parsed =
                readHead(
                        new ByteArrayInputStream(headerPart.getBytes(StandardCharsets.ISO_8859_1)));
        String[] first = parsed.line().split(" ", 3);
        if (first.length < 2 || !first[1].matches("[2-5][0-9]{2}"))
            throw new IOException("Use a final HTTP status code between 200 and 599.");
        Protocol protocol = Protocol.parse(first[0]);
        if (protocol != original.protocol())
            throw new IOException("The response protocol is fixed by the connection.");
        int status = Integer.parseInt(first[1]);
        String reason = protocol == Protocol.HTTP_2 ? "" : first.length == 3 ? first[2] : "";
        for (char c : reason.toCharArray())
            if (c < 32 || c == 127) throw new IOException("Invalid response reason phrase.");
        List<Header> headers = new ArrayList<>(parsed.headers());
        String visible = text.substring(bodyStart), baseline = display(original, mode);
        MessageBody body;
        if (!bodyEditable(original)) {
            if (!visible.isEmpty())
                throw new IOException(
                        "This response body is read-only; edit its status and headers instead.");
            body = original.content();
        } else if (visible.equals(baseline.substring(RequestDraft.bodyStart(baseline)))
                && header(original.headers(), "Content-Encoding")
                        .equalsIgnoreCase(header(headers, "Content-Encoding"))
                && BodyContent.charset(original.headers()).equals(BodyContent.charset(headers)))
            body = original.content();
        else {
            RequestDraft.EncodedBody encoded = RequestDraft.encodeBody(visible, headers);
            body = MessageBody.of(encoded.bytes());
            headers = new ArrayList<>(encoded.headers());
        }
        if ((head || status == 204 || status == 205 || status == 304) && body.length() > 0)
            throw new IOException("HEAD, 204, 205 and 304 responses cannot include a body.");
        // Framing belongs to the downstream transport. HEAD/304 may advertise representation
        // length.
        headers.removeIf(
                h ->
                        h.name().equalsIgnoreCase("Transfer-Encoding")
                                || h.name().equalsIgnoreCase("Trailer")
                                || h.name().equalsIgnoreCase("Content-Length")
                                        && !(head || status == 304));
        if (!head && status != 204 && status != 304)
            headers.add(
                    new Header(
                            protocol == Protocol.HTTP_2 ? "content-length" : "Content-Length",
                            Long.toString(body.length())));
        return new Response(
                status, reason, List.copyOf(headers), body, protocol, original.trailers());
    }
}
