package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class DownloadNamesTest {
    @Test
    public void namesPreferUtf8DispositionAndPreserveLiteralPlus() {
        assertEquals(
                "report é+1.pdf",
                DownloadNames.guess(
                        "https://example.com/fallback",
                        "attachment; filename=old.pdf; filename*=UTF-8''report%20%C3%A9+1.pdf"));
    }

    @Test
    public void quotedSemicolonsAndDecodedUrlNamesWork() {
        assertEquals(
                "report; 1.pdf",
                DownloadNames.guess(
                        "https://example.com/file", "attachment; filename=\"report; 1.pdf\""));
        assertEquals(
                "putty-0.85.tar.gz",
                DownloadNames.guess(
                        "https://the.earth.li/~sgtatham/putty/0.85/putty-0.85.tar.gz?token=ignored",
                        ""));
        assertEquals("é.zip", DownloadNames.guess("https://example.com/%C3%A9.zip", ""));
    }

    @Test
    public void unsafeNamesCannotEscapeStorage() {
        String name =
                DownloadNames.guess(
                        "https://example.com/",
                        "attachment; filename=\"../../file\\evil\u0000.txt\"");
        assertFalse(name.contains("/"));
        assertFalse(name.contains("\\"));
        assertFalse(name.contains("\u0000"));
        assertTrue(DownloadNames.guess("https://example.com/", "").endsWith(".bin"));
        assertTrue(
                DownloadNames.guess("https://example.com/" + "a".repeat(200) + ".pdf", "").length()
                        <= 160);
    }

    @Test
    public void partialByteProbesNeverCountAsCompleteDownloads() {
        assertFalse(
                DownloadController.complete(
                        new Response(
                                206,
                                "Partial Content",
                                List.of(new Header("Content-Range", "bytes 200456-200456/3023114")),
                                new byte[1])));
        assertTrue(
                DownloadController.complete(
                        new Response(
                                206,
                                "Partial Content",
                                List.of(new Header("Content-Range", "bytes 0-9/10")),
                                new byte[10])));
        assertFalse(
                DownloadController.complete(
                        new Response(
                                206,
                                "Partial Content",
                                List.of(new Header("Content-Range", "bytes 0-9/10")),
                                new byte[9])));
    }

    @Test
    public void resourceMatchingUsesOriginPathQueryAndIgnoresDefaultPortsAndFragments() {
        assertTrue(
                DownloadController.sameResource(
                        java.net.URI.create("https://example.com:443/a?x=1#one"),
                        java.net.URI.create("https://example.com/a?x=1#two")));
        assertFalse(
                DownloadController.sameResource(
                        java.net.URI.create("https://example.com/a?x=1"),
                        java.net.URI.create("https://example.com/a?x=2")));
        assertFalse(
                DownloadController.sameResource(
                        java.net.URI.create("https://example.com/a"),
                        java.net.URI.create("http://example.com/a")));
    }
}
