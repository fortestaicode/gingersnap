package io.frankheat.gingersnap;

import java.io.StringReader;
import java.util.*;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;

/** Conservative, source-preserving display formatter. Never repairs or serializes a document. */
final class MarkupPrettyPrinter {
    static final int MAX_INPUT = 1024 * 1024,
            MAX_OUTPUT = 2 * 1024 * 1024,
            MAX_DEPTH = 128,
            MAX_NODES = 32768;
    private static final Set<String> VOID =
            Set.of(
                    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta",
                    "param", "source", "track", "wbr");
    private static final Set<String> BLOCK =
            Set.of(
                    "html",
                    "head",
                    "body",
                    "title",
                    "meta",
                    "link",
                    "base",
                    "main",
                    "section",
                    "article",
                    "nav",
                    "aside",
                    "header",
                    "footer",
                    "div",
                    "p",
                    "ul",
                    "ol",
                    "li",
                    "dl",
                    "dt",
                    "dd",
                    "table",
                    "thead",
                    "tbody",
                    "tfoot",
                    "tr",
                    "th",
                    "td",
                    "caption",
                    "colgroup",
                    "col",
                    "form",
                    "fieldset",
                    "legend",
                    "h1",
                    "h2",
                    "h3",
                    "h4",
                    "h5",
                    "h6",
                    "blockquote",
                    "figure",
                    "figcaption",
                    "details",
                    "summary",
                    "address",
                    "hr",
                    "pre",
                    "script",
                    "style",
                    "noscript",
                    "template");
    private static final Set<String> PRESERVE =
            Set.of("pre", "textarea", "code", "script", "style", "svg", "math");

    private static final class Node {
        final int start, openEnd;
        final String name;
        final List<Node> children = new ArrayList<>();
        int closeStart, end;
        boolean mixed, preserve;

        Node(int start, int openEnd, String name) {
            this.start = start;
            this.openEnd = openEnd;
            this.name = name;
            closeStart = openEnd;
            end = openEnd;
        }
    }

    static String format(String source, boolean html) {
        if (source.length() > MAX_INPUT || source.isBlank()) return source;
        try {
            List<Node> roots = new ArrayList<>();
            ArrayDeque<Node> stack = new ArrayDeque<>();
            int offset = 0, nodes = 0;
            while (offset < source.length()) {
                if (Thread.currentThread().isInterrupted()) return source;
                int start = source.indexOf('<', offset);
                if (start < 0) {
                    text(source.substring(offset), stack);
                    if (stack.isEmpty() && !source.substring(offset).isBlank()) return source;
                    break;
                }
                String preceding = source.substring(offset, start);
                text(preceding, stack);
                if (stack.isEmpty() && !preceding.isBlank()) return source;
                int end;
                String name = "";
                boolean close = false, single = false;
                Node node;
                if (source.startsWith("<!--", start)) {
                    int finish = source.indexOf("-->", start + 4);
                    if (finish < 0) return source;
                    end = finish + 3;
                    single = true;
                } else if (source.startsWith("<![CDATA[", start)) {
                    if (html || stack.isEmpty()) return source;
                    int finish = source.indexOf("]]>", start + 9);
                    if (finish < 0) return source;
                    end = finish + 3;
                    stack.peek().mixed = true;
                    single = true;
                } else if (source.startsWith("<?", start)) {
                    if (html) return source;
                    int finish = source.indexOf("?>", start + 2);
                    if (finish < 0) return source;
                    end = finish + 2;
                    single = true;
                } else if (source.regionMatches(true, start, "<!DOCTYPE", 0, 9)) {
                    // XML DTDs and entity declarations are intentionally never parsed.
                    if (!html || !stack.isEmpty()) return source;
                    int finish = source.indexOf('>', start + 9);
                    if (finish < 0
                            || !source.substring(start, finish + 1)
                                    .matches("(?is)<!DOCTYPE\\s+html\\s*>")) return source;
                    end = finish + 1;
                    single = true;
                } else {
                    end = tagEnd(source, start);
                    if (end < 0) return source;
                    int i = start + 1;
                    close = i < end && source.charAt(i) == '/';
                    if (close) i++;
                    int nameStart = i;
                    while (i < end - 1 && nameChar(source.charAt(i))) i++;
                    if (i == nameStart || !Character.isLetter(source.charAt(nameStart)))
                        return source;
                    name = source.substring(nameStart, i);
                    if (html) name = name.toLowerCase(Locale.ROOT);
                    String remainder = source.substring(i, end - 1);
                    if (close) {
                        if (!remainder.isBlank()
                                || stack.isEmpty()
                                || !stack.peek().name.equals(name)) return source;
                        node = stack.pop();
                        node.closeStart = start;
                        node.end = end;
                        offset = end;
                        continue;
                    }
                    if (html && !attributes(remainder)) return source;
                    single = remainder.stripTrailing().endsWith("/") || html && VOID.contains(name);
                    if (html && single && !VOID.contains(name)) return source;
                }
                if (++nodes > MAX_NODES || stack.size() >= MAX_DEPTH) return source;
                node = new Node(start, end, name);
                if (stack.isEmpty()) roots.add(node);
                else {
                    stack.peek().children.add(node);
                    if (html && !name.isEmpty() && !BLOCK.contains(name)) stack.peek().mixed = true;
                }
                node.preserve =
                        html && PRESERVE.contains(name)
                                || source.substring(start, end)
                                        .matches("(?s).*\\bxml:space\\s*=\\s*(['\"])preserve\\1.*");
                if (!single) {
                    stack.push(node);
                    if (html
                            && (name.equals("script")
                                    || name.equals("style")
                                    || name.equals("textarea")
                                    || name.equals("title"))) {
                        int finish = rawEnd(source, end, name);
                        if (finish < 0) return source;
                        node.preserve = true;
                        offset = finish;
                        continue;
                    }
                }
                offset = end;
            }
            if (!stack.isEmpty() || roots.isEmpty() || !html && !validXml(source)) return source;
            StringBuilder output = new StringBuilder();
            for (Node root : roots) {
                if (output.length() > 0) output.append('\n');
                write(root, source, output, 0);
            }
            return output.length() > MAX_OUTPUT ? source : output.toString();
        } catch (Exception e) {
            return source;
        }
    }

    private static void text(String value, ArrayDeque<Node> stack) {
        if (!stack.isEmpty() && !value.isBlank()) stack.peek().mixed = true;
    }

    private static boolean nameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == ':' || c == '.';
    }

    private static int tagEnd(String source, int start) {
        char quote = 0;
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '>') return i + 1;
            else if (c == '<') return -1;
        }
        return -1;
    }

    private static int rawEnd(String source, int start, String name) {
        for (int i = start; (i = source.indexOf("</", i)) >= 0; i += 2)
            if (source.regionMatches(true, i + 2, name, 0, name.length())) {
                int end = i + 2 + name.length();
                if (end < source.length()
                        && (source.charAt(end) == '>'
                                || Character.isWhitespace(source.charAt(end)))) return i;
            }
        return -1;
    }

    private static boolean attributes(String source) {
        int i = 0;
        while (i < source.length()) {
            if (source.charAt(i) == '/' && source.substring(i + 1).isBlank()) return true;
            if (!Character.isWhitespace(source.charAt(i))) return false;
            while (i < source.length() && Character.isWhitespace(source.charAt(i))) i++;
            if (i == source.length()) return true;
            if (source.charAt(i) == '/' && source.substring(i + 1).isBlank()) return true;
            int start = i;
            while (i < source.length() && nameChar(source.charAt(i))) i++;
            if (i == start) return false;
            int nameEnd = i;
            while (i < source.length() && Character.isWhitespace(source.charAt(i))) i++;
            if (i == source.length()) return true;
            if (source.charAt(i) != '=') {
                i = nameEnd;
                continue;
            }
            i++;
            while (i < source.length() && Character.isWhitespace(source.charAt(i))) i++;
            if (i == source.length()) return false;
            char quote = source.charAt(i);
            if (quote == '\'' || quote == '"') {
                int end = source.indexOf(quote, i + 1);
                if (end < 0) return false;
                i = end + 1;
            } else {
                start = i;
                while (i < source.length() && !Character.isWhitespace(source.charAt(i))) {
                    char c = source.charAt(i++);
                    if (c == '<' || c == '>' || c == '\'' || c == '"' || c == '=' || c == '`')
                        return false;
                }
                if (i == start) return false;
            }
        }
        return true;
    }

    private static boolean validXml(String source) {
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            reader.setEntityResolver(
                    (publicId, systemId) -> {
                        throw new SAXException("External entities are not supported");
                    });
            DefaultHandler handler =
                    new DefaultHandler() {
                        @Override
                        public void error(SAXParseException e) throws SAXException {
                            throw e;
                        }

                        @Override
                        public void fatalError(SAXParseException e) throws SAXException {
                            throw e;
                        }
                    };
            reader.setContentHandler(handler);
            reader.setErrorHandler(handler);
            reader.parse(new InputSource(new StringReader(source)));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void write(Node node, String source, StringBuilder output, int depth) {
        if (output.length() > MAX_OUTPUT || Thread.currentThread().isInterrupted())
            throw new IllegalArgumentException("Formatting limit");
        if (node.children.isEmpty() || node.mixed || node.preserve) {
            output.append(source, node.start, node.end);
            return;
        }
        output.append(source, node.start, node.openEnd);
        for (Node child : node.children) {
            line(output, depth + 1);
            write(child, source, output, depth + 1);
        }
        line(output, depth);
        output.append(source, node.closeStart, node.end);
    }

    private static void line(StringBuilder output, int depth) {
        output.append('\n').append("  ".repeat(depth));
    }
}
