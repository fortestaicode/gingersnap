package io.frankheat.gingersnap;

import java.util.*;

/** Tolerant, bounded lexical analysis for display only. Offsets are UTF-16; input is never rewritten. */
public final class HttpSyntax {
    public static final int MAX_CHARS = 256 * 1024, MAX_TOKENS = 3000;

    public enum Kind {
        METHOD,
        TARGET,
        VERSION,
        INFORMATIONAL,
        SUCCESS,
        REDIRECT,
        CLIENT_ERROR,
        SERVER_ERROR,
        HEADER,
        HEADER_VALUE,
        KEY,
        STRING,
        NUMBER,
        LITERAL,
        PUNCTUATION,
        TAG,
        ATTRIBUTE,
        COMMENT,
        KEYWORD
    }

    public record Token(int start, int end, Kind kind) {}

    private static final Set<String> KEYWORDS =
            Set.of(
                    "const",
                    "let",
                    "var",
                    "function",
                    "return",
                    "if",
                    "else",
                    "for",
                    "while",
                    "class",
                    "new",
                    "throw",
                    "try",
                    "catch",
                    "async",
                    "await",
                    "import",
                    "export",
                    "default",
                    "null",
                    "undefined",
                    "true",
                    "false",
                    "this",
                    "typeof",
                    "in",
                    "of",
                    "switch",
                    "case",
                    "break",
                    "continue",
                    "delete",
                    "extends",
                    "static",
                    "yield");

    public static List<Token> tokenize(String source) {
        Scanner scanner = new Scanner(source);
        scanner.message();
        return List.copyOf(scanner.tokens);
    }

    public static Kind status(int code) {
        return switch (code / 100) {
            case 1 -> Kind.INFORMATIONAL;
            case 2 -> Kind.SUCCESS;
            case 3 -> Kind.REDIRECT;
            case 4 -> Kind.CLIENT_ERROR;
            case 5 -> Kind.SERVER_ERROR;
            default -> Kind.VERSION;
        };
    }

    private static final class Scanner {
        final String text;
        final int limit;
        final List<Token> tokens = new ArrayList<>();

        Scanner(String text) {
            this.text = text;
            limit = Math.min(text.length(), MAX_CHARS);
        }

        boolean available() {
            return tokens.size() < MAX_TOKENS && !Thread.currentThread().isInterrupted();
        }

        void add(int start, int end, Kind kind) {
            if (start >= 0 && end > start && end <= limit && available())
                tokens.add(new Token(start, end, kind));
        }

        int lineEnd(int at) {
            int end = text.indexOf('\n', at);
            return end < 0 || end > limit ? limit : end;
        }

        int trimEnd(int start, int end) {
            while (end > start
                    && (text.charAt(end - 1) == '\r'
                            || text.charAt(end - 1) == ' '
                            || text.charAt(end - 1) == '\t')) end--;
            return end;
        }

        int spaces(int at, int end) {
            while (at < end && Character.isWhitespace(text.charAt(at))) at++;
            return at;
        }

        int wordEnd(int at, int end) {
            while (at < end && !Character.isWhitespace(text.charAt(at))) at++;
            return at;
        }

        boolean matches(int at, String value) {
            return at + value.length() <= limit
                    && text.regionMatches(true, at, value, 0, value.length());
        }

        int find(String value, int start, int end) {
            for (int i = start; i + value.length() <= end; i++)
                if (text.regionMatches(true, i, value, 0, value.length())) return i;
            return end;
        }

        void message() {
            int start = 0, end = 0;
            boolean found = false;
            // A Repeater response may have a short metadata line before the HTTP message.
            for (int lines = 0; lines < 5 && start < limit; lines++) {
                end = trimEnd(start, lineEnd(start));
                int first = wordEnd(start, end),
                        second = spaces(first, end),
                        secondEnd = wordEnd(second, end),
                        third = spaces(secondEnd, end);
                if (matches(start, "HTTP/")) {
                    if (secondEnd - second == 3 && digits(second, secondEnd)) {
                        add(start, first, Kind.VERSION);
                        add(
                                second,
                                secondEnd,
                                status(Integer.parseInt(text.substring(second, secondEnd))));
                        found = true;
                        break;
                    }
                } else if (first > start
                        && first - start <= 24
                        && third < end
                        && matches(third, "HTTP/")
                        && validMethod(start, first)) {
                    add(start, first, Kind.METHOD);
                    add(second, secondEnd, Kind.TARGET);
                    add(third, end, Kind.VERSION);
                    found = true;
                    break;
                }
                start = lineEnd(start) + 1;
            }
            if (!found) return;
            int pos = lineEnd(start) + 1;
            String type = "";
            while (pos < limit && available()) {
                int rawEnd = lineEnd(pos);
                end = trimEnd(pos, rawEnd);
                if (end == pos) {
                    pos = rawEnd + 1;
                    break;
                }
                int colon = text.indexOf(':', pos);
                if (colon > pos && colon < end) {
                    add(pos, colon, Kind.HEADER);
                    add(colon, colon + 1, Kind.PUNCTUATION);
                    int value = spaces(colon + 1, end);
                    String name = text.substring(pos, colon);
                    // Header values are opaque HTTP field values, not body-language tokens.
                    // Content-Type selects the body lexer without styling its value differently.
                    add(value, end, Kind.HEADER_VALUE);
                    if (name.equalsIgnoreCase("Content-Type"))
                        type = text.substring(value, end).toLowerCase(Locale.ROOT);
                }
                pos = rawEnd + 1;
            }
            if (pos >= limit || !available()) return;
            int first = spaces(pos, limit);
            if (type.contains("json")
                    || (type.isEmpty()
                            && first < limit
                            && (text.charAt(first) == '{' || text.charAt(first) == '[')))
                code(pos, limit, 0);
            else if (type.contains("html") || type.contains("xml")) markup(pos, limit);
            else if (type.contains("x-www-form-urlencoded")) pairs(pos, limit, '&');
            else if (type.contains("javascript") || type.contains("ecmascript"))
                code(pos, limit, 1);
            else if (type.contains("text/css")) code(pos, limit, 2);
        }

        boolean digits(int start, int end) {
            if (start == end) return false;
            for (int i = start; i < end; i++) if (!Character.isDigit(text.charAt(i))) return false;
            return true;
        }

        boolean validMethod(int start, int end) {
            for (int i = start; i < end; i++) {
                char c = text.charAt(i);
                if (!(c >= 'A' && c <= 'Z') && "!#$%&'*+.^_`|~-".indexOf(c) < 0) return false;
            }
            return true;
        }

        void url(int start, int end) {
            int query = text.indexOf('?', start);
            if (query < start || query >= end) {
                add(start, end, Kind.TARGET);
                return;
            }
            add(start, query, Kind.TARGET);
            add(query, query + 1, Kind.PUNCTUATION);
            pairs(query + 1, end, '&');
        }

        void pairs(int start, int end, char delimiter) {
            int pos = start;
            while (pos < end && available()) {
                int next = text.indexOf(delimiter, pos);
                if (next < 0 || next > end) next = end;
                int equal = text.indexOf('=', pos);
                int keyStart = spaces(pos, next);
                if (equal >= keyStart && equal < next) {
                    add(keyStart, equal, Kind.KEY);
                    add(equal, equal + 1, Kind.PUNCTUATION);
                    add(equal + 1, next, Kind.STRING);
                } else add(keyStart, next, Kind.KEY);
                if (next < end) add(next, next + 1, Kind.PUNCTUATION);
                pos = next + 1;
            }
        }

        int quoted(int start, int end) {
            char quote = text.charAt(start);
            int at = start + 1;
            while (at < end) {
                char c = text.charAt(at++);
                if (c == '\\' && at < end) at++;
                else if (c == quote) break;
                else if (c == '\n' && quote != '`') break;
            }
            return at;
        }

        boolean identifier(char c) {
            return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '-';
        }

        void code(int start, int end, int language) {
            int pos = start;
            while (pos < end && available()) {
                char c = text.charAt(pos);
                if (Character.isWhitespace(c)) {
                    pos++;
                    continue;
                }
                if (c == '"' || (language != 0 && (c == '\'' || c == '`'))) {
                    int stop = quoted(pos, end);
                    int after = spaces(stop, end);
                    add(
                            pos,
                            stop,
                            language == 0 && after < end && text.charAt(after) == ':'
                                    ? Kind.KEY
                                    : Kind.STRING);
                    pos = stop;
                } else if (language != 0
                        && c == '/'
                        && pos + 1 < end
                        && text.charAt(pos + 1) == '*') {
                    int stop = find("*/", pos + 2, end);
                    stop = stop == end ? end : stop + 2;
                    add(pos, stop, Kind.COMMENT);
                    pos = stop;
                } else if (language == 1
                        && c == '/'
                        && pos + 1 < end
                        && text.charAt(pos + 1) == '/') {
                    int stop = Math.min(lineEnd(pos), end);
                    add(pos, stop, Kind.COMMENT);
                    pos = stop;
                } else if ((c >= '0' && c <= '9')
                        || (c == '-' && pos + 1 < end && Character.isDigit(text.charAt(pos + 1)))
                        || (language == 2 && c == '#')) {
                    int stop = pos + 1;
                    while (stop < end
                            && "0123456789abcdefABCDEFxX.eE+-_%".indexOf(text.charAt(stop)) >= 0)
                        stop++;
                    add(pos, stop, Kind.NUMBER);
                    pos = stop;
                } else if (Character.isLetter(c) || c == '_' || c == '$') {
                    int stop = pos + 1;
                    while (stop < end && identifier(text.charAt(stop))) stop++;
                    String word = text.substring(pos, stop);
                    int after = spaces(stop, end);
                    if (word.equals("true") || word.equals("false") || word.equals("null"))
                        add(pos, stop, Kind.LITERAL);
                    else if (language == 1 && KEYWORDS.contains(word)) add(pos, stop, Kind.KEYWORD);
                    else if (language == 2 && after < end && text.charAt(after) == ':')
                        add(pos, stop, Kind.KEY);
                    pos = stop;
                } else {
                    if ("{}[]():,;=<>".indexOf(c) >= 0) add(pos, pos + 1, Kind.PUNCTUATION);
                    pos++;
                }
            }
        }

        void markup(int start, int end) {
            int pos = start;
            while (pos < end && available()) {
                if (text.charAt(pos) != '<') {
                    pos++;
                    continue;
                }
                if (matches(pos, "<!--")) {
                    int stop = find("-->", pos + 4, end);
                    stop = stop == end ? end : stop + 3;
                    add(pos, stop, Kind.COMMENT);
                    pos = stop;
                    continue;
                }
                int open = pos++;
                add(open, pos, Kind.PUNCTUATION);
                boolean closing = pos < end && text.charAt(pos) == '/';
                if (closing) {
                    add(pos, pos + 1, Kind.PUNCTUATION);
                    pos++;
                }
                int name = pos;
                while (pos < end
                        && (identifier(text.charAt(pos))
                                || text.charAt(pos) == ':'
                                || text.charAt(pos) == '!')) pos++;
                if (name == pos) continue;
                String tag = text.substring(name, pos);
                add(name, pos, Kind.TAG);
                while (pos < end && available()) {
                    char c = text.charAt(pos);
                    if (c == '>') {
                        add(pos, pos + 1, Kind.PUNCTUATION);
                        pos++;
                        break;
                    }
                    if (c == '"' || c == '\'') {
                        int stop = quoted(pos, end);
                        add(pos, stop, Kind.STRING);
                        pos = stop;
                    } else if (identifier(c) || c == ':') {
                        int stop = pos + 1;
                        while (stop < end
                                && (identifier(text.charAt(stop)) || text.charAt(stop) == ':'))
                            stop++;
                        add(pos, stop, Kind.ATTRIBUTE);
                        pos = stop;
                    } else {
                        if (c == '=' || c == '/' || c == '?') add(pos, pos + 1, Kind.PUNCTUATION);
                        pos++;
                    }
                }
                if (!closing && (tag.equalsIgnoreCase("script") || tag.equalsIgnoreCase("style"))) {
                    int stop = find("</" + tag, pos, end);
                    code(pos, stop, tag.equalsIgnoreCase("script") ? 1 : 2);
                    pos = stop;
                }
            }
        }
    }
}
