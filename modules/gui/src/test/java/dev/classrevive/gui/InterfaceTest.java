package dev.classrevive.gui;

import java.awt.GraphicsEnvironment;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** Preview tabs, the last session, the quick-open box and the settings pages, in the real window. Skipped without a display. */
class InterfaceTest {
    @TempDir Path directory;
    private GuiSettings settings;

    @BeforeEach void settings() {
        assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
        System.setProperty("classrevive.home", directory.resolve("home").toString());
        Text.use(GuiSettings.Language.ENGLISH);
        settings = GuiSettings.load();
    }

    @AfterEach void restore() { System.clearProperty("classrevive.home"); }

    @Test void aSingleClickPreviewsInOneTabAndTheSessionComesBack() throws Exception {
        Path jar = Fixtures.jar(directory);
        var window = open(jar);
        try {
            preview(window, "demo/Main");
            preview(window, "demo/shapes/Shape");
            assertEquals(List.of("demo/shapes/Shape"), tabs(window), "a second preview takes the place of the first");
            keep(window, "demo/shapes/Shape");
            preview(window, "demo/shapes/Color");
            preview(window, "demo/shapes/Circle");
            assertEquals(List.of("demo/shapes/Shape", "demo/shapes/Circle"), tabs(window), "a kept tab stays");
            keep(window, "demo/Main");
            SwingUtilities.invokeAndWait(window::rememberSession);
            assertEquals(jar.toAbsolutePath().normalize(), settings.sessionPath());
            assertEquals(List.of("demo/shapes/Shape", "demo/Main"), settings.sessionTabs(), "previews are not part of the session");
        } finally { SwingUtilities.invokeAndWait(window::dispose); }

        var again = onEdt(() -> new MainWindow(settings));
        try {
            SwingUtilities.invokeAndWait(again::reopenSession);
            waitFor(() -> onEdt(() -> again.workspace() != null && tabs(again).size() == 2));
            assertEquals(List.of("demo/shapes/Shape", "demo/Main"), tabs(again));
        } finally { SwingUtilities.invokeAndWait(again::dispose); }
    }

    @Test void quickOpenFindsClassesCommandsAndMembers() throws Exception {
        var window = open(Fixtures.jar(directory));
        try {
            var workspace = window.workspace();
            var commands = onEdt(window::commands);
            assertTrue(commands.size() > 15, commands.toString());
            assertEquals(commands.size(), commands.stream().map(QuickOpen.Command::name).distinct().count(), "every command once");
            var members = List.of(new QuickOpen.Member("area", "()D", "area()"), new QuickOpen.Member("radius", "D", "radius"));
            var contents = new QuickOpen.Contents(workspace, commands, List.of(directory.resolve("other.jar")), List.of(), members);

            var circles = QuickOpen.find(contents, QuickOpen.Mode.EVERYTHING, "circle");
            assertEquals("demo/shapes/Circle", ((QuickOpen.ClassEntry) circles.getFirst()).item().name());
            assertInstanceOf(QuickOpen.Command.class, QuickOpen.find(contents, QuickOpen.Mode.EVERYTHING, "settings").getFirst());
            assertTrue(QuickOpen.find(contents, QuickOpen.Mode.EVERYTHING, "other").stream().anyMatch(entry -> entry instanceof QuickOpen.Recent));
            assertTrue(QuickOpen.find(contents, QuickOpen.Mode.EVERYTHING, ">").stream().allMatch(entry -> entry instanceof QuickOpen.Command));
            assertEquals(List.of(members.get(1)), QuickOpen.find(contents, QuickOpen.Mode.EVERYTHING, "@rad"));
            assertEquals(members, QuickOpen.find(contents, QuickOpen.Mode.MEMBERS, ""));
            assertTrue(QuickOpen.find(contents, QuickOpen.Mode.CLASSES, "settings").isEmpty(), "Ctrl+N lists classes only");
            assertTrue(QuickOpen.find(new QuickOpen.Contents(null, commands, List.of(), List.of(), List.of()), QuickOpen.Mode.EVERYTHING, "circle").isEmpty(), "nothing open yet");

            assertTrue(QuickOpen.matches("Abrir código…", "codigo"));
            assertFalse(QuickOpen.matches("Export project…", "xp"), "two letters start a word");
        } finally { SwingUtilities.invokeAndWait(window::dispose); }
    }

    @Test void settingsPagesKeepEveryChoiceAndDefaultsWaitForSave() throws Exception {
        settings.theme(GuiSettings.ThemeChoice.CONTRAST);
        settings.accent(GuiSettings.Accent.TEAL);
        settings.packages(GuiSettings.Packages.TREE);
        settings.wordWrap(true);
        settings.previewTabs(false);
        settings.deobfuscate(false);
        settings.maxTabs(40);
        settings.save();
        String before = Files.readString(directory.resolve("home/settings.properties")).replaceAll("(?m)^#.*\\R", "");
        SwingUtilities.invokeAndWait(() -> {
            Theme.install(GuiSettings.ThemeChoice.DARK);
            var dialog = new SettingsDialog(null, settings);
            for (String page : SettingsDialog.PAGES) dialog.show(page);
            dialog.save();
        });
        settings.save();
        assertEquals(before, Files.readString(directory.resolve("home/settings.properties")).replaceAll("(?m)^#.*\\R", ""), "saving without a change changes nothing");
    }

    @Test void everyLookInstallsAndTextStaysReadable() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (var theme : GuiSettings.ThemeChoice.values()) for (var accent : GuiSettings.Accent.values()) {
                if (theme == GuiSettings.ThemeChoice.SYSTEM) continue;
                var palette = Theme.palette(theme, accent);
                String at = theme + " " + accent;
                assertTrue(contrast(palette.text(), palette.editor()) >= 7, at + " text");
                assertTrue(contrast(palette.secondary(), palette.base()) >= 4.5, at + " secondary text");
                assertTrue(contrast(palette.muted(), palette.base()) >= 4.5, at + " quiet text " + contrast(palette.muted(), palette.base()));
                assertTrue(contrast(palette.accentText(), palette.base()) >= 4.5, at + " accent text " + contrast(palette.accentText(), palette.base()));
            }
            var large = new Theme.Look(GuiSettings.ThemeChoice.DIM, GuiSettings.Accent.BLUE, GuiSettings.TextSize.LARGER, GuiSettings.Density.COMPACT, "");
            Theme.install(large);
            assertFalse(Theme.apply(large), "the same look is not installed twice");
            assertTrue(Theme.row(28) > 0);
            Theme.install(GuiSettings.ThemeChoice.DARK);
        });
    }

    /** WCAG contrast ratio. */
    private static double contrast(java.awt.Color a, java.awt.Color b) {
        double x = light(a), y = light(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }
    private static double light(java.awt.Color color) {
        double sum = 0;
        double[] weights = {0.2126, 0.7152, 0.0722};
        int[] parts = {color.getRed(), color.getGreen(), color.getBlue()};
        for (int i = 0; i < 3; i++) { double v = parts[i] / 255.0; sum += weights[i] * (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4)); }
        return sum;
    }

    private MainWindow open(Path input) throws Exception {
        var window = onEdt(() -> { Theme.install(GuiSettings.ThemeChoice.DARK); return new MainWindow(settings); });
        SwingUtilities.invokeAndWait(() -> window.openPath(input));
        waitFor(() -> onEdt(() -> window.workspace() != null));
        return window;
    }

    private static void preview(MainWindow window, String name) throws Exception { SwingUtilities.invokeAndWait(() -> window.openClass(window.workspace().classItem(name).orElseThrow(), false)); }
    private static void keep(MainWindow window, String name) throws Exception { SwingUtilities.invokeAndWait(() -> window.openClass(window.workspace().classItem(name).orElseThrow(), true)); }

    private static List<String> tabs(MainWindow window) throws Exception {
        return onEdt(() -> Arrays.stream(window.tabs().getComponents()).filter(tab -> tab instanceof CodeTab).map(tab -> ((CodeTab) tab).classItem().name()).toList());
    }

    private static <T> T onEdt(Callable<T> call) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return call.call();
        var result = new CompletableFuture<T>();
        SwingUtilities.invokeAndWait(() -> { try { result.complete(call.call()); } catch (Exception e) { result.completeExceptionally(e); } });
        return result.get();
    }

    private interface Check { boolean ok() throws Exception; }
    private static void waitFor(Check check) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline) { if (check.ok()) return; Thread.sleep(50); }
        fail("condition not reached in time");
    }
}
