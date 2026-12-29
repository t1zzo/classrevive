package dev.classrevive.gui;

import com.formdev.flatlaf.FlatClientProperties;
import dev.classrevive.workbench.ResultIndex;
import java.awt.*;
import java.awt.event.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import javax.swing.*;

/**
 * Search in the selected sources of the current result, as you type; results open the class at the line. Each hit shows its
 * class, its line and the code with the match marked.
 */
final class SearchPanel extends JPanel {
    static final int LIMIT = 2000;

    private final JTextField field = new JTextField(34);
    private final JToggleButton matchCase = option("Aa", "search.matchCase"), wholeWord = option("W", "search.wholeWord"), regex = option(".*", "search.regex");
    private final JLabel status = Ui.muted("");
    private final DefaultListModel<SourceSearch.Hit> model = new DefaultListModel<>();
    private final JList<SourceSearch.Hit> results = new JList<>(model);
    private final BiConsumer<String,Integer> open;
    private final Timer typing = new Timer(250, e -> search());
    private Workspace workspace;
    private AtomicBoolean cancelled = new AtomicBoolean();

    /** {@code open} receives the input's class name and the 1-based line. */
    SearchPanel(BiConsumer<String,Integer> open) {
        super(new BorderLayout());
        this.open = open;
        var top = new JPanel(new FlowLayout(FlowLayout.LEFT, Ui.GAP, 6));
        top.setBorder(Ui.padding(2, 8, 2, 8));
        field.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, Text.t("search.placeholder"));
        field.putClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_ICON, Icons.of(Icons.Glyph.SEARCH, 14));
        field.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        field.getAccessibleContext().setAccessibleName(Text.t("search.placeholder"));
        var options = new JToolBar();
        options.setFloatable(false);
        options.setOpaque(false);
        options.setBorder(null);
        for (var button : List.of(matchCase, wholeWord, regex)) { options.add(button); button.addActionListener(e -> search()); }
        field.putClientProperty(FlatClientProperties.TEXT_FIELD_TRAILING_COMPONENT, options);
        top.add(field); top.add(status);
        add(top, BorderLayout.NORTH);
        results.setCellRenderer(new Renderer());
        results.setPrototypeCellValue(new SourceSearch.Hit("Example", java.nio.file.Path.of("Example.java"), 1, "x".repeat(120), 0, 1));
        var scroll = new JScrollPane(results);
        scroll.setBorder(Ui.topLine());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);
        typing.setRepeats(false);
        field.addActionListener(e -> search());
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { typing.restart(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { typing.restart(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { typing.restart(); }
        });
        field.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent event) {
                if (event.getKeyCode() != KeyEvent.VK_DOWN || model.isEmpty()) return;
                if (results.isSelectionEmpty()) results.setSelectedIndex(0);
                results.requestFocusInWindow();
            }
        });
        results.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) { if (event.getClickCount() == 2) openSelected(); }
        });
        results.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "open");
        results.getActionMap().put("open", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { openSelected(); } });
        applyLook();
        attach(null);
    }

    private static JToggleButton option(String text, String key) {
        var button = new JToggleButton(text);
        button.setToolTipText(Text.t(key));
        button.getAccessibleContext().setAccessibleName(Text.t(key));
        button.setFocusable(false);
        return button;
    }

    void applyLook() { results.setFixedCellHeight(Theme.row(26)); }

    void attach(Workspace workspace) {
        this.workspace = workspace;
        cancelled.set(true);
        model.clear();
        boolean ready = workspace != null && workspace.decompiled();
        for (var part : List.of(field, matchCase, wholeWord, regex)) part.setEnabled(ready);
        field.putClientProperty(FlatClientProperties.OUTLINE, null);
        status.setText(ready ? "" : Text.t("search.needsResult"));
    }

    void focus(String text) {
        if (text != null && !text.isBlank() && !text.contains("\n")) field.setText(text);
        field.requestFocusInWindow();
        field.selectAll();
    }

    private void search() {
        typing.stop();
        if (workspace == null || !workspace.decompiled()) return;
        cancelled.set(true);
        field.putClientProperty(FlatClientProperties.OUTLINE, null);
        if (field.getText().isEmpty()) { model.clear(); status.setText(""); return; }
        SourceSearch.Query query;
        try { query = new SourceSearch.Query(field.getText(), matchCase.isSelected(), wholeWord.isSelected(), regex.isSelected()); }
        catch (java.util.regex.PatternSyntaxException invalid) {
            field.putClientProperty(FlatClientProperties.OUTLINE, FlatClientProperties.OUTLINE_ERROR);
            status.setText(Text.t("search.badRegex", invalid.getDescription()));
            return;
        }
        var flag = new AtomicBoolean();
        cancelled = flag;
        var root = workspace.result().output().resolve(ResultIndex.SELECTION).resolve("sources");
        status.setText(Text.t("search.running"));
        new SwingWorker<List<SourceSearch.Hit>,Void>() {
            @Override protected List<SourceSearch.Hit> doInBackground() throws Exception { return SourceSearch.search(root, query, LIMIT, flag::get); }
            @Override protected void done() {
                if (flag.get()) return;
                try {
                    var hits = get();
                    model.clear();
                    model.addAll(hits);
                    status.setText(hits.isEmpty() ? Text.t("search.none") : hits.size() >= LIMIT ? Text.t("search.limit", LIMIT) : Text.t("search.count", hits.size()));
                } catch (Exception failure) {
                    status.setText(Text.t("search.failed", String.valueOf(failure.getMessage())));
                }
            }
        }.execute();
    }

    /** For tests and the screenshot tour: searches {@code text} as if typed and run. */
    void searchFor(String text) { field.setText(text); search(); }
    List<SourceSearch.Hit> hits() { return java.util.Collections.list(model.elements()); }

    private void openSelected() {
        var hit = results.getSelectedValue();
        if (hit != null && workspace != null) open.accept(workspace.originalOf(hit.className()), hit.line());
    }

    private static final class Renderer implements ListCellRenderer<SourceSearch.Hit> {
        private final Cell cell = new Cell(true);
        @Override public Component getListCellRendererComponent(JList<? extends SourceSearch.Hit> list, SourceSearch.Hit hit, int index, boolean selected, boolean focus) {
            var code = Theme.codeFont(list.getFont().getSize());
            cell.row(list, selected, Icons.kind('C', ExplorerPanel.kindColor('C'), null))
                .strong(Ui.visible(hit.className().substring(hit.className().lastIndexOf('/') + 1))).add(" " + hit.line() + "   ", Theme.muted(), null)
                .marked(hit.text().replace('\t', ' '), hit.from(), hit.to(), code, code.deriveFont(Font.BOLD));
            cell.setToolTipText(Ui.visible(hit.className().replace('/', '.')) + ":" + hit.line());
            return cell;
        }
    }
}
