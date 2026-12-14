package io.frankheat.gingersnap;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.zip.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Maps an editable decoded presentation to wire bytes only on send or mode changes. */
final class RequestDraft {
    static final int EDIT_LIMIT = 1024 * 1024;

    static boolean bodyEditable(Request request) {
        return bodyAccess(request.content(), request.headers()).editable();
    }

    enum BodyRestriction {
        NONE,
        TOO_LARGE,
        NON_TEXT,
        UNSUPPORTED_ENCODING,
        DECODING_FAILED
    }

    record BodyAccess(BodyRestriction restriction, String detail) {
        boolean editable() {
            return restriction == BodyRestriction.NONE;
        }
    }

    static BodyAccess bodyAccess(byte[] body, List<Header> headers) {
        return bodyAccess(MessageBody.of(body), headers);
    }

    static BodyAccess bodyAccess(MessageBody body, List<Header> headers) {
        if (!body.omission().isEmpty())
            return new BodyAccess(BodyRestriction.DECODING_FAILED, body.omission());
        try {
            byte[] decoded = BodyContent.decode(body, headers, EDIT_LIMIT);
            return BodyContent.textual(decoded, BodyContent.charset(headers))
                    ? new BodyAccess(BodyRestriction.NONE, "")
                    : new BodyAccess(BodyRestriction.NON_TEXT, BodyContent.charset(headers).name());
        } catch (BodyContent.DecodedLimitException large) {
            return new BodyAccess(BodyRestriction.TOO_LARGE, "");
        } catch (BodyContent.UnsupportedEncodingException unsupported) {
            return new BodyAccess(
                    BodyRestriction.UNSUPPORTED_ENCODING,
                    BodyContent.encodingLabel(unsupported.encoding));
        } catch (IOException failure) {
            return new BodyAccess(
                    BodyRestriction.DECODING_FAILED,
                    BodyContent.encodingLabel(header(headers, "Content-Encoding")));
        }
    }

    static boolean bodyEditable(byte[] body, List<Header> headers) {
        return bodyAccess(body, headers).editable();
    }

    static String display(Request request, HttpMessageDocument.Mode mode) {
        if (!bodyEditable(request))
            return request.method()
                    + " "
                    + target(request.uri())
                    + " "
                    + request.protocol().text
                    + "\n"
                    + headerText(request.headers())
                    + "\n";
        return HttpMessageDocument.request(
                        new Request(
                                request.method(),
                                request.uri(),
                                request.headers(),
                                request.content(),
                                request.protocol(),
                                List.of()),
                        mode)
                .allText();
    }

    static int bodyStart(String text) throws IOException {
        int at = text.indexOf("\r\n\r\n");
        if (at >= 0) return at + 4;
        at = text.indexOf("\n\n");
        if (at >= 0) return at + 2;
        throw new IOException("Separate headers and body with a blank line");
    }

    static Request resolve(Request original, String url, String text, HttpMessageDocument.Mode mode)
            throws IOException {
        if (original != null
                && url.trim().equals(original.uri().toString())
                && text.equals(display(original, mode))) return original;
        Request parsed = HttpCodec.edit(url.trim(), text);
        List<Header> headers = parsed.headers();
        MessageBody body;
        if (original != null && !bodyEditable(original)) {
            if (!text.substring(bodyStart(text)).isEmpty())
                throw new IOException("This request body is read-only; edit its headers instead.");
            body = original.content();
        } else {
            String visible = text.substring(bodyStart(text));
            String baseline = original == null ? null : display(original, mode);
            boolean sameBody =
                    baseline != null && visible.equals(baseline.substring(bodyStart(baseline)));
            boolean sameEncoding =
                    original != null
                            && header(original.headers(), "Content-Encoding")
                                    .equalsIgnoreCase(header(parsed.headers(), "Content-Encoding"))
                            && BodyContent.charset(original.headers())
                                    .equals(BodyContent.charset(parsed.headers()));
            if (sameBody && sameEncoding) body = original.content();
            else {
                EncodedBody encoded = encodeBody(visible, headers);
                body = MessageBody.of(encoded.bytes());
                headers = encoded.headers();
            }
        }
        return new Request(
                parsed.method(),
                parsed.uri(),
                headers,
                body,
                parsed.protocol(),
                original == null ? List.of() : original.trailers());
    }

    record EncodedBody(byte[] bytes, List<Header> headers) {}

    static EncodedBody encodeBody(String visible, List<Header> headers) throws IOException {
        // Keep captured Brotli untouched until edited. Modified text needs no native encoder:
        // remove only br from the coding chain, retaining supported gzip/deflate layers.
        List<String> codings =
                new ArrayList<>(
                        Arrays.asList(
                                header(headers, "Content-Encoding")
                                        .toLowerCase(Locale.ROOT)
                                        .split(",")));
        boolean brotli = codings.removeIf(c -> c.trim().equals("br"));
        if (brotli) {
            List<Header> updated = new ArrayList<>(headers);
            String name =
                    headers.stream()
                            .filter(h -> h.name().equalsIgnoreCase("Content-Encoding"))
                            .findFirst()
                            .map(Header::name)
                            .orElse("Content-Encoding");
            updated.removeIf(h -> h.name().equalsIgnoreCase("Content-Encoding"));
            String remaining =
                    String.join(
                            ", ",
                            codings.stream()
                                    .map(String::trim)
                                    .filter(c -> !c.isEmpty() && !c.equals("identity"))
                                    .toList());
            if (!remaining.isEmpty()) updated.add(new Header(name, remaining));
            headers = List.copyOf(updated);
        }
        byte[] body;
        try {
            ByteBuffer encoded =
                    BodyContent.charset(headers)
                            .newEncoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .encode(CharBuffer.wrap(visible));
            body = new byte[encoded.remaining()];
            encoded.get(body);
        } catch (CharacterCodingException e) {
            throw new IOException("The body contains characters unsupported by its charset", e);
        }
        for (String coding :
                header(headers, "Content-Encoding").toLowerCase(Locale.ROOT).split(",")) {
            coding = coding.trim();
            if (coding.isEmpty() || coding.equals("identity")) continue;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (OutputStream compressor =
                    switch (coding) {
                        case "gzip", "x-gzip" -> new GZIPOutputStream(out);
                        case "deflate" -> new DeflaterOutputStream(out);
                        default -> throw new IOException("Unsupported content encoding: " + coding);
                    }) {
                compressor.write(body);
            }
            body = out.toByteArray();
        }
        if (body.length > MAX_BODY) throw new IOException("Body exceeds 8 MiB");
        if (brotli) {
            List<Header> updated = new ArrayList<>(headers);
            String name =
                    headers.stream()
                            .filter(h -> h.name().equalsIgnoreCase("Content-Length"))
                            .findFirst()
                            .map(Header::name)
                            .orElse(null);
            if (name != null) {
                updated.removeIf(h -> h.name().equalsIgnoreCase("Content-Length"));
                updated.add(new Header(name, Integer.toString(body.length)));
            }
            headers = List.copyOf(updated);
        }
        return new EncodedBody(body, headers);
    }
}
