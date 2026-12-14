package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import java.util.concurrent.CancellationException;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class MessageMatchesTest {
    @Test
    public void literalCaseInsensitiveMatchesAreNonOverlappingAndNavigateBothWays() {
        var result = MessageMatches.find("Token token TOKEN [a.*] aaa", "tOkEn");
        assertEquals(3, result.count);
        assertEquals(0, result.offset(0));
        assertEquals(12, result.offset(2));
        assertEquals(6, result.offset(1));
        assertEquals(1, MessageMatches.find("[a.*]", "[a.*]").count);
        assertEquals(1, MessageMatches.find("aaa", "aa").count);
        assertEquals(0, MessageMatches.find("body", "").count);
        assertEquals(0, MessageMatches.find("body", "missing").count);
    }

    @Test
    public void boundaryMatchesRemainSingleOccurrencesAndHighlightBothChunks() {
        String text = "x".repeat(4094) + "secret" + "x".repeat(4096);
        var result = MessageMatches.find(text, "secret");
        assertEquals(1, result.count);
        assertEquals(4094, result.offset(0));
        List<Integer> first = new ArrayList<>(), second = new ArrayList<>();
        result.between(0, 4096, first::add);
        result.between(4096, 8192, second::add);
        assertEquals(List.of(4094), first);
        assertEquals(first, second);
        assertEquals(1, MessageMatches.find(MessageMatches.join("Sec", "RET"), "secret").count);
    }

    @Test
    public void sparseIndexCountsMillionsWithoutStoringEveryOffset() {
        var result = MessageMatches.find("ab".repeat(1_000_000), "a");
        assertEquals(1_000_000, result.count);
        assertEquals(1_999_998, result.offset(999_999));
        assertEquals(258, result.offset(129));
        List<Integer> visible = new ArrayList<>();
        result.between(1_999_990, 2_000_000, visible::add);
        assertEquals(List.of(1_999_990, 1_999_992, 1_999_994, 1_999_996, 1_999_998), visible);
    }

    @Test
    public void navigatingSparseResultsDoesNotScanMegabytesOnTheUiThread() {
        String value = "token" + "x".repeat(1_000_000) + "token";
        int[] reads = {0};
        CharSequence source =
                new CharSequence() {
                    public int length() {
                        return value.length();
                    }

                    public char charAt(int index) {
                        reads[0]++;
                        return value.charAt(index);
                    }

                    public CharSequence subSequence(int start, int end) {
                        return value.substring(start, end);
                    }
                };
        var result = MessageMatches.find(source, "token");
        reads[0] = 0;
        assertEquals(value.length() - 5, result.offset(1));
        result.between(20, 4096, offset -> fail("No visible match"));
        assertTrue("Navigation must use the distant checkpoint", reads[0] < 16384);
    }

    @Test
    public void repeatedPrefixesAreLinearAndInterruptedSearchIsDiscarded() {
        assertEquals(0, MessageMatches.find("a".repeat(200_000), "a".repeat(2000) + "b").count);
        Thread.currentThread().interrupt();
        try {
            MessageMatches.find("message".repeat(1000), "none");
            fail("Expected cancellation");
        } catch (CancellationException expected) {
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void unicodePairAtAChunkBoundaryHasCorrectOffsets() {
        String text = "x".repeat(4095) + "😀needle";
        var document = HttpMessageDocument.text(text);
        assertEquals(4097, document.chunkOffset(1));
        assertEquals(0, document.chunkAt(4096));
        assertEquals(1, document.chunkAt(4097));
        var result = MessageMatches.find(document.searchText(), "😀needle");
        assertEquals(4095, result.offset(0));
    }

    @Test
    public void lazyHexSearchUsesTheExactDisplayedCharactersAndOffsets() {
        byte[] bytes = new byte[2051];
        new Random(1).nextBytes(bytes);
        var response = new Response(200, "OK", List.of(), bytes);
        for (var mode : HttpMessageDocument.Mode.values()) {
            var document = HttpMessageDocument.response(response, mode);
            StringBuilder full = new StringBuilder();
            for (int i = 0; i < document.count(); i++) {
                assertEquals(full.length(), document.chunkOffset(i));
                full.append(document.chunk(i));
            }
            CharSequence text = document.searchText();
            assertEquals(full.length(), text.length());
            for (int i = 0; i < text.length(); i++) assertEquals(full.charAt(i), text.charAt(i));
            for (int i = 0; i < document.count(); i++)
                if (!document.chunk(i).isEmpty())
                    assertEquals(i, document.chunkAt(document.chunkOffset(i)));
        }
    }
}
