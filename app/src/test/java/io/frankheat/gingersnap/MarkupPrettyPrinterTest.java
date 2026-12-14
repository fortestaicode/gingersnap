package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class MarkupPrettyPrinterTest {
    @Test
    public void xmlFormatsElementStructureWithoutReserializingValues() {
        String source =
                "<?xml version='1.0'?><root xmlns:x='urn:test'><x:item n='1.2300' title='a &amp; b'><value> café </value><empty /></x:item></root>";
        String result = MarkupPrettyPrinter.format(source, false);
        assertTrue(
                result.contains(
                        "\n  <x:item n='1.2300' title='a &amp; b'>\n    <value> café </value>\n    <empty />\n  </x:item>"));
        assertTrue(result.startsWith("<?xml version='1.0'?>\n<root"));
    }

    @Test
    public void xmlMixedTextCdataAndSpacePreserveRemainIntact() {
        for (String source :
                new String[] {
                    "<p>Hello <b>world</b> !</p>",
                    "<root><![CDATA[<a>  x </a>]]><child/></root>",
                    "<root xml:space='preserve'> <a><b/></a> </root>"
                }) assertEquals(source, MarkupPrettyPrinter.format(source, false));
    }

    @Test
    public void malformedXmlAndDtdsAreNeverRepairedOrResolved() {
        for (String source :
                new String[] {
                    "<a><b></a>",
                    "<a/><b/>",
                    "<a n='1' n='2'/>",
                    "<a>&undefined;</a>",
                    "<a><x:b/></a>",
                    "<!DOCTYPE root SYSTEM 'http://127.0.0.1:9/entity'><root/>",
                    "<!DOCTYPE root [<!ENTITY a 'expanded'>]><root>&a;</root>"
                }) assertEquals(source, MarkupPrettyPrinter.format(source, false));
    }

    @Test
    public void htmlFormatsBlocksAndPreservesOriginalSpellingAndAttributes() {
        String source =
                "<!DOCTYPE html><HTML><head><meta charset=utf-8><title>A &amp; B</title></head><body><div class='a  b'><p>Hello</p><p>world</p><hr data-x=x hidden></div></body></HTML>";
        String result = MarkupPrettyPrinter.format(source, true);
        assertTrue(result.startsWith("<!DOCTYPE html>\n<HTML>\n  <head>"));
        assertTrue(result.contains("<meta charset=utf-8>"));
        assertTrue(result.contains("\n      <p>Hello</p>\n      <p>world</p>"));
        assertTrue(result.contains("<hr data-x=x hidden>"));
        assertTrue(result.endsWith("</HTML>"));
    }

    @Test
    public void htmlInlineAndWhitespaceSensitiveContentRemainExact() {
        for (String source :
                new String[] {
                    "<p>Hello <strong>world</strong> !</p>",
                    "<div><span>A</span><span>B</span></div>",
                    "<div><img src=x disabled><img src=y></div>",
                    "<pre> a\n <b> b </b> </pre>",
                    "<textarea> a <div> b </textarea>"
                }) assertEquals(source, MarkupPrettyPrinter.format(source, true));
        String script = "<script>if(a < b){document.write('<div>  x </div>');}</script>",
                style = "<style>p::before { content: '<'; }</style>";
        String result =
                MarkupPrettyPrinter.format(
                        "<html><head>" + script + style + "</head><body><p>OK</p></body></html>",
                        true);
        assertTrue(result.contains(script));
        assertTrue(result.contains(style));
    }

    @Test
    public void incompleteOrAmbiguousHtmlFallsBackInsteadOfInsertingTags() {
        for (String source :
                new String[] {
                    "<html><p>missing closure",
                    "<div><p>x</div>",
                    "<div title='unterminated></div>",
                    "<div attr=></div>",
                    "<div/><p>x</p>",
                    "<div /invalid></div>",
                    "<script>missing close",
                    "plain < text"
                }) assertEquals(source, MarkupPrettyPrinter.format(source, true));
    }

    @Test
    public void limitsFallBackWithoutTruncatingInput() {
        String deep = "<a>".repeat(130) + "x" + "</a>".repeat(130);
        assertEquals(deep, MarkupPrettyPrinter.format(deep, false));
        String large =
                "<html><body>" + "x".repeat(MarkupPrettyPrinter.MAX_INPUT) + "</body></html>";
        assertEquals(large, MarkupPrettyPrinter.format(large, true));
        String expanded = "<a>".repeat(120) + "<e/>".repeat(9000) + "</a>".repeat(120);
        assertEquals(expanded, MarkupPrettyPrinter.format(expanded, false));
        String nodes = "<div>" + "<hr>".repeat(MarkupPrettyPrinter.MAX_NODES) + "</div>";
        assertEquals(nodes, MarkupPrettyPrinter.format(nodes, true));
    }
}
