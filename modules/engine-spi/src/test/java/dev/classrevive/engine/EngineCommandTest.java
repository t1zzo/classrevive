package dev.classrevive.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class EngineCommandTest {
    @TempDir Path dir;

    @Test void heapGrowsWithTheInputButStaysCapped() throws Exception {
        var command = List.of("java", "-Xmx256m", "-XX:MaxMetaspaceSize=128m", "-jar", "engine.jar");
        assertEquals("-Xmx256m", EngineCommand.sizedHeap(file("small.jar", 1024), command).get(1));
        assertEquals("-Xmx256m", EngineCommand.sizedHeap(file("edge.jar", EngineCommand.SMALL_INPUT), command).get(1));
        assertEquals("-Xmx512m", EngineCommand.sizedHeap(file("medium.jar", EngineCommand.SMALL_INPUT + 1), command).get(1));
        assertEquals("-Xmx1024m", EngineCommand.sizedHeap(file("large.jar", EngineCommand.MEDIUM_INPUT + 1), command).get(1));
        assertEquals("-Xmx256m", EngineCommand.sizedHeap(dir.resolve("missing.jar"), command).get(1));
        // Every other argument is kept as is.
        var huge = EngineCommand.sizedHeap(file("huge.jar", 64L << 20), command);
        assertEquals(List.of("java", "-XX:MaxMetaspaceSize=128m", "-jar", "engine.jar"), List.of(huge.get(0), huge.get(2), huge.get(3), huge.get(4)));
        assertTrue(huge.get(1).matches("-Xmx\\d+m"), huge.get(1));
    }

    @Test void aLargeInputGetsMoreThanOneGibibyteWhenTheMachineHasIt() {
        long gib = 1L << 30;
        // 13 MiB, as a 10,000-class Android app: 2 GiB on a 16 GiB machine running 4 workers.
        assertEquals(2048, EngineCommand.heapMiB(13L << 20, 16 * gib, 4));
        assertEquals(3072, EngineCommand.heapMiB(40L << 20, 32 * gib, 4));
        // The machine's memory is shared among the workers that run at once, never below the old 1 GiB.
        assertEquals(1228, EngineCommand.heapMiB(40L << 20, 8 * gib, 4));
        assertEquals(1024, EngineCommand.heapMiB(40L << 20, 4 * gib, 4));
        // Unknown memory: the old cap.
        assertEquals(1024, EngineCommand.heapMiB(40L << 20, 0, 4));
        assertEquals(512, EngineCommand.heapMiB(2L << 20, 16 * gib, 4));
    }

    private Path file(String name, long size) throws Exception {
        Path path = dir.resolve(name);
        try (var channel = java.nio.channels.FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            if (size > 0) channel.write(java.nio.ByteBuffer.wrap(new byte[] {0}), size - 1);
        }
        return path;
    }
}
