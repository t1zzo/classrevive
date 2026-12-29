package dev.classrevive.gui;

import com.formdev.flatlaf.FlatClientProperties;
import dev.classrevive.workbench.ResultIndex;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.*;

/**
 * One box to get anywhere: type part of a class name, a command or a recent file and press Enter. {@code >} shows commands
 * only and {@code @} the members of the class in front. Ctrl+N opens it on classes alone and Ctrl+F12 on members.
 */
final class QuickOpen extends JDialog {
    static final int LIMIT = 300, MIXED = 60, COMMANDS = 6, FIRST = 8;

    enum Mode { EVERYTHING, CLASSES, MEMBERS }

    /** One line of the list. */
    sealed interface Entry permits ClassEntry, Command, Member, Recent {}
    record ClassEntry(Workspace.ClassItem item) implements Entry {}
    /** {@code shortcut} is written for this platform, or empty. */
    record Command(String name, String shortcut, Icon icon, Runnable run) implements Entry {}
    /** A field or method; {@code key} is its name and descriptor. */
    record Member(String name, String descriptor, String label) implements Entry {
        boolean method() { return descriptor.startsWith("("); }
    }
    record Recent(Path path) implements Entry {}

    /** What can be found: {@code workspace} may be null, {@code visited} are the last classes read, newest first. */
    record Contents(Workspace workspace, List<Command> commands, List<Path> recent, List<Workspace.ClassItem> visited, List<Member> members) {}

    private final Contents contents;
    private final Mode mode;
    private final JTextField field = new JTextField(40);
    private final DefaultListModel<Entry> model = new DefaultListModel<>();
    private final JList<Entry> list = new JList<>(model);
    private final JLabel count = Ui.faint("");

    QuickOpen(Window owner, Mode mode, Contents contents, Consumer<Entry> open) {
        super(owner, Text.t("quick.title"), ModalityType.MODELESS);
        this.contents = contents;
        this.mode = mode;
        setUndecorated(true);
        String prompt = Text.t(mode == Mode.CLASSES ? "goto.placeholder" : mode == Mode.MEMBERS ? "quick.members" : contents.workspace() == null ? "quick.commands" : "quick.placeholder");
        field.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, prompt);
        field.getAccessibleContext().setAccessibleName(prompt);
        field.putClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_ICON, Icons.of(Icons.Glyph.SEARCH, 16, Theme.secondary()));
        field.putClientProperty(FlatClientProperties.STYLE, "font: +2; margin: 8,8,8,8; borderWidth: 0; focusWidth: 0; innerFocusWidth: 0; background: $PopupMenu.background");
        list.setCellRenderer(new Renderer());
        list.setFixedCellHeight(Theme.row(30));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFocusable(false);
        list.setBackground(UIManager.getColor("PopupMenu.background"));
        var panel = new JPanel(new BorderLayout());
        panel.setBackground(UIManager.getColor("PopupMenu.background"));
        panel.setBorder(BorderFactory.createLineBorder(Theme.lineStrong()));
        panel.add(field, BorderLayout.NORTH);
        var scroll = new JScrollPane(list, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createCompoundBorder(Ui.topLine(), Ui.padding(4, 0, 4, 0)));
        scroll.setPreferredSize(new Dimension(660, Theme.row(30) * 12 + 9));
        panel.add(scroll, BorderLayout.CENTER);
        var footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createCompoundBorder(Ui.topLine(), Ui.padding(6, 12, 7, 12)));
        footer.add(Ui.faint(Text.t(mode == Mode.EVERYTHING ? "quick.hint" : "goto.hint")), BorderLayout.WEST);
        footer.add(count, BorderLayout.EAST);
        panel.add(footer, BorderLayout.SOUTH);
        setContentPane(panel);

        Runnable choose = () -> { var entry = list.getSelectedValue(); if (entry != null) { dispose(); open.accept(entry); } };
        field.addActionListener(e -> choose.run());
        field.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent event) {
                int page = Math.max(1, list.getLastVisibleIndex() - list.getFirstVisibleIndex());
                int step = switch (event.getKeyCode()) {
                    case KeyEvent.VK_DOWN -> 1; case KeyEvent.VK_UP -> -1; case KeyEvent.VK_PAGE_DOWN -> page; case KeyEvent.VK_PAGE_UP -> -page; default -> 0;
                };
                if (step == 0 || model.isEmpty()) return;
                int next = Math.max(0, Math.min(model.getSize() - 1, list.getSelectedIndex() + step));
                list.setSelectedIndex(next);
                list.ensureIndexIsVisible(next);
                event.consume();
            }
        });
        var mouse = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent event) { int at = list.locationToIndex(event.getPoint()); if (at >= 0) list.setSelectedIndex(at); }
            @Override public void mouseClicked(MouseEvent event) { if (SwingUtilities.isLeftMouseButton(event)) choose.run(); }
        };
        list.addMouseListener(mouse);
        list.addMouseMotionListener(mouse);
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        // A click anywhere else closes it, like a menu.
        addWindowFocusListener(new WindowAdapter() { @Override public void windowLostFocus(WindowEvent event) { dispose(); } });
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { update(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { update(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { update(); }
        });
        update();
        pack();
        setLocationRelativeTo(owner);
        if (owner != null) setLocation(getX(), owner.getY() + Math.min(110, Math.max(40, owner.getHeight() / 8)));
    }

    /** Types {@code text} as the user would. */
    void type(String text) { field.setText(text); }
    List<Entry> entries() { return Collections.list(model.elements()); }

    private void update() {
        var found = find(contents, mode, field.getText().strip());
        model.clear();
        model.addAll(found);
        if (!found.isEmpty()) { list.setSelectedIndex(0); list.ensureIndexIsVisible(0); }
        long classes = found.stream().filter(entry -> entry instanceof ClassEntry).count();
        count.setText(found.isEmpty() ? Text.t("quick.none") : mode == Mode.CLASSES ? classes >= LIMIT ? Text.t("goto.first", LIMIT) : Text.t("goto.count", classes) : "");
    }

    /** The text to mark in the rows: the query without its prefix. */
    private static String needle(String query) { return query.startsWith(">") || query.startsWith("@") ? query.substring(1).strip() : query; }

    static List<Entry> find(Contents contents, Mode mode, String query) {
        String needle = needle(query);
        var found = new ArrayList<Entry>();
        if (mode == Mode.MEMBERS || mode == Mode.EVERYTHING && query.startsWith("@")) {
            for (var member : contents.members()) if (matches(member.label(), needle)) found.add(member);
            return found;
        }
        var classes = contents.workspace() == null ? List.<Workspace.Key>of() : contents.workspace().keys();
        if (mode == Mode.CLASSES) {
            rank(classes, needle, LIMIT).forEach(item -> found.add(new ClassEntry(item)));
            return found;
        }
        if (query.startsWith(">")) { contents.commands().stream().filter(command -> matches(command.name(), needle)).forEach(found::add); return found; }
        if (query.isEmpty()) {
            contents.visited().stream().limit(8).forEach(item -> found.add(new ClassEntry(item)));
            contents.recent().stream().limit(contents.workspace() == null ? 8 : 4).forEach(path -> found.add(new Recent(path)));
            found.addAll(contents.commands());
            return found;
        }
        // The classes whose name starts with the text, then what the text says to do, then the other classes.
        var ranked = rank(classes, needle, MIXED);
        String start = needle.toLowerCase(Locale.ROOT);
        int first = 0;
        while (first < Math.min(FIRST, ranked.size()) && ranked.get(first).simpleName().toLowerCase(Locale.ROOT).startsWith(start)) first++;
        ranked.subList(0, first).forEach(item -> found.add(new ClassEntry(item)));
        contents.commands().stream().filter(command -> matches(command.name(), needle)).limit(COMMANDS).forEach(found::add);
        ranked.subList(first, ranked.size()).forEach(item -> found.add(new ClassEntry(item)));
        contents.recent().stream().filter(path -> matches(String.valueOf(path.getFileName()), needle)).limit(4).forEach(path -> found.add(new Recent(path)));
        return found;
    }

    /** Every word of {@code query} is in {@code name}, ignoring case and accents; one or two letters must start a word. */
    static boolean matches(String name, String query) {
        if (query.isEmpty()) return true;
        String text = " " + plain(name).replaceAll("[^\\p{L}\\p{N}$<_]+", " ");
        for (String word : plain(query).split("\\s+")) if (!word.isEmpty() && !text.contains(word.length() < 3 ? " " + word : word)) return false;
        return true;
    }

    /** Lower case without accents, so "codigo" finds "código". */
    private static String plain(String text) {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    /** See {@link #rank(List, String, int)}. */
    static List<Workspace.ClassItem> rank(List<Workspace.ClassItem> classes, String query) { return rank(Workspace.keys(classes), query, LIMIT); }

    /**
     * Simple-name prefix, then capitals ("JR" for JsonReader), then simple-name substring, then qualified-name substring;
     * nested and anonymous classes last; each group alphabetically, which is the order the keys come in.
     */
    static List<Workspace.ClassItem> rank(List<Workspace.Key> keys, String query, int limit) {
        String needle = query.toLowerCase(Locale.ROOT);
        boolean capitals = query.length() > 1 && query.chars().allMatch(Character::isUpperCase);
        var groups = new ArrayList<List<Workspace.ClassItem>>();
        for (int i = 0; i < 8; i++) groups.add(new ArrayList<>());
        for (var key : keys) {
            int score;
            if (needle.isEmpty()) score = 3;
            else if (key.simple().startsWith(needle)) score = 0;
            else if (capitals && capitals(key.item().simpleName()).startsWith(query)) score = 1;
            else if (key.simple().contains(needle)) score = 2;
            else if (key.full().contains(needle)) score = 3;
            else continue;
            var group = groups.get(key.nested() ? score + 4 : score);
            if (group.size() < limit) group.add(key.item());
        }
        return groups.stream().flatMap(List::stream).limit(limit).toList();
    }

    private static String capitals(String name) {
        var out = new StringBuilder();
        for (int i = 0; i < name.length(); i++) if (Character.isUpperCase(name.charAt(i))) out.append(name.charAt(i));
        return out.toString();
    }

    private final class Renderer implements ListCellRenderer<Entry> {
        private final Cell cell = new Cell(true);
        @Override public Component getListCellRendererComponent(JList<? extends Entry> view, Entry entry, int index, boolean selected, boolean focus) {
            String needle = needle(field.getText().strip());
            var strong = Cell.bold(view.getFont());
            switch (entry) {
                case ClassEntry(var item) -> {
                    char kind = ExplorerPanel.kind(item);
                    var level = contents.workspace() == null ? null : contents.workspace().evidence(item.name()).map(ResultIndex.ClassEntry::level).orElse(null);
                    cell.row(view, selected, Icons.kind(kind, ExplorerPanel.kindColor(kind), level == null ? null : Theme.level(level)))
                        .marked(Ui.visible(item.simpleName()), needle, strong).quiet(Ui.visible(item.packageName()));
                }
                case Command command -> cell.row(view, selected, command.icon() != null ? command.icon() : Icons.of(Icons.Glyph.KEYBOARD, 16, Theme.secondary()))
                    .text(command.name()).right(command.shortcut());
                case Member member -> cell.row(view, selected, member.method() ? Icons.kind('m', new Color(0xB07C3C), null) : Icons.kind('f', new Color(0x3C8CA0), null))
                    .marked(member.label(), needle, null);
                case Recent(var path) -> cell.row(view, selected, Icons.of(Icons.Glyph.RESOURCE, 16, Theme.secondary()))
                    .text(Ui.visible(String.valueOf(path.getFileName()))).quiet(path.getParent() == null ? "" : Ui.visible(path.getParent().toString())).right(Text.t("quick.recent"));
            }
            return cell;
        }
    }
}
