package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonReader;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StringsExtensionTest {
    private final BlockRegistry registry = new BlockRegistry();

    StringsExtensionTest() {
        new StringsExtension(registry);
    }

    private Object report(String opcode, Map<String, Object> arguments) {
        StringBuilder json = new StringBuilder("{\"inputs\":{");
        boolean first = true;
        for (String name : arguments.keySet()) {
            if (!first) json.append(',');
            json.append('"').append(name).append("\":[1,\"value\"]");
            first = false;
        }
        var block = new JsonReader().parse(json.append("}}").toString());
        var context = new BlockRegistry.Context(null, null, block, name -> arguments.get(name));
        return registry.reporter(opcode).apply(context);
    }

    @Test
    void registersEveryProfileReporter() {
        assertEquals(30, registry.opcodes().size());
        assertTrue(registry.opcodes().contains("strmani_splitlength"));
        assertTrue(registry.opcodes().contains("strmani_deleteSpace"));
    }

    @Test
    void reversesUtf16CodeUnitsAndUsesOneBasedPositions() {
        assertEquals("\uDE00\uD83D", report("strmani_reversal", Map.of("STR", "\uD83D\uDE00")));
        assertEquals(2, report("strmani_indexOf", Map.of("STR", "banana", "STR2", "ana", "NUM", 2)));
        assertEquals(4, report("strmani_lastIndexOf", Map.of("STR", "banana", "STR2", "ana", "NUM", 6)));
        assertEquals("", report("strmani_charAt", Map.of("STR", "abc", "NUM", 0)));
        assertEquals("a", report("strmani_charAt", Map.of("STR", "abc", "NUM", 0.5)));
        assertEquals(1, report("strmani_indexOf", Map.of("STR", "abc", "STR2", "a", "NUM", -3)));
        assertEquals(3, report("strmani_lastIndexOf", Map.of("STR", "abc", "STR2", "c", "NUM", "NaN")));
        assertTrue((Boolean) report("strmani_includesNum", Map.of("STR", "abc", "STR2", "a", "NUM", -2)));
    }

    @Test
    void slicesUseJavaScriptNegativeIndexRules() {
        assertEquals("bc", report("strmani_slicetwo", Map.of("STR", "abcd", "NUM1", 2, "NUM2", -1)));
        assertEquals("bcd", report("strmani_sliceone", Map.of("STR", "abcd", "NUM", -2)));
        assertEquals("abcd", report("strmani_sliceone", Map.of("STR", "abcd", "NUM", 0.5)));
        assertEquals("bc", report("strmani_substr", Map.of("STR", "abcd", "NUM1", 2, "NUM2", 2)));
    }

    @Test
    void replacementExpandsJavaScriptTokensAndHandlesEmptySearch() {
        assertEquals("<a>bc", report("strmani_replace", Map.of("STR", "abc", "STR2", "a", "STR3", "<$&>")));
        assertEquals("XaXbX", report("strmani_replaceAll", Map.of("STR", "ab", "STR2", "", "STR3", "X")));
        assertEquals("Xab", report("strmani_replace", Map.of("STR", "ab", "STR2", "", "STR3", "X")));
    }

    @Test
    void jsonSplitAndWhitespaceTrimMatchProfileBehavior() {
        assertEquals("[\"a\",\"b\"]", report("strmani_split", Map.of("STR", "a,b", "STR2", ",")));
        assertEquals(3, report("strmani_splitlength", Map.of("STR", "a,,b", "STR2", ",")));
        assertEquals("one\ntwo", report("strmani_deleteSpace", Map.of("STR", "  one  \n two  ")));
        assertEquals("[]", report("strmani_split", Map.of("STR", "", "STR2", "")));
        assertEquals("[\"😀\",\"x\"]", report("strmani_split", Map.of("STR", "😀,x", "STR2", ",")));
    }

    @Test
    void emptyContainsAndUnknownModeResults() {
        assertTrue((Boolean) report("strmani_includes", Map.of("STR", "abc", "STR2", "")));
        assertFalse((Boolean) report("strmani_startsWith", Map.of("STR", "abc", "STR2", "abcd")));
        assertTrue(report("strmani_typeWith", Map.of("STR", "abc", "STR2", "a", "TYPE", "start")) instanceof Boolean);
        assertEquals(null, report("strmani_typeWith", Map.of("STR", "abc", "STR2", "a", "TYPE", "middle")));
    }
}
