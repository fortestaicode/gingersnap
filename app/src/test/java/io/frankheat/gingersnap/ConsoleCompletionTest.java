package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class ConsoleCompletionTest {
    @Test
    public void simplePathsCompleteOnlyTheCurrentIdentifier() {
        var q = ConsoleCompletion.query("console.lo", 10);
        assertNotNull(q);
        assertEquals("console.lo", q.path());
        assertEquals("console.log", q.replace("console.lo", "log"));
        q = ConsoleCompletion.query("var x = myObject.nested.", 24);
        assertNotNull(q);
        assertEquals(
                "var x = myObject.nested.method", q.replace("var x = myObject.nested.", "method"));
        q = ConsoleCompletion.query("console.log", 9);
        assertEquals("console.warn", q.replace("console.log", "warn"));
    }

    @Test
    public void functionCallsComputedPropertiesStringsAndCommentsAreNeverEvaluatedForCompletion() {
        for (String text :
                new String[] {
                    "loadData().",
                    "window['value'].",
                    "obj..",
                    "12.",
                    "'console.lo",
                    "`template ${console.lo",
                    "// console.lo",
                    "/* console.lo"
                }) assertNull(text, ConsoleCompletion.query(text, text.length()));
        String text = "/* closed */ console.";
        assertNotNull(ConsoleCompletion.query(text, text.length()));
        text = "// comment\nconsole.";
        assertNotNull(ConsoleCompletion.query(text, text.length()));
    }
}
