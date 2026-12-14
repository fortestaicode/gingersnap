package io.frankheat.gingersnap;

import java.util.*;

/** Small, lexical JSON typing assistance. It never reformats an existing document. */
final class JsonEditorInput {
    record Edit(int start, int end, String text, int caret) {}

    private record Context(int body, boolean string, boolean escaped, List<Integer> opens) {}

    static Edit type(CharSequence text, int start, int end, String input) {
        return type(text, start, end, input, 0);
    }

    static Edit type(CharSequence text, int start, int end, String input, int spaces) {
        if (spaces != 0 && spaces != 2 && spaces != 4)
            throw new IllegalArgumentException("Unsupported indentation");
        if (start != end || start < 0 || end > text.length() || input.length() != 1) return null;
        char typed = input.charAt(0);
        if ("\n{}[]\":".indexOf(typed) < 0) return null;
        Context context = context(text, start);
        if (context == null) return null;
        if (typed == '"') {
            if (context.escaped) return null;
            if (context.string) {
                if (start < text.length() && text.charAt(start) == '"')
                    return new Edit(start, start, "", start + 1);
                return null;
            }
            if (!valuePosition(text, start, context.body)) return null;
            return new Edit(start, start, "\"\"", start + 1);
        }
        if (context.string) return null;
        String indent = indent(text, start),
                unit = spaces == 0 ? unit(text, context.body) : " ".repeat(spaces),
                newline = newline(text, context.body);
        if (typed == '\n') {
            int before = previous(text, start, Math.max(context.body, lineStart(text, start))),
                    after = next(text, start);
            char left = before >= context.body ? text.charAt(before) : 0,
                    right = after < text.length() ? text.charAt(after) : 0;
            boolean opening = left == '{' || left == '[';
            String inner =
                    opening
                            ? indent + unit
                            : indent.isEmpty() && !context.opens.isEmpty()
                                    ? unit.repeat(context.opens.size())
                                    : indent;
            if (opening && right == close(left))
                return new Edit(
                        start,
                        after,
                        newline + inner + newline + indent,
                        start + newline.length() + inner.length());
            String insertion = newline + inner;
            return new Edit(start, start, insertion, start + insertion.length());
        }
        if (typed == '{' || typed == '[') {
            if (!valuePosition(text, start, context.body)) return null;
            // If an unmatched closer is already present, reuse it when Enter expands the pair.
            int after = next(text, start);
            if (after < text.length()
                    && text.charAt(after) == close(typed)
                    && context.opens.isEmpty()) return null;
            String inner = indent + unit;
            String insertion = "" + typed + newline + inner + newline + indent + close(typed);
            return new Edit(start, start, insertion, start + 1 + newline.length() + inner.length());
        }
        if (typed == '}' || typed == ']') {
            int after = next(text, start);
            int opening =
                    context.opens.isEmpty() ? -1 : context.opens.get(context.opens.size() - 1);
            if (opening < 0 || close(text.charAt(opening)) != typed) return null;
            int line = lineStart(text, start);
            boolean blank = whitespace(text, line, start);
            String outer = indent(text, opening);
            if (after < text.length() && text.charAt(after) == typed) {
                if (blank)
                    return new Edit(line, after + 1, outer + typed, line + outer.length() + 1);
                return new Edit(start, after + 1, String.valueOf(typed), start + 1);
            }
            if (blank) return new Edit(line, start, outer + typed, line + outer.length() + 1);
        }
        if (typed == ':'
                && start > context.body
                && text.charAt(start - 1) == '"'
                && (start >= text.length() || text.charAt(start) != ':')) {
            String insertion =
                    start < text.length() && Character.isWhitespace(text.charAt(start))
                            ? ":"
                            : ": ";
            return new Edit(start, start, insertion, start + insertion.length());
        }
        return null;
    }

    static Edit backspace(CharSequence text, int caret, int end) {
        if (caret != end || caret <= 0 || caret >= text.length()) return null;
        Context context = context(text, caret);
        if (context == null) return null;
        char before = text.charAt(caret - 1), after = text.charAt(caret);
        if (before == '"' && after == '"' && context.string && !context.escaped
                || !context.string
                        && (before == '{' && after == '}' || before == '[' && after == ']'))
            return new Edit(caret - 1, caret + 1, "", caret - 1);
        return null;
    }

    private static Context context(CharSequence text, int caret) {
        int body = body(text);
        if (body < 0 || caret < body || caret - body > RequestDraft.EDIT_LIMIT) return null;
        boolean string = false, escaped = false;
        List<Integer> opens = new ArrayList<>();
        for (int i = body; i < caret; i++) {
            char c = text.charAt(i);
            if (string) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') string = false;
            } else if (c == '"') string = true;
            else if (c == '{' || c == '[') {
                if (opens.size() >= 256) return null;
                opens.add(i);
            } else if (c == '}' || c == ']') {
                if (opens.isEmpty() || close(text.charAt(opens.remove(opens.size() - 1))) != c)
                    return null;
            }
        }
        return new Context(body, string, escaped, opens);
    }

    private static int body(CharSequence text) {
        int at = 0;
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        if (at < text.length() && (text.charAt(at) == '{' || text.charAt(at) == '[')) return at;
        int start = 0;
        boolean json = false, typed = false;
        // Only inspect HTTP headers; arbitrary text fields must not acquire JSON behavior.
        if (!(starts(text, 0, "HTTP/") || httpRequest(text))) return -1;
        while (start < text.length()) {
            int end = start;
            while (end < text.length() && text.charAt(end) != '\n') end++;
            int last = end;
            if (last > start && text.charAt(last - 1) == '\r') last--;
            if (last == start) {
                int body = Math.min(text.length(), end + 1);
                if (json) return body;
                if (typed) return -1;
                int first = next(text, body);
                return first < text.length()
                                && (text.charAt(first) == '{' || text.charAt(first) == '[')
                        ? body
                        : -1;
            }
            String line = text.subSequence(start, last).toString();
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Type")) {
                typed = true;
                String type =
                        line.substring(colon + 1).split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                json =
                        type.equals("application/json")
                                || type.equals("text/json")
                                || type.endsWith("+json");
            }
            if (end == text.length()) break;
            start = end + 1;
        }
        return -1;
    }

    private static boolean httpRequest(CharSequence text) {
        int end = 0;
        while (end < text.length() && text.charAt(end) != '\n') end++;
        String first = text.subSequence(0, end).toString();
        return first.contains(" HTTP/1.") || first.contains(" HTTP/2");
    }

    private static boolean starts(CharSequence text, int at, String prefix) {
        if (text.length() - at < prefix.length()) return false;
        for (int i = 0; i < prefix.length(); i++)
            if (text.charAt(at + i) != prefix.charAt(i)) return false;
        return true;
    }

    private static char close(char open) {
        return open == '{' ? '}' : ']';
    }

    private static int next(CharSequence text, int at) {
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        return at;
    }

    private static int previous(CharSequence text, int at, int floor) {
        while (--at >= floor && Character.isWhitespace(text.charAt(at))) {}
        return at;
    }

    private static int lineStart(CharSequence text, int at) {
        while (at > 0 && text.charAt(at - 1) != '\n') at--;
        return at;
    }

    private static String indent(CharSequence text, int at) {
        int start = lineStart(text, at), end = start;
        while (end < at && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) end++;
        return text.subSequence(start, end).toString();
    }

    private static boolean whitespace(CharSequence text, int start, int end) {
        for (int i = start; i < end; i++) if (!Character.isWhitespace(text.charAt(i))) return false;
        return true;
    }

    private static boolean valuePosition(CharSequence text, int at, int body) {
        int before = previous(text, at, body);
        if (before < body) return true;
        return "{[:,".indexOf(text.charAt(before)) >= 0;
    }

    private static String unit(CharSequence text, int body) {
        int limit = Math.min(text.length(), body + 8192);
        for (int i = body; i < limit; i++)
            if (text.charAt(i) == '\n') {
                int start = i + 1, end = start;
                while (end < limit && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) end++;
                if (end > start
                        && end < limit
                        && text.charAt(end) != '\n'
                        && text.charAt(end) != '\r') {
                    String indent = text.subSequence(start, end).toString();
                    if (indent.indexOf('\t') >= 0) return "\t";
                    if (indent.length() <= 8) return indent;
                }
            }
        return "  ";
    }

    private static String newline(CharSequence text, int body) {
        for (int i = body; i < text.length(); i++)
            if (text.charAt(i) == '\n') return i > 0 && text.charAt(i - 1) == '\r' ? "\r\n" : "\n";
        for (int i = 0; i < body; i++)
            if (text.charAt(i) == '\n') return i > 0 && text.charAt(i - 1) == '\r' ? "\r\n" : "\n";
        return "\n";
    }
}
