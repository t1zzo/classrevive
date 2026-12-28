package dev.classrevive.mcp;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WireTest {
    @Test void readsWhatAClientMaySend() {
        assertEquals(Map.of("a", List.of(1L, 2.5, -30.0, true, false), "b", "x\n\"\u00e9/"), Wire.read(" {\"a\" : [1, 2.5, -3e1, true, false], \"b\":\"x\\n\\\"\\u00e9\\/\"} "));
        assertNull(Wire.read("null"));
        for (String bad : List.of("", "{", "[1,]", "{\"a\":1,}", "{a:1}", "\"x", "1 2", "\"\\u12\"", "\"\\q\"", "nul", "-", "[".repeat(100))) assertThrows(IllegalArgumentException.class, () -> Wire.read(bad), bad);
    }
    @Test void writesOneLineThatReadsBack() {
        var value = new LinkedHashMap<String,Object>(); value.put("z", "a\r\nb\u2028\u0001\ud800"); value.put("a", Arrays.asList(1, null, 2.5, "\ud83d\ude00"));
        String text = Wire.write(value);
        assertEquals(1, text.lines().count()); assertTrue(text.startsWith("{\"z\""), text); assertTrue(text.contains("\\ud800") && text.contains("\ud83d\ude00"), text);
        assertEquals(value.get("z"), ((Map<?,?>) Wire.read(text)).get("z"));
    }
}
