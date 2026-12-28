package dev.classrevive.mcp;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SourceMethodsTest {
    private static final String SOURCE = """
        class A {
            A(int x) { this.run(x); }
            // void run() { }
            int run(int x) throws java.io.IOException {
                String s = "} run() {";
                if (x > 0) { return run(x - 1); }
                return '}';
            }
            @Override
            public void run() {
                new A(1) { void go() {} };
            }
            abstract void none();
        }
        """;
    @Test void findsDeclarationsNotCallsCommentsOrStrings() {
        assertEquals(List.of(new SourceMethods.Range(4, 8), new SourceMethods.Range(10, 12)), SourceMethods.find(SOURCE, "run"));
        assertEquals(List.of(new SourceMethods.Range(2, 2)), SourceMethods.find(SOURCE, "A"));
        assertEquals(List.of(), SourceMethods.find(SOURCE, "none"));
        assertEquals(SOURCE.length(), SourceMethods.blank(SOURCE).length());
    }
}
