package dev.classrevive.gui;

import com.formdev.flatlaf.*;
import dev.classrevive.workbench.ResultIndex;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * FlatLaf with the ClassRevive look, built on design tokens: a {@link Palette} of surfaces, lines and text tones per theme,
 * one accent color the user picks, a text size and a density. Confidence colors stay the same in every theme and accent, so
 * a level always looks like itself. The colors handed out here ({@link #ACCENT}, {@link #secondary()} and the others) are
 * live: a panel or icon that keeps one follows a theme or accent change without being rebuilt.
 */
final class Theme {
    /** Text and icons drawn on the accent: dark, for contrast on every accent. */
    static final Color ON_ACCENT = new Color(0x141416);

    /**
     * The surfaces, lines and text tones of one theme.
     *
     * @param chrome       title bar, toolbar and status bar
     * @param base         panels (explorer, inspector, bottom panels)
     * @param editor       the code editor and the overview page
     * @param raised       cards on top of a panel or the overview
     * @param hover        a row or card under the mouse
     * @param border       hairlines between regions and around cards
     * @param borderStrong outlines that must stand out (inputs, keycaps)
     * @param text         primary text
     * @param secondary    supporting text (paths, notes, descriptions)
     * @param muted        the least important text (counts, placeholders)
     * @param accentText   the accent as text on this theme's surfaces (links, highlighted words)
     * @param accentSoft   a faint accent tint for selected cards and banners
     * @param selection    selected rows
     * @param currentLine  the editor's current line
     * @param codeSelection selected text in the editor
     */
    record Palette(Color chrome, Color base, Color editor, Color raised, Color hover, Color border, Color borderStrong,
                   Color text, Color secondary, Color muted, Color accentText, Color accentSoft, Color selection,
                   Color currentLine, Color codeSelection) {}

    /** What the appearance settings come to, with "follow the system" already answered. */
    record Look(GuiSettings.ThemeChoice theme, GuiSettings.Accent accent, GuiSettings.TextSize textSize, GuiSettings.Density density, String codeFont) {
        /** The defaults of everything but the theme. */
        Look(GuiSettings.ThemeChoice theme) {
            this(theme, GuiSettings.Accent.ORANGE, GuiSettings.TextSize.NORMAL, GuiSettings.Density.COMFORTABLE, "");
        }
        boolean dark() { return theme != GuiSettings.ThemeChoice.LIGHT; }
    }

    private static Look look = new Look(GuiSettings.ThemeChoice.DARK);
    private static Palette palette = palette(look.theme(), look.accent());

    /** A color read from the current palette each time it is used. */
    private static final class Live extends Color {
        private final transient java.util.function.Supplier<Color> now;
        Live(java.util.function.Supplier<Color> now) { super(0x808080); this.now = now; }
        // Color's own constructor may ask before the supplier is set.
        @Override public int getRGB() { return now == null ? super.getRGB() : now.get().getRGB(); }
    }

    static final Color ACCENT = new Live(() -> accent(look.accent()));
    static final Color ACCENT_HOVER = new Live(() -> blend(accent(look.accent()), Color.WHITE, 0.16));
    static final Color ACCENT_PRESSED = new Live(() -> blend(accent(look.accent()), Color.BLACK, 0.12));
    private static final Color TEXT = new Live(() -> palette.text()), SECONDARY = new Live(() -> palette.secondary()), MUTED = new Live(() -> palette.muted()),
        PANEL = new Live(() -> palette.base()), CARD = new Live(() -> palette.raised()), HOVER = new Live(() -> palette.hover()),
        EDITOR = new Live(() -> palette.editor()), CHROME = new Live(() -> palette.chrome()), LINE = new Live(() -> palette.border()),
        LINE_STRONG = new Live(() -> palette.borderStrong()), ACCENT_TEXT = new Live(() -> palette.accentText()), ACCENT_SOFT = new Live(() -> palette.accentSoft());

    /** The accent itself: light enough for dark text on it, clear of the confidence colors at a glance. */
    static Color accent(GuiSettings.Accent accent) {
        return switch (accent) {
            case ORANGE -> rgb(0xFF8A1F); case BLUE -> rgb(0x5B9DFF); case TEAL -> rgb(0x2EC4B6);
            case VIOLET -> rgb(0xA78BFA); case ROSE -> rgb(0xFB7A9A);
        };
    }

    /** The palette of a theme (never {@code SYSTEM}) with an accent mixed into its tints. */
    static Palette palette(GuiSettings.ThemeChoice theme, GuiSettings.Accent accent) {
        Color tint = accent(accent);
        return switch (theme) {
            case LIGHT -> palette(tint, false, 0xF1F1F3, 0xF8F8F9, 0xFFFFFF, 0xFFFFFF, 0xECECEF, 0xE4E4E8, 0xC9C9D0, 0x18181B, 0x52525B, 0x6B6B75, 0xF6F6F8);
            case DIM -> palette(tint, true, 0x1B1D22, 0x202329, 0x1A1C21, 0x282B32, 0x2E323A, 0x30343C, 0x4A4F5B, 0xE3E5EA, 0xACB1BD, 0x8A90A0, 0x22252B);
            case CONTRAST -> palette(tint, true, 0x000000, 0x000000, 0x000000, 0x0E0E10, 0x26262B, 0x5C5C66, 0x9A9AA5, 0xFFFFFF, 0xDEDEE4, 0xBDBDC7, 0x1C1C20);
            case DARK, SYSTEM -> palette(tint, true, 0x0E0E10, 0x141416, 0x0C0C0E, 0x1B1B1F, 0x222227, 0x232328, 0x3A3A41, 0xE7E7EA, 0xA8A8B0, 0x85858E, 0x17171A);
        };
    }

    private static Palette palette(Color tint, boolean dark, int chrome, int base, int editor, int raised, int hover, int border, int borderStrong,
                                   int text, int secondary, int muted, int currentLine) {
        return new Palette(rgb(chrome), rgb(base), rgb(editor), rgb(raised), rgb(hover), rgb(border), rgb(borderStrong), rgb(text), rgb(secondary), rgb(muted),
            dark ? blend(tint, Color.WHITE, 0.25) : blend(tint, Color.BLACK, 0.45), blend(rgb(editor), tint, dark ? 0.12 : 0.10),
            blend(rgb(base), tint, dark ? 0.24 : 0.24), rgb(currentLine), blend(rgb(editor), tint, dark ? 0.27 : 0.30));
    }

    private static Font code;
    private static int codeSize = -1;
    private static String codeFamily, codeChosen = "";

    private Theme() {}

    /** Shapes, sizes and spacing for a text size and density. */
    private static Map<String,String> metrics(Look look) {
        boolean compact = look.density() == GuiSettings.Density.COMPACT;
        String font = switch (look.textSize()) { case SMALL -> "+0"; case NORMAL -> "+1"; case LARGE -> "+3"; case LARGER -> "+5"; };
        return Map.ofEntries(
            Map.entry("defaultFont", font),
            // "Segoe UI Semibold" comes out thinner than the regular weight in Java at these sizes; bold is what is meant.
            Map.entry("semibold.font", "bold $defaultFont"),
            Map.entry("Component.arc", "8"), Map.entry("Button.arc", "8"), Map.entry("TextComponent.arc", "8"), Map.entry("CheckBox.arc", "5"),
            Map.entry("Component.focusWidth", "1"), Map.entry("Component.innerFocusWidth", "0"), Map.entry("Button.margin", compact ? "2,12,2,12" : "4,14,4,14"),
            Map.entry("ScrollBar.thumbArc", "999"), Map.entry("ScrollBar.thumbInsets", "3,3,3,3"), Map.entry("ScrollBar.width", "11"),
            Map.entry("ScrollBar.showButtons", "false"), Map.entry("ScrollPane.smoothScrolling", "true"),
            Map.entry("Tree.rowHeight", compact ? "21" : "26"), Map.entry("Tree.selectionArc", "6"), Map.entry("Tree.selectionInsets", "0,6,0,6"),
            Map.entry("List.selectionArc", "6"), Map.entry("List.selectionInsets", "0,4,0,4"),
            Map.entry("MenuItem.selectionArc", "6"), Map.entry("MenuItem.selectionInsets", "0,4,0,4"), Map.entry("MenuItem.minimumWidth", "180"),
            Map.entry("Popup.borderCornerRadius", "8"), Map.entry("ComboBox.selectionArc", "6"),
            Map.entry("TabbedPane.tabHeight", compact ? "28" : "34"), Map.entry("TabbedPane.tabSelectionHeight", "2"),
            Map.entry("TabbedPane.tabInsets", compact ? "2,12,2,8" : "4,14,4,10"),
            Map.entry("TabbedPane.showTabSeparators", "false"), Map.entry("TitlePane.unifiedBackground", "true"),
            Map.entry("SplitPaneDivider.style", "plain"), Map.entry("SplitPane.dividerSize", "5"),
            Map.entry("ProgressBar.arc", "999"), Map.entry("ToolTip.borderCornerRadius", "6"),
            Map.entry("Spinner.buttonStyle", "button"), Map.entry("CheckBox.icon.focusWidth", "1"));
    }

    /** The FlatLaf keys a palette sets. */
    private static Map<String,String> keys(Palette p, Look look) {
        boolean dark = look.dark();
        String accent = hex(accent(look.accent())), field = hex(dark ? blend(p.base(), p.raised(), 0.8) : p.raised());
        String strongText = hex(dark ? Color.WHITE : p.text()), menu = hex(dark ? blend(p.raised(), p.hover(), 0.9) : p.hover());
        // On white the accent itself is too pale for a thin line.
        String line = hex(dark ? accent(look.accent()) : blend(accent(look.accent()), Color.BLACK, 0.12));
        var keys = new HashMap<String,String>();
        keys.put("@accentColor", accent);
        keys.put("Component.focusColor", accent);
        keys.put("ProgressBar.foreground", line);
        keys.put("TabbedPane.underlineColor", line);
        keys.put("@background", hex(p.base()));
        keys.put("@foreground", hex(p.text()));
        keys.put("@disabledForeground", hex(p.muted()));
        keys.put("@selectionBackground", hex(p.selection()));
        keys.put("@selectionForeground", strongText);
        keys.put("@selectionInactiveBackground", hex(p.hover()));
        keys.put("@selectionInactiveForeground", hex(p.text()));
        keys.put("Component.borderColor", hex(look.theme() == GuiSettings.ThemeChoice.CONTRAST ? p.borderStrong() : p.border()));
        keys.put("Component.disabledBorderColor", hex(p.border()));
        keys.put("Separator.foreground", hex(p.border()));
        keys.put("TabbedPane.inactiveUnderlineColor", hex(p.borderStrong()));
        keys.put("TabbedPane.hoverColor", hex(p.hover()));
        keys.put("TabbedPane.focusColor", hex(p.base()));
        keys.put("TabbedPane.selectedBackground", hex(p.editor()));
        keys.put("TabbedPane.contentAreaColor", hex(p.border()));
        keys.put("ToolBar.background", hex(p.chrome()));
        keys.put("MenuBar.background", hex(p.chrome()));
        keys.put("TitlePane.background", hex(p.chrome()));
        keys.put("TitlePane.inactiveBackground", hex(p.chrome()));
        keys.put("Tree.background", hex(p.base()));
        keys.put("List.background", hex(p.base()));
        keys.put("Table.background", hex(p.base()));
        keys.put("ScrollBar.track", hex(p.base()));
        keys.put("ScrollBar.thumb", hex(blend(p.hover(), p.borderStrong(), 0.7)));
        keys.put("ScrollBar.hoverThumbColor", hex(p.borderStrong()));
        keys.put("ScrollBar.pressedThumbColor", hex(blend(p.borderStrong(), p.muted(), 0.5)));
        keys.put("Label.disabledForeground", hex(p.muted()));
        for (String input : new String[] {"TextField", "ComboBox", "Spinner", "FormattedTextField"}) keys.put(input + ".background", field);
        keys.put("Button.background", hex(dark ? blend(p.raised(), p.hover(), 0.5) : p.raised()));
        keys.put("Button.hoverBackground", hex(dark ? blend(p.hover(), p.borderStrong(), 0.25) : p.hover()));
        keys.put("Button.toolbar.hoverBackground", hex(dark ? p.hover() : blend(p.hover(), p.border(), 0.8)));
        keys.put("Button.toolbar.pressedBackground", hex(blend(p.hover(), p.borderStrong(), 0.4)));
        keys.put("CheckBox.icon.checkmarkColor", hex(ON_ACCENT));
        keys.put("CheckBox.icon.selectedBackground", accent);
        keys.put("CheckBox.icon.selectedBorderColor", line);
        keys.put("ToolTip.background", hex(p.raised()));
        keys.put("PopupMenu.background", hex(dark ? blend(p.base(), p.raised(), 0.8) : p.raised()));
        keys.put("PopupMenu.borderColor", hex(blend(p.border(), p.borderStrong(), 0.4)));
        keys.put("MenuBar.hoverBackground", hex(p.hover()));
        for (String item : new String[] {"Menu", "MenuItem", "CheckBoxMenuItem", "RadioButtonMenuItem"}) {
            keys.put(item + ".selectionBackground", menu);
            keys.put(item + ".selectionForeground", strongText);
        }
        keys.put("ClassRevive.accent", accent);
        keys.put("ClassRevive.accentHover", hex(blend(accent(look.accent()), Color.WHITE, 0.16)));
        keys.put("ClassRevive.accentPressed", hex(blend(accent(look.accent()), Color.BLACK, 0.12)));
        keys.put("ClassRevive.secondaryForeground", hex(p.secondary()));
        keys.put("ClassRevive.mutedForeground", hex(p.muted()));
        keys.put("ClassRevive.accentForeground", hex(p.accentText()));
        keys.put("ClassRevive.cardBackground", hex(p.raised()));
        keys.put("ClassRevive.hoverBackground", hex(p.hover()));
        keys.put("ClassRevive.borderStrongColor", hex(p.borderStrong()));
        return keys;
    }

    /** The look the settings ask for. Asks Windows for its mode when the theme follows the system: call it off the event thread. */
    static Look look(GuiSettings settings) {
        return new Look(resolve(settings.theme()), settings.accent(), settings.textSize(), settings.density(), settings.codeFont());
    }

    private static GuiSettings.ThemeChoice resolve(GuiSettings.ThemeChoice choice) {
        return choice != GuiSettings.ThemeChoice.SYSTEM ? choice : windowsAppsUseDarkTheme() ? GuiSettings.ThemeChoice.DARK : GuiSettings.ThemeChoice.LIGHT;
    }

    /** Installs the look and feel; call before any window exists. */
    static void install(GuiSettings.ThemeChoice choice) { install(new Look(resolve(choice))); }
    static void install(boolean dark) { install(new Look(dark ? GuiSettings.ThemeChoice.DARK : GuiSettings.ThemeChoice.LIGHT)); }

    static void install(Look chosen) {
        look = chosen;
        palette = palette(chosen.theme(), chosen.accent());
        chooseCodeFont(chosen.codeFont());
        var defaults = new HashMap<>(metrics(chosen));
        defaults.putAll(keys(palette, chosen));
        FlatLaf.setGlobalExtraDefaults(defaults);
        if (chosen.dark()) FlatDarkLaf.setup(); else FlatLightLaf.setup();
    }

    /** Switches every open window to {@code chosen}; does nothing when it is the look already in use. */
    static boolean apply(Look chosen) {
        if (chosen.equals(look) && javax.swing.UIManager.getLookAndFeel() instanceof FlatLaf) return false;
        install(chosen);
        FlatLaf.updateUI();
        return true;
    }

    static boolean dark() { return FlatLaf.isLafDark(); }
    static Look look() { return look; }

    /** The palette of the theme in use. */
    static Palette palette() { return palette; }

    /** The height of a list row: {@code comfortable} pixels, less when compact, more with larger text. */
    static int row(int comfortable) {
        return com.formdev.flatlaf.util.UIScale.scale(look.density() == GuiSettings.Density.COMPACT ? comfortable - 5 : comfortable);
    }

    /** Windows' "app mode" setting, read with {@code reg query}; false elsewhere or when it cannot be read. */
    static boolean windowsAppsUseDarkTheme() {
        if (!System.getProperty("os.name", "").startsWith("Windows")) return false;
        try {
            var process = new ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "/v", "AppsUseLightTheme").redirectErrorStream(true).start();
            process.getOutputStream().close();
            String text = new String(process.getInputStream().readNBytes(4096), StandardCharsets.UTF_8);
            if (!process.waitFor(2, TimeUnit.SECONDS)) { process.destroyForcibly(); return false; }
            return text.matches("(?s).*AppsUseLightTheme\\s+REG_DWORD\\s+0x0\\b.*");
        } catch (Exception unavailable) {
            return false;
        }
    }

    private static final Color EXACT = rgb(0x3FB950), CLOSE = rgb(0x58A6FF), PER_FILE = rgb(0xD7B53C), PARTIAL = rgb(0xB980F0),
        UNVERIFIED = rgb(0xF0605A), NO_LEVEL = rgb(0x8A8A93), WARNING = rgb(0xE8A317);

    /** One color per confidence level, readable on both themes; null (not decompiled yet) is neutral. */
    static Color level(ResultIndex.Level level) {
        if (level == null) return NO_LEVEL;
        return switch (level) {
            case EXACT -> EXACT;
            case CLOSE -> CLOSE;
            case PER_FILE -> PER_FILE;
            case PARTIAL -> PARTIAL;
            case UNVERIFIED -> UNVERIFIED;
        };
    }

    static Color warning() { return WARNING; }

    /** Black or white, whichever reads better on {@code background}. */
    static Color textOn(Color background) {
        double luminance = (0.299 * background.getRed() + 0.587 * background.getGreen() + 0.114 * background.getBlue()) / 255;
        return luminance > 0.6 ? ON_ACCENT : Color.WHITE;
    }

    /** Text that matters least: counts, placeholders, disabled hints. */
    static Color muted() { return MUTED; }
    /** Supporting text: paths, notes, descriptions. */
    static Color secondary() { return SECONDARY; }
    static Color foreground() { return TEXT; }
    static Color panel() { return PANEL; }
    static Color card() { return CARD; }
    static Color hover() { return HOVER; }
    /** The code editor's background: darker than the panels in the dark themes, white in the light one. */
    static Color editor() { return EDITOR; }
    static Color chrome() { return CHROME; }
    static Color line() { return LINE; }
    static Color lineStrong() { return LINE_STRONG; }
    static Color accentText() { return ACCENT_TEXT; }
    static Color accentSoft() { return ACCENT_SOFT; }

    static Color color(String key, Color fallback) {
        Color color = javax.swing.UIManager.getColor(key);
        return color == null ? fallback : color;
    }

    static Color blend(Color a, Color b, double amount) {
        return new Color((int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * amount), (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * amount),
            (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * amount));
    }

    /** {@code color} with {@code alpha} (0-255). */
    static Color alpha(Color color, int alpha) { return new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha); }

    /** Monospaced families worth offering; {@link #codeFamilies()} keeps the installed ones. */
    private static final String[] MONOSPACED = {"JetBrains Mono", "Cascadia Mono", "Cascadia Code", "Consolas", "Menlo", "SF Mono", "Fira Code",
        "Source Code Pro", "IBM Plex Mono", "Hack", "Monaco", "DejaVu Sans Mono", "Liberation Mono", "Ubuntu Mono", "Courier New"};
    private static java.util.List<String> installedMonospaced;

    /** The offered code fonts installed here, the preferred one first. Listing the system's fonts is slow the first time. */
    static synchronized java.util.List<String> codeFamilies() {
        if (installedMonospaced == null) {
            var families = new java.util.HashSet<>(java.util.Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            installedMonospaced = java.util.Arrays.stream(MONOSPACED).filter(families::contains).toList();
        }
        return installedMonospaced;
    }

    private static synchronized void chooseCodeFont(String family) {
        if (family.equals(codeChosen)) return;
        codeChosen = family;
        codeFamily = null;
        code = null;
    }

    /** The chosen code font, or the first installed of the preferred families; the family is looked up once. */
    static synchronized Font codeFont(int size) {
        if (codeFamily == null) {
            var installed = codeFamilies();
            codeFamily = installed.contains(codeChosen) ? codeChosen : installed.isEmpty() ? Font.MONOSPACED : installed.getFirst();
        }
        if (code == null || codeSize != size) { code = new Font(codeFamily, Font.PLAIN, size); codeSize = size; }
        return code;
    }

    private static Color rgb(int value) { return new Color(value); }
    private static String hex(Color color) { return String.format("#%06X", color.getRGB() & 0xFFFFFF); }
}
