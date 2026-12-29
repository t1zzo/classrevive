package dev.classrevive.gui;

import dev.classrevive.workbench.ResultIndex;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.concurrent.*;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** The real window, driven through its actions: open, open a class, decompile, overview. Skipped without a display. */
class MainWindowSmokeTest {
    @TempDir Path directory;

    @Test void opensDecompilesAndShowsTheResult() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
        System.setProperty("classrevive.home", directory.resolve("home").toString());
        try {
            var settings = GuiSettings.load();
            settings.profile(GuiSettings.Profile.CUSTOM);
            settings.customEngines("cfr");
            settings.engineCache(false);
            Text.use(GuiSettings.Language.ENGLISH);
            Path jar = Fixtures.jar(directory);
            var window = onEdt(() -> { Theme.install(GuiSettings.ThemeChoice.LIGHT); return new MainWindow(settings); });
            try {
                // Phase G9: every toolbar button has a name a screen reader can say, icon-only ones included.
                var unnamed = onEdt(() -> unnamedButtons(window.toolbarForTest()));
                assertTrue(unnamed.isEmpty(), "toolbar buttons without an accessible name: " + unnamed);
                SwingUtilities.invokeAndWait(() -> window.openPath(jar));
                waitFor(() -> onEdt(() -> window.workspace() != null));
                assertFalse(onEdt(() -> window.decompile.isEnabled() && window.searchCode.isEnabled()), "search needs a result");
                SwingUtilities.invokeAndWait(() -> window.openClass(window.workspace().classItem("demo/Main").orElseThrow()));
                assertEquals(1, (int) onEdt(() -> window.tabs().getTabCount()));
                // Phase G8: before a decompile the class shows bytecode under a strip that says so and offers to decompile.
                var bytecodeTab = onEdt(() -> (CodeTab) window.tabs().getComponentAt(0));
                waitFor(() -> onEdt(() -> bytecodeTab.stripShown() && !bytecodeTab.content().equals(Text.t("code.loading"))));

                SwingUtilities.invokeAndWait(() -> window.decompile.actionPerformed(null));
                assertTrue(onEdt(window::running));
                waitFor(() -> onEdt(() -> !window.running()));
                assertTrue(onEdt(() -> window.workspace().decompiled()), "decompile finished with a result");
                assertTrue(onEdt(() -> window.tabs().getComponentAt(0) instanceof OverviewPanel), "overview first");
                assertEquals(ResultIndex.Level.EXACT, window.workspace().evidence("demo/Main").orElseThrow().level());
                assertTrue(onEdt(() -> window.searchCode.isEnabled() && window.exportProject.isEnabled()));
                // The class tab switched from bytecode to the selected source.
                var tab = onEdt(() -> (CodeTab) window.tabs().getComponentAt(1));
                waitFor(() -> onEdt(() -> tab.content().contains("public class Main")));
                assertFalse(onEdt(tab::stripShown), "the bytecode strip goes away once there is source");
                // Phase G8: the overview's verdict and the explorer's level filter read the same evidence.
                var verdict = OverviewPanel.verdict(window.workspace().result());
                assertEquals(ResultInsights.Severity.INFO, verdict.severity(), verdict.headline());
                assertEquals(0, verdict.attention());
                var exact = ExplorerPanel.build(window.workspace(), "", java.util.EnumSet.of(ResultIndex.Level.EXACT));
                assertTrue(java.util.Collections.list(exact.depthFirstEnumeration()).stream()
                    .anyMatch(node -> ((javax.swing.tree.DefaultMutableTreeNode) node).getUserObject() instanceof ExplorerPanel.ClassNode cls && cls.item().name().equals("demo/Main")));
                var attention = ExplorerPanel.build(window.workspace(), "", ExplorerPanel.ATTENTION);
                assertEquals(1, attention.getChildCount(), "only the (empty) classes group, no resources while a level is chosen");
                assertEquals(0, ((javax.swing.tree.DefaultMutableTreeNode) attention.getChildAt(0)).getChildCount());
                assertTrue(settings.recent().stream().anyMatch(path -> path.equals(window.workspace().result().output())));

                // Phase G4: evidence icons on the measured methods of the selected source.
                waitFor(() -> onEdt(() -> tab.evidenceIcons() >= 2));
                // Ctrl+click on "Shape" (a class of the input) opens it; back and forward return.
                SwingUtilities.invokeAndWait(() -> window.tabs().setSelectedComponent(tab));
                int offset = onEdt(() -> tab.content().indexOf("Shape shape") + 1);
                SwingUtilities.invokeAndWait(() -> tab.linkAt(offset).execute());
                assertEquals("demo/shapes/Shape", onEdt(() -> ((CodeTab) window.tabs().getSelectedComponent()).classItem().name()));
                assertNull(onEdt(() -> tab.linkAt(tab.content().indexOf("String") + 1)), "JDK classes are not links");
                SwingUtilities.invokeAndWait(() -> window.back.actionPerformed(null));
                assertEquals("demo/Main", onEdt(() -> ((CodeTab) window.tabs().getSelectedComponent()).classItem().name()));
                assertTrue(onEdt(() -> window.forward.isEnabled()));
                SwingUtilities.invokeAndWait(() -> window.forward.actionPerformed(null));
                assertEquals("demo/shapes/Shape", onEdt(() -> ((CodeTab) window.tabs().getSelectedComponent()).classItem().name()));
                // Opening a class at a line (search results, javac errors) puts the caret on that line.
                SwingUtilities.invokeAndWait(() -> window.openClass(window.workspace().classItem("demo/shapes/Circle").orElseThrow(), 4));
                var circle = onEdt(() -> (CodeTab) window.tabs().getSelectedComponent());
                waitFor(() -> onEdt(() -> circle.content().contains("class Circle") && circle.caretText().startsWith("Ln 4,")));
                // Going to a member puts the caret where it is written, in the source and in the bytecode.
                SwingUtilities.invokeAndWait(() -> circle.goToMember("radius", "D"));
                assertTrue(onEdt(circle::caretLine).endsWith("double radius;"), onEdt(circle::caretLine));
                SwingUtilities.invokeAndWait(() -> circle.goToMember("area", "()D"));
                assertTrue(onEdt(circle::caretLine).contains("double area()"), onEdt(circle::caretLine));
                SwingUtilities.invokeAndWait(() -> { circle.select(CodeTab.BYTECODE); circle.goToMember("area", "()D"); });
                waitFor(() -> onEdt(() -> circle.ready() && circle.caretLine().contains("area()D")));
                // Every command the quick-open box lists is there, among them the ones that hide panels.
                var focus = onEdt(window::commands).stream().filter(command -> command.name().equals(Text.t("view.focus"))).findFirst().orElseThrow();
                SwingUtilities.invokeAndWait(focus.run());
                assertFalse(onEdt(() -> window.explorer().isVisible()), "only the code");
                SwingUtilities.invokeAndWait(focus.run());
                assertTrue(onEdt(() -> window.explorer().isVisible()));
                SwingUtilities.invokeAndWait(() -> window.openClass(window.workspace().classItem("demo/shapes/Shape").orElseThrow()));
                // Compare engines opens a side-by-side tab for the current class.
                SwingUtilities.invokeAndWait(() -> window.compare.actionPerformed(null));
                assertTrue(onEdt(() -> window.tabs().getSelectedComponent() instanceof CompareTab));
            } finally {
                SwingUtilities.invokeAndWait(window::dispose);
            }
        } finally {
            System.clearProperty("classrevive.home");
        }
    }

    /** Buttons (and the split button) under {@code root} whose accessible name is empty. */
    private static java.util.List<String> unnamedButtons(java.awt.Component root) {
        var found = new java.util.ArrayList<String>();
        if (root instanceof javax.swing.AbstractButton || root instanceof Ui.SplitButton) {
            String name = root.getAccessibleContext().getAccessibleName();
            if (name == null || name.isBlank()) found.add(root.toString());
        }
        if (root instanceof java.awt.Container container) for (var child : container.getComponents()) found.addAll(unnamedButtons(child));
        return found;
    }

    private static <T> T onEdt(Callable<T> call) throws Exception {
        var result = new CompletableFuture<T>();
        SwingUtilities.invokeAndWait(() -> { try { result.complete(call.call()); } catch (Exception e) { result.completeExceptionally(e); } });
        return result.get();
    }

    private interface Check { boolean ok() throws Exception; }

    private static void waitFor(Check check) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (System.nanoTime() < deadline) { if (check.ok()) return; Thread.sleep(100); }
        fail("condition not reached in time");
    }
}
