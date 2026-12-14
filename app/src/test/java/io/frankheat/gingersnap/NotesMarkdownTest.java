package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class NotesMarkdownTest {
    @Test
    public void rendersHeadingsCodeTablesTasksAndLinks() {
        String html =
                NotesMarkdown.render(
                        "# Findings\n\n- [x] Done\n- [ ] Pending\n\n```json\n{\"a\":1}\n```\n\n| Key | Value |\n| --- | --- |\n| a | b |\n\n[Docs](https://example.com)");
        assertTrue(html.contains("<h1>Findings</h1>"));
        assertTrue(html.contains("checked"));
        assertTrue(html.contains("<table>"));
        assertTrue(html.contains("language-json"));
        assertTrue(html.contains("href=\"https://example.com\""));
    }

    @Test
    public void escapesHtmlSanitizesLinksAndNeverRendersImages() {
        String html =
                NotesMarkdown.render(
                        "<script>alert(1)</script>\n\n![tracking](https://example.com/track)\n\n[x](javascript:alert%281%29)");
        assertFalse(html.contains("<script>"));
        assertFalse(html.contains("<img"));
        assertFalse(html.contains("href=\"javascript:"));
        assertTrue(html.contains("[Image not loaded]"));
        assertTrue(
                NotesMarkdown.page(html, 0, 0xffffff, 0xff0000, 0).contains("default-src 'none'"));
    }

    @Test
    public void previewUsesSelectedBundledFontsAndSizeWithoutNetworkFontSources() {
        String html =
                NotesMarkdown.page(
                        "<p>Text</p>", 0, 0xffffff, 0, 0, 17.5f, "UIfont", "CODEfont", 500);
        assertTrue(html.contains("font-src data:"));
        assertTrue(html.contains("data:font/ttf;base64,UIfont"));
        assertTrue(html.contains("data:font/ttf;base64,CODEfont"));
        assertTrue(html.contains("font:17.5px/1.6 NoteUI"));
        assertTrue(html.contains("font-family:NoteCode,monospace;font-size:1em;font-weight:500"));
        assertFalse(html.contains("https://"));
    }
}
