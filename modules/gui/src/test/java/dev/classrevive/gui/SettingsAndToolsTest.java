package dev.classrevive.gui;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SettingsAndToolsTest {
    @TempDir Path directory;

    @Test void settingsRoundTripAndFallBackOnBadValues() throws Exception {
        Path file = directory.resolve("settings.properties");
        var settings = GuiSettings.load(file);
        assertEquals(GuiSettings.ThemeChoice.DARK, settings.theme(), "black and orange by default (Phase G4)");
        assertEquals(List.of("cfr", "vineflower"), settings.engines().stream().map(e -> e.id()).toList());
        settings.theme(GuiSettings.ThemeChoice.DARK);
        settings.language(GuiSettings.Language.ENGLISH);
        settings.fontSize(99);
        settings.profile(GuiSettings.Profile.CUSTOM);
        settings.customEngines("procyon,jadx");
        settings.timeoutSeconds(300);
        settings.stubs(false);
        for (int i = 0; i < 14; i++) settings.remember(directory.resolve("input-" + i + ".jar"));
        settings.remember(directory.resolve("input-3.jar"));
        settings.save();

        var loaded = GuiSettings.load(file);
        assertEquals(GuiSettings.ThemeChoice.DARK, loaded.theme());
        assertEquals(GuiSettings.Language.ENGLISH, loaded.language());
        assertEquals(GuiSettings.MAX_FONT, loaded.fontSize());
        assertEquals(List.of("procyon", "jadx"), loaded.engines().stream().map(e -> e.id()).toList());
        assertEquals(300, loaded.timeoutSeconds());
        assertFalse(loaded.stubs());
        assertEquals(GuiSettings.MAX_RECENT, loaded.recent().size());
        assertEquals(directory.resolve("input-3.jar").toAbsolutePath().normalize(), loaded.recent().getFirst(), "reopened goes first, once");

        Files.writeString(file, "theme=PURPLE\neditor.fontSize=abc\ndecompile.timeoutSeconds=0\ndecompile.customEngines=fernflower\ndecompile.profile=CUSTOM\n");
        var damaged = GuiSettings.load(file);
        assertEquals(GuiSettings.ThemeChoice.DARK, damaged.theme());
        assertEquals(13, damaged.fontSize());
        assertEquals(120, damaged.timeoutSeconds());
        assertEquals(List.of("cfr", "vineflower"), damaged.engines().stream().map(e -> e.id()).toList());
        assertThrows(IllegalArgumentException.class, () -> damaged.timeoutSeconds(0));
        assertThrows(IllegalArgumentException.class, () -> damaged.customEngines("cfr,cfr"));
    }

    @Test void searchFindsLinesInSourcesAndStopsAtTheLimit() throws Exception {
        Path root = Files.createDirectories(directory.resolve("sources/a"));
        Files.writeString(root.resolve("B.java"), "package a;\nclass B {\n  int Value = 1;\n  int value() { return Value; }\n}\n");
        Files.writeString(root.resolve("notes.txt"), "value");
        var hits = SourceSearch.search(directory.resolve("sources"), "value", false, 100, () -> false);
        assertEquals(List.of(3, 4), hits.stream().map(SourceSearch.Hit::line).toList());
        assertEquals("a/B", hits.getFirst().className());
        assertEquals(List.of(4), SourceSearch.search(directory.resolve("sources"), "value()", true, 100, () -> false).stream().map(SourceSearch.Hit::line).toList());
        assertEquals(1, SourceSearch.search(directory.resolve("sources"), "value", false, 1, () -> false).size());
        assertTrue(SourceSearch.search(directory.resolve("sources"), "value", false, 100, () -> true).isEmpty());
        assertTrue(SourceSearch.search(directory.resolve("missing"), "value", false, 100, () -> false).isEmpty());
    }

    @Test void searchKnowsWholeWordsAndExpressions() throws Exception {
        Path root = Files.createDirectories(directory.resolve("sources/a"));
        Files.writeString(root.resolve("B.java"), "class B {\n  int value1 = 1;\n  int value = 22;\n}\n");
        Files.writeString(root.resolve("C.java"), "class C { int other; }\n");
        Path sources = directory.resolve("sources");
        assertEquals(List.of(3), lines(sources, new SourceSearch.Query("VALUE", false, true, false)), "value1 is another word");
        assertEquals(List.of(2, 3), lines(sources, new SourceSearch.Query("value\\d* = \\d+", true, false, true)));
        var hit = SourceSearch.search(sources, new SourceSearch.Query("2+;", true, false, true), 10, () -> false).getFirst();
        assertEquals("22;", hit.text().substring(hit.from(), hit.to()), "the match itself is marked");
        assertThrows(java.util.regex.PatternSyntaxException.class, () -> SourceSearch.search(sources, new SourceSearch.Query("(", true, false, true), 10, () -> false));
        // An expression that would take ages on one line stops when the search does.
        Files.writeString(root.resolve("Long.java"), "a".repeat(5000) + "!\n");
        long end = System.nanoTime() + 300_000_000L;
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> SourceSearch.search(sources, new SourceSearch.Query("(a|aa)+$", true, false, true), 10, () -> System.nanoTime() > end));
    }

    private static List<Integer> lines(Path sources, SourceSearch.Query query) throws IOException {
        return SourceSearch.search(sources, query, 100, () -> false).stream().map(SourceSearch.Hit::line).toList();
    }

    @Test void windowAndSessionSurviveTheFileAndNonsenseDoesNot() throws Exception {
        Path file = directory.resolve("settings.properties");
        var settings = GuiSettings.load(file);
        settings.window(new java.awt.Rectangle(10, 20, 1200, 800));
        settings.explorerWidth(333);
        settings.accent(GuiSettings.Accent.VIOLET);
        settings.codeFont("Some Font");
        settings.session(directory.resolve("app.jar"), List.of("a/B", "a/C"));
        settings.save();
        var loaded = GuiSettings.load(file);
        assertEquals(new java.awt.Rectangle(10, 20, 1200, 800), loaded.window());
        assertEquals(333, loaded.explorerWidth());
        assertEquals(GuiSettings.Accent.VIOLET, loaded.accent());
        assertEquals("Some Font", loaded.codeFont());
        assertEquals(directory.resolve("app.jar"), loaded.sessionPath());
        assertEquals(List.of("a/B", "a/C"), loaded.sessionTabs());
        Files.writeString(file, "window.bounds=1,2,x\nwindow.explorerWidth=-5\ntabs.max=0\ntheme.accent=BEIGE\n");
        var damaged = GuiSettings.load(file);
        var fresh = GuiSettings.defaults(damaged);
        assertNull(damaged.window());
        assertEquals(fresh.explorerWidth(), damaged.explorerWidth());
        assertEquals(fresh.maxTabs(), damaged.maxTabs());
        assertEquals(fresh.accent(), damaged.accent());
    }

    @Test void exportCopiesIntoANewFolderAndZipsWithoutOverwriting() throws Exception {
        Path source = Files.createDirectories(directory.resolve("project/src/main/java/a"));
        Files.writeString(source.resolve("B.java"), "class B {}");
        Files.writeString(directory.resolve("project/README.md"), "readme");
        Path target = directory.resolve("out/project-copy");
        assertEquals(2, Exporter.copyTree(directory.resolve("project"), target));
        assertEquals("class B {}", Files.readString(target.resolve("src/main/java/a/B.java")));
        assertThrows(IOException.class, () -> Exporter.copyTree(directory.resolve("project"), target), "target not empty");
        assertThrows(IOException.class, () -> Exporter.copyTree(directory.resolve("project"), directory.resolve("project/inside")));
        Path zip = directory.resolve("sources.zip");
        assertEquals(2, Exporter.zip(directory.resolve("project"), zip));
        try (var archive = new ZipFile(zip.toFile())) { assertNotNull(archive.getEntry("src/main/java/a/B.java")); }
        assertThrows(FileAlreadyExistsException.class, () -> Exporter.zip(directory.resolve("project"), zip));
    }

    /** Every key the code asks for exists in both languages, both have the same keys, and every pattern formats. */
    @Test void bothLanguagesHaveEveryStringTheCodeUses() throws Exception {
        var english = load("messages.properties");
        var portuguese = load("messages_pt_BR.properties");
        assertEquals(english.keySet(), portuguese.keySet(), "same keys in both languages");
        var used = new TreeSet<String>();
        var literal = Pattern.compile("Text\\.t\\(\"([A-Za-z0-9_.@]+)\"\\s*[,)]");
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var matcher = literal.matcher(Files.readString(file));
                while (matcher.find()) used.add(matcher.group(1));
            }
        }
        for (String confidence : List.of("HIGH", "MEDIUM", "LOW")) used.add("confidence." + confidence);
        var families = Map.of("outcome.", Arrays.stream(dev.classrevive.workbench.ResultIndex.Outcome.values()).map(Enum::name).toList(), "level.", List.of("EXACT", "CLOSE", "PER_FILE", "PARTIAL", "UNVERIFIED", "EXACT.meaning", "CLOSE.meaning",
                "PER_FILE.meaning", "PARTIAL.meaning", "UNVERIFIED.meaning"),
            "kind.", List.of("C", "I", "E", "R", "@"), "compilation.", List.of("COMPILED", "COMPILE_FAILED", "UNSUPPORTED_RELEASE", "WORKER_FAILED"),
            "engine.", Arrays.stream(dev.classrevive.engine.EngineResult.Status.values()).map(Enum::name).toList(),
            "stage.", Arrays.stream(dev.classrevive.pipeline.JobListener.Stage.values()).map(Enum::name).toList(),
            "theme.", Arrays.stream(GuiSettings.ThemeChoice.values()).map(Enum::name).toList(),
            "accent.", Arrays.stream(GuiSettings.Accent.values()).map(Enum::name).toList(),
            "language.", Arrays.stream(GuiSettings.Language.values()).map(Enum::name).toList(),
            "profile.", Arrays.stream(GuiSettings.Profile.values()).map(Enum::name).toList());
        for (var value : GuiSettings.TextSize.values()) used.add("textSize." + value.name());
        for (var value : GuiSettings.Density.values()) used.add("density." + value.name());
        for (var value : GuiSettings.Packages.values()) used.add("packages." + value.name());
        for (String page : SettingsDialog.PAGES) used.add("settings.page." + page);
        families.forEach((prefix, names) -> names.forEach(name -> used.add(prefix + name)));
        for (String key : used) assertTrue(english.containsKey(key), "missing key " + key);
        for (var bundle : List.of(english, portuguese))
            for (String key : bundle.stringPropertyNames())
                assertDoesNotThrow(() -> new java.text.MessageFormat(bundle.getProperty(key)).format(new Object[] {1, 2, 3, 4}), key);
        assertTrue(new java.text.MessageFormat(english.getProperty("level.PER_FILE.meaning")).format(new Object[0]).contains("class's"));
    }

    private static Properties load(String name) throws IOException {
        var properties = new Properties();
        try (var in = SettingsAndToolsTest.class.getResourceAsStream("/dev/classrevive/gui/" + name);
             var reader = new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)) { properties.load(reader); }
        return properties;
    }
}
