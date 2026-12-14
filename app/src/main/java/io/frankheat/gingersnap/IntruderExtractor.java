package io.frankheat.gingersnap;

import java.io.IOException;
import java.util.*;
import com.google.re2j.Pattern;
import com.google.re2j.Matcher;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.IntruderSpec.*;

/** A deadline-aware CharSequence bounds pure-Java RE2 matching without leaking timeout threads. */
final class IntruderExtractor {
    static void validate(Extractor extractor) {
        if (extractor.name().isBlank() || extractor.name().length() > 64)
            throw new IllegalArgumentException("Extractor name must contain 1–64 characters");
        if (extractor.regex().isEmpty() || extractor.regex().length() > 4096)
            throw new IllegalArgumentException("Regex must contain 1–4096 characters");
        Pattern pattern = pattern(extractor);
        if (extractor.group() < 0 || extractor.group() > pattern.matcher("").groupCount())
            throw new IllegalArgumentException("Capture group does not exist");
    }

    private static final Map<Extractor, Pattern> patterns =
            new LinkedHashMap<>(16, .75f, true) {
                protected boolean removeEldestEntry(Map.Entry<Extractor, Pattern> entry) {
                    return size() > 64;
                }
            };

    private static synchronized Pattern pattern(Extractor extractor) {
        return patterns.computeIfAbsent(
                extractor,
                e -> Pattern.compile(e.regex(), e.insensitive() ? Pattern.CASE_INSENSITIVE : 0));
    }

    static String test(Extractor extractor, String text) {
        validate(extractor);
        try {
            Matcher matcher =
                    pattern(extractor).matcher(new Timed(text, System.nanoTime() + 250_000_000L));
            if (!matcher.find()) return "";
            String match = matcher.group(extractor.group());
            if (match == null) return "";
            if (match.length() > 4096) match = match.substring(0, 4096);
            return extractor.transform() == null
                    ? match
                    : new Processor(extractor.transform(), "", true).apply(match);
        } catch (Expired e) {
            return "[Regex timed out]";
        } catch (IllegalArgumentException e) {
            return "[Transform failed: " + e.getMessage() + "]";
        }
    }

    static List<String> extract(List<Extractor> extractors, Response response) {
        if (extractors.isEmpty()) return List.of();
        if (response == null) return Collections.nCopies(extractors.size(), "");
        byte[] decoded;
        try {
            decoded = BodyContent.decode(response.content(), response.headers(), MAX_BODY);
        } catch (IOException error) {
            try {
                decoded = response.content().preview(MAX_BODY);
            } catch (IOException missing) {
                decoded = new byte[0];
            }
        }
        String body = HttpMessageDocument.readable(decoded, response.headers()), full = null;
        List<String> values = new ArrayList<>();
        for (var extractor : extractors) {
            if (!extractor.bodyOnly() && full == null)
                full =
                        response.protocol().text
                                + " "
                                + response.status()
                                + " "
                                + response.reason()
                                + "\n"
                                + headerText(response.headers())
                                + "\n"
                                + body
                                + "\n"
                                + headerText(response.trailers());
            values.add(test(extractor, extractor.bodyOnly() ? body : full));
        }
        return List.copyOf(values);
    }

    private static final class Expired extends RuntimeException {}

    private record Timed(String value, long deadline) implements CharSequence {
        private void check() {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline)
                throw new Expired();
        }

        public int length() {
            check();
            return value.length();
        }

        public char charAt(int index) {
            check();
            return value.charAt(index);
        }

        public CharSequence subSequence(int start, int end) {
            check();
            return new Timed(value.substring(start, end), deadline);
        }

        public String toString() {
            check();
            return value;
        }
    }
}
