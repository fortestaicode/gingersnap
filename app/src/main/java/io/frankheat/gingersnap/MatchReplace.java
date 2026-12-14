package io.frankheat.gingersnap;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Immutable ordered project rules. Literal matching never treats replacement text as an expression. */
final class MatchReplace {
    static final int LIMIT = 1024 * 1024;
    static final MatchReplace EMPTY = new MatchReplace(List.of(), ScopeRules.EMPTY);

    enum Tool {
        PROXY,
        REPEATER,
        INTRUDER
    }

    enum Direction {
        REQUEST,
        RESPONSE,
        BOTH
    }

    enum Location {
        HEADERS,
        BODY,
        BOTH
    }

    enum Field {
        NAME,
        VALUE,
        BOTH
    }

    enum Operation {
        REPLACE,
        SET_HEADER,
        REMOVE_HEADER,
        REMOVE_HEADER_IF_VALUE
    }

    record Rule(
            String id,
            String name,
            boolean enabled,
            Set<Tool> tools,
            Direction direction,
            Location location,
            Field field,
            Operation operation,
            String headerName,
            String match,
            String replacement,
            boolean caseSensitive,
            boolean inScope,
            boolean highlightChanges) {
        Rule(
                String id,
                String name,
                boolean enabled,
                Set<Tool> tools,
                Direction direction,
                Location location,
                Field field,
                Operation operation,
                String headerName,
                String match,
                String replacement,
                boolean caseSensitive,
                boolean inScope) {
            this(
                    id,
                    name,
                    enabled,
                    tools,
                    direction,
                    location,
                    field,
                    operation,
                    headerName,
                    match,
                    replacement,
                    caseSensitive,
                    inScope,
                    true);
        }

        Rule {
            tools = Set.copyOf(tools);
            headerName = headerName.trim();
            if (name.isBlank() || name.length() > 100)
                throw new IllegalArgumentException("Enter a rule name (up to 100 characters)");
            if (tools.isEmpty()) throw new IllegalArgumentException("Select at least one tool");
            if (match.length() > 8192 || replacement.length() > 8192)
                throw new IllegalArgumentException(
                        "Match and replacement must not exceed 8,192 characters");
            if ((operation == Operation.REPLACE || operation == Operation.REMOVE_HEADER_IF_VALUE)
                    && match.isEmpty()) throw new IllegalArgumentException("Enter text to match");
            if ((operation != Operation.REPLACE || !headerName.isEmpty()) && !token(headerName))
                throw new IllegalArgumentException("Enter a valid header name");
            if (operation != Operation.REPLACE && location != Location.HEADERS)
                throw new IllegalArgumentException("Header operations require Headers");
            if (location != Location.BODY && !validValue(replacement))
                throw new IllegalArgumentException(
                        "Header replacements cannot contain control characters or non-Latin-1 characters");
        }

        static Rule create() {
            return new Rule(
                    UUID.randomUUID().toString(),
                    "New rule",
                    true,
                    Set.of(Tool.PROXY),
                    Direction.REQUEST,
                    Location.HEADERS,
                    Field.VALUE,
                    Operation.REPLACE,
                    "",
                    "text",
                    "",
                    true,
                    false);
        }

        Rule enabled(boolean value) {
            return new Rule(
                    id,
                    name,
                    value,
                    tools,
                    direction,
                    location,
                    field,
                    operation,
                    headerName,
                    match,
                    replacement,
                    caseSensitive,
                    inScope,
                    highlightChanges);
        }
    }

    /** A normal, editable rule; a stable ID prevents duplicate migration. */
    static Rule privacyHeaderRule() {
        return new Rule(
                "privacy-requested-with",
                "Hide app identifier",
                true,
                Set.of(Tool.PROXY),
                Direction.REQUEST,
                Location.HEADERS,
                Field.VALUE,
                Operation.REMOVE_HEADER_IF_VALUE,
                "X-Requested-With",
                BuildConfig.APPLICATION_ID,
                "",
                true,
                false,
                false);
    }

    static List<Rule> withPrivacyDefault(List<Rule> existing) {
        if (existing.stream().anyMatch(r -> r.id().equals("privacy-requested-with")))
            return List.copyOf(existing);
        List<Rule> result = new ArrayList<>(existing);
        result.add(privacyHeaderRule());
        return List.copyOf(result);
    }

    record Result<T>(T value, String note, boolean highlighted) {
        Result(T value, String note) {
            this(value, note, true);
        }
    }

    final List<Rule> rules;
    final ScopeRules scope;
    private final Map<Rule, Literal> literals;

    MatchReplace(List<Rule> rules, ScopeRules scope) {
        if (rules.size() > 100) throw new IllegalArgumentException("Use at most 100 rules");
        if (rules.stream()
                        .mapToLong(
                                r ->
                                        r.name.length()
                                                + r.headerName.length()
                                                + r.match.length()
                                                + r.replacement.length())
                        .sum()
                > 64 * 1024)
            throw new IllegalArgumentException(
                    "Combined rule text must not exceed 64 KiB per project");
        this.rules = List.copyOf(rules);
        this.scope = scope;
        Map<Rule, Literal> compiled = new HashMap<>();
        for (Rule r : rules) if (r.operation == Operation.REPLACE) compiled.put(r, new Literal(r));
        literals = Map.copyOf(compiled);
    }

    private List<Rule> applicable(Tool tool, boolean response, java.net.URI uri) {
        return rules.stream()
                .filter(
                        r ->
                                r.enabled
                                        && r.tools.contains(tool)
                                        && (r.direction == Direction.BOTH
                                                || r.direction
                                                        == (response
                                                                ? Direction.RESPONSE
                                                                : Direction.REQUEST))
                                        && (!r.inScope || scope.contains(uri)))
                .toList();
    }

    boolean bodyRules(Tool tool, java.net.URI uri) {
        return applicable(tool, true, uri).stream().anyMatch(r -> r.location != Location.HEADERS);
    }

    Result<Request> request(Tool tool, Request request) {
        var edit =
                edit(
                        applicable(tool, false, request.uri()),
                        request.headers(),
                        request.content(),
                        true);
        return new Result<>(
                edit.changed
                        ? new Request(
                                request.method(),
                                request.uri(),
                                edit.headers,
                                edit.body,
                                request.protocol(),
                                edit.bodyChanged ? List.of() : request.trailers())
                        : request,
                edit.note,
                edit.highlighted);
    }

    Result<Response> response(Tool tool, java.net.URI uri, Response response, boolean bodyAllowed) {
        var edit =
                edit(
                        applicable(tool, true, uri),
                        response.headers(),
                        response.content(),
                        bodyAllowed);
        return new Result<>(
                edit.changed
                        ? new Response(
                                response.status(),
                                response.reason(),
                                edit.headers,
                                edit.body,
                                response.protocol(),
                                edit.bodyChanged ? List.of() : response.trailers())
                        : response,
                edit.note,
                edit.highlighted);
    }

    private record Edit(
            List<Header> headers,
            MessageBody body,
            boolean changed,
            boolean bodyChanged,
            String note,
            boolean highlighted) {}

    private Edit edit(
            List<Rule> active, List<Header> original, MessageBody body, boolean bodyAllowed) {
        List<Header> headers = new ArrayList<>(original);
        MessageBody current = body;
        boolean changedBody = false, highlighted = false;
        List<String> notes = new ArrayList<>();
        for (Rule rule : active) {
            List<Header> ruleHeaders = List.copyOf(headers);
            MessageBody ruleBody = current;
            // Decode using the representation's current headers, before a rule can rename
            // Content-Encoding.
            List<Header> representation = List.copyOf(headers);
            if (rule.location != Location.BODY) {
                List<Header> beforeHeaders = headers;
                List<Header> next = new ArrayList<>();
                boolean set = false;
                for (Header h : headers) {
                    boolean selected =
                            rule.headerName.isEmpty() || h.name().equalsIgnoreCase(rule.headerName);
                    if (!selected) {
                        next.add(h);
                        continue;
                    }
                    if (rule.operation != Operation.REPLACE && framing(h.name())) {
                        notes.add(rule.name + ": framing header managed automatically");
                        next.add(h);
                        set = true;
                        continue;
                    }
                    if (rule.operation == Operation.REMOVE_HEADER) continue;
                    if (rule.operation == Operation.REMOVE_HEADER_IF_VALUE) {
                        boolean matches =
                                rule.caseSensitive
                                        ? h.value().trim().equals(rule.match)
                                        : h.value().trim().equalsIgnoreCase(rule.match);
                        if (!matches) next.add(h);
                        continue;
                    }
                    if (rule.operation == Operation.SET_HEADER) {
                        if (!set) {
                            next.add(new Header(rule.headerName, rule.replacement));
                            set = true;
                        }
                        continue;
                    }
                    try {
                        String
                                name =
                                        rule.field == Field.VALUE
                                                ? h.name()
                                                : replaceConfigured(h.name(), rule),
                                value =
                                        rule.field == Field.NAME
                                                ? h.value()
                                                : replaceConfigured(h.value(), rule);
                        if ((framing(name) || framing(h.name()))
                                && (!name.equals(h.name()) || !value.equals(h.value()))) {
                            notes.add(rule.name + ": framing header managed automatically");
                            next.add(h);
                        } else if (!token(name)
                                || !validValue(value)
                                || name.length() + value.length() > 8192) {
                            notes.add(rule.name + ": invalid header result; header unchanged");
                            next.add(h);
                        } else next.add(new Header(name, value));
                    } catch (IllegalArgumentException oversized) {
                        notes.add(rule.name + ": header replacement skipped (size limit)");
                        next.add(h);
                    }
                }
                if (rule.operation == Operation.SET_HEADER && !set) {
                    if (framing(rule.headerName))
                        notes.add(rule.name + ": framing header managed automatically");
                    else next.add(new Header(rule.headerName, rule.replacement));
                }
                if (next.stream().mapToLong(h -> h.name().length() + h.value().length() + 4L).sum()
                        > MAX_HEAD) {
                    notes.add(rule.name + ": header rule skipped (header size limit)");
                    headers = beforeHeaders;
                } else headers = next;
            }
            if (rule.location != Location.HEADERS) {
                try {
                    if (!bodyAllowed) throw new IOException("streaming or oversized body");
                    if (current.length() > LIMIT || !current.omission().isEmpty())
                        throw new IOException("body unavailable or larger than 1 MiB");
                    String type = header(representation, "Content-Type").toLowerCase(Locale.ROOT);
                    if (!(type.startsWith("text/")
                            || type.contains("json")
                            || type.contains("xml")
                            || type.contains("javascript")
                            || type.contains("x-www-form-urlencoded")
                            || type.isBlank()))
                        throw new IOException("binary or unsupported media type");
                    byte[] bytes = BodyContent.decode(current, representation, LIMIT);
                    Charset charset = BodyContent.charset(representation);
                    if (!BodyContent.textual(bytes, charset))
                        throw new IOException("body is not valid text");
                    String text = new String(bytes, charset),
                            updated = replaceConfigured(text, rule);
                    if (!updated.equals(text)) {
                        ByteBuffer encoded =
                                charset.newEncoder()
                                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                                        .onMalformedInput(CodingErrorAction.REPORT)
                                        .encode(CharBuffer.wrap(updated));
                        if (encoded.remaining() > LIMIT)
                            throw new IOException("replacement exceeds 1 MiB");
                        byte[] data = new byte[encoded.remaining()];
                        encoded.get(data);
                        current = MessageBody.of(data);
                        changedBody = true;
                        headers.removeIf(
                                h ->
                                        Set.of(
                                                        "content-encoding",
                                                        "content-length",
                                                        "transfer-encoding",
                                                        "trailer",
                                                        "content-md5",
                                                        "digest")
                                                .contains(h.name().toLowerCase(Locale.ROOT)));
                        headers.add(new Header("Content-Length", Integer.toString(data.length)));
                    }
                } catch (IOException | RuntimeException error) {
                    notes.add(
                            rule.name
                                    + ": body rule skipped ("
                                    + (error.getMessage() == null
                                            ? "unavailable body"
                                            : error.getMessage())
                                    + ")");
                }
            }
            highlighted |=
                    rule.highlightChanges && (!headers.equals(ruleHeaders) || current != ruleBody);
        }
        return new Edit(
                List.copyOf(headers),
                current,
                changedBody || !headers.equals(original),
                changedBody,
                notes.isEmpty()
                        ? ""
                        : "Match & Replace: " + String.join("; ", new LinkedHashSet<>(notes)),
                highlighted);
    }

    /** KMP keeps repeated-prefix literal matching linear, including case-insensitive searches. */
    private static final class Literal {
        final char[] needle;
        final int[] prefix;
        final boolean sensitive;

        Literal(Rule rule) {
            sensitive = rule.caseSensitive;
            needle = rule.match.toCharArray();
            for (int i = 0; i < needle.length; i++) needle[i] = fold(needle[i], sensitive);
            prefix = new int[needle.length];
            for (int i = 1, j = 0; i < needle.length; i++) {
                while (j > 0 && needle[i] != needle[j]) j = prefix[j - 1];
                if (needle[i] == needle[j]) j++;
                prefix[i] = j;
            }
        }

        static char fold(char c, boolean sensitive) {
            return sensitive ? c : Character.toLowerCase(Character.toUpperCase(c));
        }
    }

    private String replaceConfigured(String value, Rule rule) {
        return replace(value, rule, literals.get(rule));
    }

    static String replace(String value, Rule rule) {
        return replace(value, rule, new Literal(rule));
    }

    private static String replace(String value, Rule rule, Literal literal) {
        StringBuilder result = null;
        int from = 0, matched = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = Literal.fold(value.charAt(i), literal.sensitive);
            while (matched > 0 && c != literal.needle[matched])
                matched = literal.prefix[matched - 1];
            if (c == literal.needle[matched]) matched++;
            if (matched == literal.needle.length) {
                if (result == null) result = new StringBuilder();
                int end = i + 1;
                result.append(value, from, end - literal.needle.length).append(rule.replacement);
                from = end;
                matched = 0;
                if (result.length() > LIMIT * 2)
                    throw new IllegalArgumentException("Replacement result exceeds size limit");
            }
        }
        return result == null ? value : result.append(value, from, value.length()).toString();
    }

    private static boolean framing(String name) {
        return Set.of("content-length", "transfer-encoding", "trailer")
                .contains(name.toLowerCase(Locale.ROOT));
    }

    private static boolean token(String value) {
        return !value.isEmpty() && value.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    }

    private static boolean validValue(String value) {
        return value.chars().allMatch(c -> c == '\t' || c >= 32 && c <= 255 && c != 127);
    }

    static String note(String a, String b) {
        return a.isEmpty() ? b : b.isEmpty() ? a : a + "\n" + b;
    }
}
