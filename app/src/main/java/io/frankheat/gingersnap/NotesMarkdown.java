package io.frankheat.gingersnap;

import java.util.List;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

/** Markdown is data: raw HTML is escaped and images never become fetchable resources. */
final class NotesMarkdown {
    private NotesMarkdown() {}

    static String render(String markdown) {
        List<Extension> extensions =
                List.of(TablesExtension.create(), TaskListItemsExtension.create());
        Node document = Parser.builder().extensions(extensions).build().parse(markdown);
        document.accept(
                new AbstractVisitor() {
                    @Override
                    public void visit(Image image) {
                        image.insertBefore(new Text("[Image not loaded]"));
                        image.unlink();
                    }
                });
        return HtmlRenderer.builder()
                .extensions(extensions)
                .escapeHtml(true)
                .sanitizeUrls(true)
                .build()
                .render(document);
    }

    static String page(String content, int background, int foreground, int accent, int muted) {
        return page(content, background, foreground, accent, muted, 16, "", "", 400);
    }

    static String page(
            String content,
            int background,
            int foreground,
            int accent,
            int muted,
            float size,
            String uiFont,
            String codeFont,
            int weight) {
        String fonts =
                uiFont.isEmpty()
                        ? ""
                        : "@font-face{font-family:NoteUI;src:url(data:font/ttf;base64,"
                                + uiFont
                                + ");font-weight:100 900}@font-face{font-family:NoteCode;src:url(data:font/ttf;base64,"
                                + codeFont
                                + ");font-weight:100 900}";
        return "<!doctype html><html><head><title>Note preview</title><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; font-src data:; img-src 'none'; form-action 'none'; base-uri 'none'\"><style>"
                + fonts
                + "body{margin:20px;font:"
                + Float.toString(size)
                + "px/1.6 NoteUI,sans-serif;overflow-wrap:anywhere;background:"
                + hex(background)
                + ";color:"
                + hex(foreground)
                + "}a{color:"
                + hex(accent)
                + "}pre,code{font-family:NoteCode,monospace;font-size:1em;font-weight:"
                + weight
                + "}pre{padding:16px;overflow:auto;border-radius:16px;background:"
                + hex(muted)
                + "}code{white-space:pre-wrap}table{border-collapse:collapse;display:block;overflow:auto}td,th{border:1px solid "
                + hex(accent)
                + ";padding:8px}blockquote{margin-left:0;padding-left:16px;border-left:3px solid "
                + hex(accent)
                + "}input{accent-color:"
                + hex(accent)
                + "}</style></head><body>"
                + content
                + "</body></html>";
    }

    private static String hex(int color) {
        return String.format(java.util.Locale.ROOT, "#%06x", color & 0xffffff);
    }
}
