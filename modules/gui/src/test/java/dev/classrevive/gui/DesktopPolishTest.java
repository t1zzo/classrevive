package dev.classrevive.gui;

import dev.classrevive.engine.EngineResult;
import dev.classrevive.pipeline.JobListener;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Phase G8, headless: the logic behind the redesigned screens and the fixes found while redesigning them. */
class DesktopPolishTest {
    @BeforeAll static void english() { Text.use(GuiSettings.Language.ENGLISH); }

    /** The bug: after a decompile, opening another input kept the last run's stage times next to "No decompile yet". */
    @Test void openingAnotherInputClearsTheLastRunsStageTimes() {
        var activity = new ActivityPanel(Ui.action("Cancel", null, null, () -> { }));
        activity.start("a.jar", List.of("cfr"));
        activity.stage(JobListener.Stage.INTAKE);
        activity.stage(JobListener.Stage.ENGINES);
        activity.engineFinished(new EngineResult("cfr", "0.152", EngineResult.Status.OUTPUT_PRODUCED, 0, 3, 120, null));
        activity.finish("Done", true);
        assertFalse(activity.stageTime(JobListener.Stage.INTAKE).isEmpty(), "a finished stage shows its time");
        activity.reset(null);
        for (var stage : JobListener.Stage.values()) assertEquals("", activity.stageTime(stage), stage + " keeps no time after a reset");
        assertEquals(Text.t("activity.idle"), activity.headlineText());
        activity.reset("b-20261114");
        assertEquals(Text.t("activity.opened", "b-20261114"), activity.headlineText(), "a result opened from disk says so");
    }

    @Test void shortcutsUseTheCommandKeyOnMac() {
        assertEquals("meta O", Ui.platform("ctrl O", true));
        assertEquals("meta shift F", Ui.platform("ctrl shift F", true));
        assertEquals("ctrl alt H", Ui.platform("ctrl alt H", true), "Cmd+Option shortcuts clash with the system");
        assertEquals("ctrl O", Ui.platform("ctrl O", false));
        assertEquals("alt LEFT", Ui.platform("alt LEFT", true));
        assertEquals("F5", Ui.platform("F5", true));
    }

    /** Rows are painted as pieces of text: what they say, in order, and hidden characters of the input made visible. */
    @Test void paintedRowsKeepTheirTextAndShowHiddenCharacters() {
        var list = new javax.swing.JList<String>();
        var row = new Cell(true).row(list, false, null).marked("JsonReader", "read", null).quiet("com.example").right("Ctrl+N");
        assertEquals("JsonReader  com.example  Ctrl+N", row.plainText());
        assertEquals(row.plainText(), row.getAccessibleContext().getAccessibleName());
        assertEquals("a < b", new Cell(true).row(list, false, null).marked("a < b", 2, 3, null, null).plainText(), "text, never markup");
        assertEquals("x\\u202ey", new Cell(true).row(list, false, null).marked("x\u202ey", 0, 1, null, null).plainText(), "a direction override is shown, not obeyed");
        var metrics = list.getFontMetrics(new java.awt.Font(java.awt.Font.DIALOG, java.awt.Font.PLAIN, 12));
        String cut = Cell.fit("a rather long class name", metrics, metrics.stringWidth("a rather"));
        assertTrue(cut.endsWith("…") && metrics.stringWidth(cut) <= metrics.stringWidth("a rather"), cut);
    }

    @Test void largeTextsAreCountedOnlyAsFarAsNeeded() {
        assertEquals(1, CodeTab.lines(""));
        assertEquals(3, CodeTab.lines("a\nb\nc"));
        assertEquals(CodeTab.LARGE_LINES + 1, CodeTab.lines("\n".repeat(CodeTab.LARGE_LINES * 3)), "stops just past the limit");
    }

    @Test void engineAndSelectionNamesReadAsPeopleWriteThem() {
        assertEquals("CFR", CodeTab.engineName("cfr"));
        assertEquals("JADX", CodeTab.engineName("jadx"));
        assertEquals("Vineflower", CodeTab.engineName("vineflower"));
        assertEquals("Procyon", CodeTab.engineName("procyon"));
        assertEquals("Mix (6)", OverviewPanel.selectedName("hybrid-6"));
        assertEquals("Methods combined (1)", OverviewPanel.selectedName("recompose-1"));
        assertEquals("CFR", OverviewPanel.selectedName("cfr"));
        assertEquals("—", OverviewPanel.selectedName(null));
    }

    @Test void recentPathsKeepBothEnds() {
        assertEquals("C:\\a\\b", WelcomePanel.shorten("C:\\a\\b", 20));
        String shortened = WelcomePanel.shorten("C:\\Users\\someone\\very\\long\\folder\\name\\here", 20);
        assertEquals(20, shortened.length());
        assertTrue(shortened.startsWith("C:\\Users") && shortened.endsWith("here") && shortened.contains("…"));
    }

    /** Phase G9: recent files are reached with Tab and opened with Enter, and say what they open. */
    @Test void recentFilesWorkFromTheKeyboard(@org.junit.jupiter.api.io.TempDir Path directory) throws Exception {
        var settings = GuiSettings.load(directory.resolve("settings.properties"));
        Path jar = java.nio.file.Files.writeString(directory.resolve("app.jar"), "x");
        settings.remember(jar);
        var opened = new java.util.ArrayList<Path>();
        var action = Ui.action("Open", null, null, () -> { });
        var welcome = new WelcomePanel(settings, action, action, opened::add, () -> { });
        var rows = welcome.recentRows();
        assertEquals(1, rows.size());
        var row = rows.getFirst();
        assertTrue(row.isFocusable());
        assertTrue(row.getAccessibleContext().getAccessibleName().contains("app.jar"), row.getAccessibleContext().getAccessibleName());
        // Without a focused window Swing hands key events to the focus owner, so the row's own key listeners are called directly.
        var enter = new java.awt.event.KeyEvent(row, java.awt.event.KeyEvent.KEY_PRESSED, 0, 0, java.awt.event.KeyEvent.VK_ENTER, '\n');
        for (var listener : row.getKeyListeners()) listener.keyPressed(enter);
        assertEquals(List.of(jar.toAbsolutePath().normalize()), opened);
    }

    /** Phase G9: a clickable card is a push button named after its text; the split button is named after its action. */
    @Test void paintedButtonsSpeakAsButtons() {
        var card = new Ui.Card(null).clickable(() -> { });
        card.add(new javax.swing.JLabel("Open a Java program"));
        card.add(Ui.text("Only the bytes are read.", true));
        assertEquals(javax.accessibility.AccessibleRole.PUSH_BUTTON, card.getAccessibleContext().getAccessibleRole());
        assertEquals("Open a Java program. Only the bytes are read.", card.getAccessibleContext().getAccessibleName());
        var plain = new Ui.Card(null);
        assertNotEquals(javax.accessibility.AccessibleRole.PUSH_BUTTON, plain.getAccessibleContext().getAccessibleRole());
        var split = new Ui.SplitButton(Ui.action("Decompile", null, null, () -> { }), new javax.swing.JPopupMenu());
        assertEquals("Decompile", split.getAccessibleContext().getAccessibleName());
        assertEquals(javax.accessibility.AccessibleRole.PUSH_BUTTON, split.getAccessibleContext().getAccessibleRole());
    }

    /** Phase G9: the member chooser's filter matches the member or its class, ignoring case, keeping the order. */
    @Test void memberChooserFiltersByMemberOrClass() {
        var add = new dev.classrevive.bytecode.ReferenceIndex.Ref("shop/Shop", "add", "(I)V");
        var other = new dev.classrevive.bytecode.ReferenceIndex.Ref("shop/Other", "add", "(I)V");
        var stock = new dev.classrevive.bytecode.ReferenceIndex.Ref("shop/Shop", "stock", "I");
        var all = List.of(add, other, stock);
        assertEquals(all, MemberChooser.matching(all, "  ", name -> name));
        assertEquals(List.of(other), MemberChooser.matching(all, "OTHER", name -> name));
        assertEquals(List.of(stock), MemberChooser.matching(all, "stock", name -> name));
        assertEquals(List.of(add, other), MemberChooser.matching(all, "add(", name -> name));
    }

    @Test void clearingTheRecentListKeepsTheOtherSettings(@org.junit.jupiter.api.io.TempDir Path directory) throws Exception {
        var settings = GuiSettings.load(directory.resolve("settings.properties"));
        settings.fontSize(17);
        settings.remember(directory.resolve("a.jar"));
        settings.remember(directory.resolve("b.jar"));
        settings.clearRecent();
        settings.save();
        var again = GuiSettings.load(directory.resolve("settings.properties"));
        assertTrue(again.recent().isEmpty());
        assertEquals(17, again.fontSize());
    }
}
