package io.frankheat.gingersnap;

import java.io.*;
import java.math.*;
import java.util.*;
import static io.frankheat.gingersnap.IntruderSpec.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Random-access payload sequences and mixed-radix indexing avoid materializing attack combinations. */
final class IntruderPlan implements AutoCloseable {
    static final char MARK = '§';
    static final int MAX_POSITIONS = 16;

    record Position(int start, int end, String original) {}

    record Candidate(String raw, List<String> payloads) {}

    interface Values extends AutoCloseable {
        long size();

        String get(long index) throws IOException;

        default void close() throws IOException {}
    }

    interface Files {
        Values open(String id) throws IOException;
    }

    final IntruderSpec spec;
    final List<Position> positions;
    final List<Values> sets = new ArrayList<>();
    final long total;

    IntruderPlan(IntruderSpec spec, Files files) throws IOException {
        this.spec = spec;
        positions = positions(spec.template());
        if (spec.template().length() > RequestDraft.EDIT_LIMIT)
            throw new IllegalArgumentException("Request template exceeds 1 MiB");
        if (spec.workers() < 1
                || spec.workers() > 8
                || spec.delayMs() < 0
                || spec.delayMs() > 3_600_000)
            throw new IllegalArgumentException(
                    "Use 1–8 workers and a delay between 0 and 3600000 ms");
        if (spec.extractors().size() > 8)
            throw new IllegalArgumentException("Use at most 8 extractors");
        for (var extractor : spec.extractors()) IntruderExtractor.validate(extractor);
        boolean shared = spec.strategy() == Strategy.ALL || spec.strategy() == Strategy.SEQUENTIAL;
        int count = shared ? 1 : Math.max(1, positions.size());
        try {
            for (int i = 0; i < count; i++) sets.add(values(payload(i), files));
            if (positions.isEmpty() && payload(0).kind() != Kind.NULL)
                throw new IllegalArgumentException(
                        "Select request text and add a position, or choose Null payloads");
            long size = sets.get(0).size();
            if (spec.strategy() == Strategy.SEQUENTIAL)
                size = Math.multiplyExact(size, Math.max(1, positions.size()));
            if (spec.strategy() == Strategy.PARALLEL)
                for (var set : sets)
                    if (set.size() != size)
                        throw new IllegalArgumentException(
                                "Parallel payload sets must have the same number of items");
            if (spec.strategy() == Strategy.MATRIX)
                for (int i = 1; i < sets.size(); i++)
                    size = Math.multiplyExact(size, sets.get(i).size());
            if (size < 1) throw new IllegalArgumentException("Add at least one payload");
            total = size;
            // Validate the unmodified request; a bad individual payload is a result error, not a
            // run-wide failure.
            request(new Candidate(strip(spec.template()), List.of()));
        } catch (Exception error) {
            close();
            if (error instanceof ArithmeticException)
                throw new IllegalArgumentException(
                        "The number of requests exceeds the supported range");
            throw error;
        }
    }

    Payload payload(int i) {
        return i < spec.payloads().size() ? spec.payloads().get(i) : Payload.defaults();
    }

    static List<Position> positions(String text) {
        List<Position> result = new ArrayList<>();
        int at = 0;
        while ((at = text.indexOf(MARK, at)) >= 0) {
            int end = text.indexOf(MARK, at + 1);
            if (end < 0)
                throw new IllegalArgumentException("Each position must have two § markers");
            result.add(new Position(at, end + 1, text.substring(at + 1, end)));
            if (result.size() > MAX_POSITIONS)
                throw new IllegalArgumentException("Use at most 16 positions");
            at = end + 1;
        }
        return List.copyOf(result);
    }

    static String strip(String text) {
        return text.replace(String.valueOf(MARK), "");
    }

    Candidate candidate(long index) throws IOException {
        if (index < 0 || index >= total) throw new IndexOutOfBoundsException();
        String[] replacements = new String[positions.size()];
        List<String> used = new ArrayList<>();
        switch (spec.strategy()) {
            case ALL -> {
                String value = payload(0).process(sets.get(0).get(index));
                Arrays.fill(replacements, value);
                used.add(value == null ? "—" : value);
            }
            case SEQUENTIAL -> {
                int n = Math.max(1, positions.size());
                String value = payload(0).process(sets.get(0).get(index / n));
                if (!positions.isEmpty()) replacements[(int) (index % n)] = value;
                used.add(value == null ? "—" : value);
            }
            case PARALLEL -> {
                for (int i = 0; i < positions.size(); i++) {
                    String value = payload(i).process(sets.get(i).get(index));
                    replacements[i] = value;
                    used.add(value == null ? "—" : value);
                }
            }
            case MATRIX -> {
                long remaining = index;
                for (int i = positions.size() - 1; i >= 0; i--) {
                    long size = sets.get(i).size();
                    replacements[i] = payload(i).process(sets.get(i).get(remaining % size));
                    remaining /= size;
                }
                for (String value : replacements) used.add(value == null ? "—" : value);
            }
        }
        // Validate the final size before StringBuilder growth can allocate many copies of a
        // large payload. Soft limits must protect allocation, not just the finished string.
        long length = spec.template().length();
        for (int i = 0; i < positions.size(); i++) {
            Position position = positions.get(i);
            length +=
                    (replacements[i] == null
                                    ? position.original().length()
                                    : replacements[i].length())
                            - (position.end() - position.start());
        }
        if (length > RequestDraft.EDIT_LIMIT)
            throw new IllegalArgumentException("Generated request exceeds 1 MiB");
        StringBuilder result = new StringBuilder((int) length);
        int at = 0;
        for (int i = 0; i < positions.size(); i++) {
            Position p = positions.get(i);
            result.append(spec.template(), at, p.start())
                    .append(replacements[i] == null ? p.original() : replacements[i]);
            at = p.end();
        }
        result.append(spec.template(), at, spec.template().length());
        return new Candidate(result.toString(), List.copyOf(used));
    }

    Request request(Candidate candidate) throws IOException {
        Request request =
                RequestDraft.resolve(
                        spec.original(), spec.url(), candidate.raw(), HttpMessageDocument.Mode.RAW);
        if (spec.closeConnection() && request.protocol() == Protocol.HTTP_1_1)
            request =
                    new Request(
                            request.method(),
                            request.uri(),
                            withHeader(request.headers(), "Connection", "close"),
                            request.content(),
                            request.protocol(),
                            request.trailers());
        return request;
    }

    private static List<Header> withHeader(List<Header> headers, String name, String value) {
        List<Header> result = new ArrayList<>();
        for (Header header : headers) if (!header.name().equalsIgnoreCase(name)) result.add(header);
        result.add(new Header(name, value));
        return List.copyOf(result);
    }

    static Values values(Payload payload, Files files) throws IOException {
        return switch (payload.kind()) {
            case FILE -> files.open(payload.file());
            case LIST -> {
                List<String> lines = new ArrayList<>();
                try (BufferedReader reader = new BufferedReader(new StringReader(payload.text()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (lines.isEmpty() && line.startsWith("\uFEFF")) line = line.substring(1);
                        lines.add(line);
                    }
                }
                if (lines.size() > 200_000)
                    throw new IllegalArgumentException("Wordlist exceeds 200000 items");
                yield new Values() {
                    public long size() {
                        return lines.size();
                    }

                    public String get(long index) {
                        return lines.get(Math.toIntExact(index));
                    }
                };
            }
            case NULL -> {
                if (payload.count() < 1)
                    throw new IllegalArgumentException(
                            "The number of Null payloads must be positive");
                yield new Values() {
                    public long size() {
                        return payload.count();
                    }

                    public String get(long index) {
                        return null;
                    }
                };
            }
            case NUMBERS -> {
                BigDecimal start = IntruderSpec.number(payload.start()),
                        end = IntruderSpec.number(payload.end()),
                        step = IntruderSpec.number(payload.step());
                if (step.signum() == 0
                        || end.compareTo(start) != 0
                                && Integer.signum(end.compareTo(start)) != step.signum())
                    throw new IllegalArgumentException(
                            "The increment must move from Start toward End");
                if (payload.digits() < 1 || payload.digits() > 64)
                    throw new IllegalArgumentException("Minimum digits must be between 1 and 64");
                long count = end.subtract(start).divideToIntegralValue(step).longValueExact() + 1;
                if (count < 1) throw new IllegalArgumentException("Invalid numerical range");
                yield new Values() {
                    public long size() {
                        return count;
                    }

                    public String get(long index) {
                        String value =
                                start.add(step.multiply(BigDecimal.valueOf(index)))
                                        .stripTrailingZeros()
                                        .toPlainString();
                        boolean negative = value.startsWith("-");
                        String unsigned = negative ? value.substring(1) : value;
                        int decimal = unsigned.indexOf('.'),
                                digits = decimal < 0 ? unsigned.length() : decimal;
                        return (negative ? "-" : "")
                                + "0".repeat(Math.max(0, payload.digits() - digits))
                                + unsigned;
                    }
                };
            }
        };
    }

    public void close() {
        for (Values values : sets)
            try {
                values.close();
            } catch (IOException ignored) {
            }
    }
}
