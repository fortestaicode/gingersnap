package io.frankheat.gingersnap;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Immutable run input. Editors may change their draft while an existing run keeps this snapshot. */
record IntruderSpec(
        String url,
        String template,
        Request original,
        Strategy strategy,
        List<Payload> payloads,
        List<Extractor> extractors,
        int workers,
        long delayMs,
        boolean closeConnection) {
    enum Strategy {
        ALL,
        SEQUENTIAL,
        PARALLEL,
        MATRIX
    }

    enum Kind {
        LIST,
        FILE,
        NUMBERS,
        NULL
    }

    enum Operation {
        PREFIX,
        SUFFIX,
        URL_ENCODE,
        BASE64_ENCODE,
        BASE64_DECODE,
        LOWERCASE,
        UPPERCASE,
        URL_DECODE
    }

    record Processor(Operation operation, String value, boolean nonAscii) {
        static Processor url() {
            return new Processor(Operation.URL_ENCODE, " :/?#[]@!$&'()*+,;=%\r\n\t", true);
        }

        String apply(String input) {
            return switch (operation) {
                case PREFIX -> value + input;
                case SUFFIX -> input + value;
                case LOWERCASE -> input.toLowerCase(Locale.ROOT);
                case UPPERCASE -> input.toUpperCase(Locale.ROOT);
                case BASE64_ENCODE ->
                        Base64.getEncoder().encodeToString(input.getBytes(StandardCharsets.UTF_8));
                case BASE64_DECODE ->
                        new String(Base64.getDecoder().decode(input), StandardCharsets.UTF_8);
                case URL_DECODE -> decode(input);
                case URL_ENCODE -> {
                    StringBuilder out = new StringBuilder();
                    input.codePoints()
                            .forEach(
                                    c -> {
                                        if (value.indexOf(c) >= 0 || nonAscii && c > 127) {
                                            for (byte b :
                                                    new String(Character.toChars(c))
                                                            .getBytes(StandardCharsets.UTF_8)) {
                                                int n = b & 255;
                                                out.append('%')
                                                        .append("0123456789ABCDEF".charAt(n >>> 4))
                                                        .append("0123456789ABCDEF".charAt(n & 15));
                                            }
                                        } else out.appendCodePoint(c);
                                    });
                    yield out.toString();
                }
            };
        }
    }

    private static String decode(String value) {
        try {
            return java.net.URLDecoder.decode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    record Payload(
            Kind kind,
            String text,
            String file,
            String start,
            String end,
            String step,
            int digits,
            long count,
            List<Processor> processors) {
        Payload {
            processors = List.copyOf(processors);
        }

        static Payload defaults() {
            return new Payload(Kind.LIST, "test\nexample", "", "1", "10", "1", 1, 10, List.of());
        }

        Payload withFile(String file) {
            return new Payload(Kind.FILE, text, file, start, end, step, digits, count, processors);
        }

        String process(String value) {
            if (value == null) return null;
            for (Processor p : processors) {
                value = p.apply(value);
                if (value.length() > RequestDraft.EDIT_LIMIT)
                    throw new IllegalArgumentException("Processed payload exceeds 1 MiB");
            }
            return value;
        }
    }

    record Extractor(
            String name,
            String regex,
            int group,
            boolean bodyOnly,
            boolean insensitive,
            Operation transform) {}

    IntruderSpec {
        payloads = List.copyOf(payloads);
        extractors = List.copyOf(extractors);
    }

    static IntruderSpec empty() {
        return from(
                new Request(
                        "GET",
                        java.net.URI.create("https://example.com/"),
                        List.of(new Header("Host", "example.com")),
                        new byte[0]));
    }

    static IntruderSpec from(Request request) {
        if (!request.content().omission().isEmpty())
            throw new IllegalArgumentException(CapturePolicy.INCOMPLETE);
        return new IntruderSpec(
                request.uri().toString(),
                RequestDraft.display(request, HttpMessageDocument.Mode.RAW),
                request,
                Strategy.ALL,
                List.of(Payload.defaults()),
                List.of(),
                2,
                0,
                false);
    }

    static String preview(String url, String template) {
        // The destination owns the host, but edits to the request line determine the path.
        int end = template.indexOf('\n');
        String line = end < 0 ? template : template.substring(0, end);
        try {
            var request = HttpCodec.edit(url, IntruderPlan.strip(line.trim()) + "\n\n");
            return request.method()
                    + " "
                    + HttpCodec.host(request.uri())
                    + request.uri().getRawPath();
        } catch (java.io.IOException incomplete) {
            return null;
        }
    }

    IntruderSpec draft(String url, String text) {
        return new IntruderSpec(
                url,
                text,
                original,
                strategy,
                payloads,
                extractors,
                workers,
                delayMs,
                closeConnection);
    }

    IntruderSpec strategy(Strategy value) {
        return new IntruderSpec(
                url,
                template,
                original,
                value,
                payloads,
                extractors,
                workers,
                delayMs,
                closeConnection);
    }

    IntruderSpec payload(int index, Payload value) {
        List<Payload> all = new ArrayList<>(payloads);
        while (all.size() <= index) all.add(Payload.defaults());
        all.set(index, value);
        return new IntruderSpec(
                url,
                template,
                original,
                strategy,
                all,
                extractors,
                workers,
                delayMs,
                closeConnection);
    }

    IntruderSpec extractors(List<Extractor> value) {
        return new IntruderSpec(
                url,
                template,
                original,
                strategy,
                payloads,
                value,
                workers,
                delayMs,
                closeConnection);
    }

    IntruderSpec settings(int workers, long delay, boolean close) {
        return new IntruderSpec(
                url, template, original, strategy, payloads, extractors, workers, delay, close);
    }

    static BigDecimal number(String text) {
        try {
            BigDecimal value = new BigDecimal(text);
            if (value.precision() > 32 || Math.abs(value.scale()) > 12)
                throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "Use a number with at most 32 digits and 12 decimal places");
        }
    }
}
