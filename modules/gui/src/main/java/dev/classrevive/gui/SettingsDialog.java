package dev.classrevive.gui;

import com.formdev.flatlaf.FlatClientProperties;
import dev.classrevive.workbench.RequestLimits;
import java.awt.*;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.*;

/**
 * The settings, one page per subject: appearance, editor, tabs and explorer, decompiling, start and folders. Everything
 * applies when saved, except the language, which waits for the next start.
 */
final class SettingsDialog extends JDialog {
    static final List<String> PAGES = List.of("appearance", "editor", "explorer", "decompile", "start");

    private final GuiSettings settings;
    private final List<Consumer<GuiSettings>> readers = new ArrayList<>(), writers = new ArrayList<>();
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = new JPanel(cards);
    private final JList<String> list = new JList<>(PAGES.toArray(String[]::new));
    private final JTextField folder = new JTextField(30);
    private GuiSettings.Accent accent;
    private boolean saved;

    SettingsDialog(Window owner, GuiSettings settings) {
        super(owner, Text.t("settings.title"), ModalityType.APPLICATION_MODAL);
        this.settings = settings;
        accent = settings.accent();
        var glyphs = Map.of("appearance", Icons.Glyph.SUN, "editor", Icons.Glyph.CODE, "explorer", Icons.Glyph.LIST, "decompile", Icons.Glyph.PLAY, "start", Icons.Glyph.FOLDER);
        list.setCellRenderer(new ListCellRenderer<>() {
            private final Cell cell = new Cell(true);
            @Override public Component getListCellRendererComponent(JList<? extends String> view, String page, int index, boolean selected, boolean focus) {
                return cell.row(view, selected, Icons.of(glyphs.get(page), 16, selected ? null : Theme.secondary())).text(Text.t("settings.page." + page));
            }
        });
        list.setFixedCellHeight(Theme.row(34));
        list.setFixedCellWidth(190);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setBorder(BorderFactory.createCompoundBorder(Ui.line(0, 0, 0, 1), Ui.padding(12, 4, 12, 4)));
        list.getAccessibleContext().setAccessibleName(Text.t("settings.title"));
        list.addListSelectionListener(e -> cards.show(pages, list.getSelectedValue()));

        pages.add(page(this::appearance), "appearance");
        pages.add(page(this::editor), "editor");
        pages.add(page(this::explorer), "explorer");
        pages.add(page(this::decompiling), "decompile");
        pages.add(page(this::start), "start");
        list.setSelectedIndex(0);
        read(settings);

        var buttons = new JPanel(new BorderLayout());
        buttons.setBorder(BorderFactory.createCompoundBorder(Ui.topLine(), Ui.padding(12, 14, 14, 22)));
        buttons.add(Ui.link(Text.t("settings.reset"), () -> { var fresh = GuiSettings.defaults(settings); accent = fresh.accent(); read(fresh); }), BorderLayout.WEST);
        var right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        var cancel = new JButton(Text.t("dialog.cancel"));
        var ok = Ui.primary(Ui.action(Text.t("dialog.save"), null, null, this::save));
        right.add(cancel); right.add(ok);
        cancel.addActionListener(e -> dispose());
        buttons.add(right, BorderLayout.EAST);
        var root = new JPanel(new BorderLayout());
        root.add(list, BorderLayout.WEST);
        root.add(pages, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        setContentPane(root);
        getRootPane().setDefaultButton(ok);
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
    }

    /** True when the user saved; the settings object then holds the new values. */
    static boolean edit(Window owner, GuiSettings settings) {
        var dialog = new SettingsDialog(owner, settings);
        dialog.setVisible(true);
        return dialog.saved;
    }

    /** Turns to a page, by its name in {@link #PAGES}. */
    void show(String page) { list.setSelectedValue(page, true); }

    private void read(GuiSettings from) { readers.forEach(reader -> reader.accept(from)); }

    /** For tests: what Save does. */
    void save() {
        Path workspace;
        try { workspace = Path.of(folder.getText().strip()); } catch (RuntimeException invalid) { workspace = null; }
        if (folder.getText().isBlank() || workspace == null || !workspace.isAbsolute()) {
            show("start");
            Ui.error(this, Text.t("settings.title"), Text.t("settings.badFolder"), null);
            return;
        }
        writers.forEach(writer -> writer.accept(settings));
        settings.workspaceDirectory(workspace);
        saved = true;
        dispose();
    }

    // ----- the pages -----------------------------------------------------------------------------------------------

    private void appearance(Form form) {
        var themes = new JPanel(new GridLayout(1, 0, 8, 0));
        var themeGroup = new ButtonGroup();
        var themeButtons = new EnumMap<GuiSettings.ThemeChoice,JToggleButton>(GuiSettings.ThemeChoice.class);
        for (var choice : GuiSettings.ThemeChoice.values()) {
            var button = pick(Text.t("theme." + choice.name()), new ThemePreview(choice));
            themeGroup.add(button);
            themeButtons.put(choice, button);
            themes.add(button);
        }
        readers.add(from -> themeButtons.get(from.theme()).setSelected(true));
        writers.add(to -> themeButtons.forEach((choice, button) -> { if (button.isSelected()) to.theme(choice); }));
        form.wide(Text.t("settings.theme"), themes);

        var accents = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        var accentGroup = new ButtonGroup();
        var accentButtons = new EnumMap<GuiSettings.Accent,JToggleButton>(GuiSettings.Accent.class);
        for (var choice : GuiSettings.Accent.values()) {
            var button = pick("", new AccentDot(choice));
            button.setToolTipText(Text.t("accent." + choice.name()));
            button.getAccessibleContext().setAccessibleName(Text.t("accent." + choice.name()));
            button.addActionListener(e -> { accent = choice; themes.repaint(); });
            accentGroup.add(button);
            accentButtons.put(choice, button);
            accents.add(button);
        }
        readers.add(from -> { accentButtons.get(from.accent()).setSelected(true); themes.repaint(); });
        writers.add(to -> to.accent(accent));
        form.row(Text.t("settings.accent"), accents);
        form.row(Text.t("settings.textSize"), combo(GuiSettings.TextSize.values(), "textSize.", GuiSettings::textSize, GuiSettings::textSize));
        form.row(Text.t("settings.density"), combo(GuiSettings.Density.values(), "density.", GuiSettings::density, GuiSettings::density));
        form.row(Text.t("settings.language"), combo(GuiSettings.Language.values(), "language.", GuiSettings::language, GuiSettings::language));
        form.rowNote(Text.t("settings.language.note"));
        form.check(Text.t("settings.showMemory"), GuiSettings::showMemory, GuiSettings::showMemory);
    }

    private void editor(Form form) {
        var fonts = new ArrayList<String>(List.of(""));
        fonts.addAll(Theme.codeFamilies());
        var font = new JComboBox<>(fonts.toArray(String[]::new));
        font.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> view, Object value, int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(view, value, index, selected, focus);
                if ("".equals(value)) setText(Text.t("settings.codeFont.auto"));
                return this;
            }
        });
        readers.add(from -> font.setSelectedItem(fonts.contains(from.codeFont()) ? from.codeFont() : ""));
        writers.add(to -> to.codeFont((String) font.getSelectedItem()));
        form.row(Text.t("settings.codeFont"), font);
        form.row(Text.t("settings.fontSize"), number(GuiSettings.MIN_FONT, GuiSettings.MAX_FONT, 1, GuiSettings::fontSize, GuiSettings::fontSize));
        form.gap();
        form.check(Text.t("settings.wordWrap"), GuiSettings::wordWrap, GuiSettings::wordWrap);
        form.check(Text.t("settings.lineNumbers"), GuiSettings::lineNumbers, GuiSettings::lineNumbers);
        form.check(Text.t("settings.highlightLine"), GuiSettings::highlightLine, GuiSettings::highlightLine);
        form.check(Text.t("settings.markOccurrences"), GuiSettings::markOccurrences, GuiSettings::markOccurrences);
        form.check(Text.t("settings.codeFolding"), GuiSettings::codeFolding, GuiSettings::codeFolding);
    }

    private void explorer(Form form) {
        form.check(Text.t("settings.previewTabs"), GuiSettings::previewTabs, GuiSettings::previewTabs);
        form.note(Text.t("settings.previewTabs.note"));
        form.check(Text.t("settings.followEditor"), GuiSettings::followEditor, GuiSettings::followEditor);
        form.gap();
        form.row(Text.t("settings.packages"), combo(GuiSettings.Packages.values(), "packages.", GuiSettings::packages, GuiSettings::packages));
        form.row(Text.t("settings.maxTabs"), number(GuiSettings.MIN_TABS, GuiSettings.MAX_TABS, 1, GuiSettings::maxTabs, GuiSettings::maxTabs));
        form.rowNote(Text.t("settings.maxTabs.note"));
    }

    private void decompiling(Form form) {
        form.row(Text.t("settings.profile"), combo(GuiSettings.Profile.values(), "profile.", GuiSettings::profile, GuiSettings::profile));
        form.row(Text.t("decompile.timeout"), number(RequestLimits.MIN_TIMEOUT_SECONDS, RequestLimits.MAX_TIMEOUT_SECONDS, 30, GuiSettings::timeoutSeconds, GuiSettings::timeoutSeconds));
        form.gap();
        form.check(Text.t("settings.deobfuscate"), GuiSettings::deobfuscate, GuiSettings::deobfuscate);
        form.note(Text.t("settings.deobfuscate.note"));
        form.check(Text.t("decompile.stubs"), GuiSettings::stubs, GuiSettings::stubs);
        form.check(Text.t("settings.cache"), GuiSettings::engineCache, GuiSettings::engineCache);
        form.check(Text.t("settings.notify"), GuiSettings::notifyWhenDone, GuiSettings::notifyWhenDone);
    }

    private void start(Form form) {
        form.check(Text.t("settings.reopenLast"), GuiSettings::reopenLast, GuiSettings::reopenLast);
        form.gap();
        var choose = new JButton(Text.t("settings.choose"));
        choose.addActionListener(e -> {
            var chooser = new JFileChooser(folder.getText());
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) folder.setText(chooser.getSelectedFile().getPath());
        });
        var reveal = new JButton(Icons.of(Icons.Glyph.FOLDER, 14));
        reveal.setToolTipText(Text.t("settings.openFolder"));
        reveal.getAccessibleContext().setAccessibleName(Text.t("settings.openFolder"));
        reveal.addActionListener(e -> {
            try {
                var path = Path.of(folder.getText().strip());
                java.nio.file.Files.createDirectories(path);
                Ui.open(this, path);
            } catch (Exception invalid) { Ui.error(this, Text.t("settings.title"), Text.t("settings.badFolder"), null); }
        });
        var row = new JPanel(new BorderLayout(6, 0));
        row.add(folder, BorderLayout.CENTER);
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(choose);
        buttons.add(reveal);
        row.add(buttons, BorderLayout.EAST);
        folder.setText(settings.workspaceDirectory().toString());
        folder.setCaretPosition(0);
        form.wide(Text.t("settings.workspace"), row);
        form.wideNote(Text.t("settings.workspace.note"));
    }

    // ----- building blocks -----------------------------------------------------------------------------------------

    private interface Setter<T> { void set(GuiSettings settings, T value); }

    private <E extends Enum<E>> JComboBox<E> combo(E[] values, String prefix, Function<GuiSettings,E> get, Setter<E> set) {
        var box = new JComboBox<>(values);
        box.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> view, Object value, int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(view, value, index, selected, focus);
                if (value instanceof Enum<?> e) setText(Text.t(prefix + e.name()));
                return this;
            }
        });
        readers.add(from -> box.setSelectedItem(get.apply(from)));
        writers.add(to -> set.set(to, box.getItemAt(box.getSelectedIndex())));
        return box;
    }

    private JSpinner number(int min, int max, int step, Function<GuiSettings,Integer> get, Setter<Integer> set) {
        var spinner = new JSpinner(new SpinnerNumberModel(min, min, max, step));
        spinner.setPreferredSize(new Dimension(96, spinner.getPreferredSize().height));
        readers.add(from -> spinner.setValue(get.apply(from)));
        writers.add(to -> set.set(to, (Integer) spinner.getValue()));
        return spinner;
    }

    /** A picture that can be picked, one of a group. */
    private static JToggleButton pick(String text, Icon icon) {
        var button = new JToggleButton(text, icon);
        button.setVerticalTextPosition(SwingConstants.BOTTOM);
        button.setHorizontalTextPosition(SwingConstants.CENTER);
        button.setIconTextGap(6);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        button.putClientProperty(FlatClientProperties.STYLE, "margin: 5,5,5,5; toolbar.selectedBackground: $ClassRevive.hoverBackground; font: -1");
        return button;
    }

    private JComponent page(Consumer<Form> fill) {
        var form = new Form();
        fill.accept(form);
        var page = new JPanel(new BorderLayout());
        page.setBorder(Ui.padding(18, 24, 18, 24));
        page.add(form, BorderLayout.NORTH);
        return page;
    }

    /** Rows of a label and its control, check boxes and notes, all on one grid. */
    private final class Form extends JPanel {
        private int row;
        Form() { super(new GridBagLayout()); }

        private void put(JComponent component, int x, int width, int fill, int above, int below) {
            var at = new GridBagConstraints();
            at.gridy = row; at.gridx = x; at.gridwidth = width; at.fill = fill; at.anchor = GridBagConstraints.WEST;
            at.weightx = x + width > 1 ? 1 : 0;
            at.insets = new Insets(above, 0, below, x == 0 && width == 1 ? 18 : 0);
            add(component, at);
        }

        void row(String label, JComponent control) {
            var name = new JLabel(label);
            name.setLabelFor(control);
            put(name, 0, 1, GridBagConstraints.NONE, 5, 5);
            put(control, 1, 1, control instanceof JComboBox ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE, 5, 5);
            row++;
        }
        void wide(String label, JComponent control) {
            var name = new JLabel(label);
            name.setLabelFor(control);
            put(name, 0, 2, GridBagConstraints.NONE, 0, 6);
            row++;
            put(control, 0, 2, GridBagConstraints.HORIZONTAL, 0, 8);
            row++;
        }
        void check(String label, Function<GuiSettings,Boolean> get, Setter<Boolean> set) {
            var box = new JCheckBox(label);
            readers.add(from -> box.setSelected(get.apply(from)));
            writers.add(to -> set.set(to, box.isSelected()));
            put(box, 0, 2, GridBagConstraints.NONE, 4, 4);
            row++;
        }
        /** Supporting text under a check box, under a row's control or under a wide control. */
        void note(String text) { note(text, 0, 24); }
        void rowNote(String text) { note(text, 1, 0); }
        void wideNote(String text) { note(text, 0, 0); }
        private void note(String text, int column, int indent) {
            var area = Ui.text(text, true);
            area.setColumns(column == 0 ? 38 : 30);
            area.setBorder(Ui.padding(0, indent, 0, 0));
            put(area, column, 2 - column, GridBagConstraints.HORIZONTAL, 0, 6);
            row++;
        }
        void gap() { put((JComponent) Box.createVerticalStrut(10), 0, 2, GridBagConstraints.NONE, 0, 0); row++; }
    }

    /** A small window in a theme's colors and the accent picked now; "follow the system" is half and half. */
    private final class ThemePreview implements Icon {
        private final GuiSettings.ThemeChoice choice;
        ThemePreview(GuiSettings.ThemeChoice choice) { this.choice = choice; }
        @Override public int getIconWidth() { return 84; }
        @Override public int getIconHeight() { return 54; }

        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            var g2 = (Graphics2D) g.create(x, y, 84, 54);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (choice == GuiSettings.ThemeChoice.SYSTEM) {
                var right = (Graphics2D) g2.create();
                g2.clipRect(0, 0, 42, 54);
                paint(g2, GuiSettings.ThemeChoice.LIGHT);
                right.clipRect(42, 0, 42, 54);
                paint(right, GuiSettings.ThemeChoice.DARK);
                right.dispose();
            } else paint(g2, choice);
            g2.setClip(null);
            boolean selected = ((AbstractButton) c).isSelected();
            g2.setColor(selected ? Theme.accent(accent) : Theme.lineStrong());
            g2.setStroke(new BasicStroke(selected ? 2f : 1f));
            g2.drawRoundRect(1, 1, 81, 51, 9, 9);
            g2.dispose();
        }

        private void paint(Graphics2D g2, GuiSettings.ThemeChoice theme) {
            var palette = Theme.palette(theme, accent);
            g2.setColor(palette.editor());
            g2.fillRoundRect(1, 1, 82, 52, 9, 9);
            g2.setColor(palette.base());
            g2.fillRoundRect(1, 1, 26, 52, 9, 9);
            g2.setColor(palette.border());
            g2.fillRect(26, 1, 1, 52);
            for (int i = 0; i < 4; i++) { g2.setColor(i == 1 ? Theme.accent(accent) : palette.muted()); g2.fillRoundRect(7, 10 + i * 9, i == 1 ? 14 : 12, 3, 3, 3); }
            int[] widths = {30, 42, 24, 36};
            for (int i = 0; i < 4; i++) { g2.setColor(i % 2 == 0 ? palette.text() : palette.secondary()); g2.fillRoundRect(33, 10 + i * 9, widths[i], 3, 3, 3); }
        }
    }

    /** An accent color as a dot, with a ring when picked. */
    private record AccentDot(GuiSettings.Accent accent) implements Icon {
        @Override public int getIconWidth() { return 24; }
        @Override public int getIconHeight() { return 24; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            var g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(Theme.accent(accent));
            g2.fillOval(x + 5, y + 5, 14, 14);
            if (((AbstractButton) c).isSelected()) { g2.setStroke(new BasicStroke(2f)); g2.drawOval(x + 1, y + 1, 22, 22); }
            g2.dispose();
        }
    }
}
