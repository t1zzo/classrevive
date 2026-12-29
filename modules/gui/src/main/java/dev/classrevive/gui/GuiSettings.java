package dev.classrevive.gui;

import dev.classrevive.engine.DecompilerEngine;
import dev.classrevive.workbench.EngineRegistry;
import dev.classrevive.workbench.RequestLimits;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * The desktop application's preferences, kept in {@code settings.properties} under {@link #home()}. Unknown or invalid
 * values fall back to their defaults, so a damaged file never stops the application from starting.
 */
public final class GuiSettings {
    public enum ThemeChoice { SYSTEM, LIGHT, DARK, DIM, CONTRAST }
    /** The color of buttons, links and selections; confidence levels keep their own colors. */
    public enum Accent { ORANGE, BLUE, TEAL, VIOLET, ROSE }
    /** The size of the interface's text (the code has its own size). */
    public enum TextSize { SMALL, NORMAL, LARGE, LARGER }
    public enum Density { COMFORTABLE, COMPACT }
    /** FLAT lists every package by its full name; TREE nests them, with single-child chains joined. */
    public enum Packages { FLAT, TREE }
    public enum Language { SYSTEM, PORTUGUESE, ENGLISH }
    /** FAST is the CLI default (CFR + Vineflower); COMPLETE runs all four engines; CUSTOM uses {@link #customEngines()}. */
    public enum Profile { FAST, COMPLETE, CUSTOM }

    static final int MAX_RECENT = 10, MIN_FONT = 10, MAX_FONT = 28, MIN_TABS = 4, MAX_TABS = 100, MAX_SESSION_TABS = 24;
    /** Panel sizes outside these limits are ignored, so a panel is never restored too small to see. */
    static final int MIN_PANEL = 120, MAX_PANEL = 2000;

    private final Path file;
    private ThemeChoice theme = ThemeChoice.DARK;
    private Language language = Language.SYSTEM;
    private int fontSize = 13;
    private Profile profile = Profile.FAST;
    private String customEngines = "cfr,vineflower";
    private int timeoutSeconds = 120;
    private boolean stubs = true;
    private boolean engineCache = true;
    private boolean deobfuscate = true;
    private boolean showExplorer = true;
    private boolean showInspector = true;
    /** The bottom panel opens by itself when a decompile, a search or a usage lookup has something to show. */
    private boolean showActivity;
    private boolean showMemory;
    private Accent accent = Accent.ORANGE;
    private TextSize textSize = TextSize.NORMAL;
    private Density density = Density.COMFORTABLE;
    private String codeFont = "";
    private boolean wordWrap;
    private boolean lineNumbers = true;
    private boolean highlightLine = true;
    private boolean markOccurrences = true;
    private boolean codeFolding = true;
    private boolean previewTabs = true;
    private boolean followEditor = true;
    private int maxTabs = 24;
    private Packages packages = Packages.FLAT;
    private boolean reopenLast;
    private boolean notifyWhenDone = true;
    private boolean maximized;
    private java.awt.Rectangle window;
    private int explorerWidth = 290, inspectorWidth = 290, bottomHeight = 236;
    private Path sessionPath;
    private final List<String> sessionTabs = new ArrayList<>();
    private Path workspaceDirectory;
    private Path lastDirectory;
    private final List<Path> recent = new ArrayList<>();

    private GuiSettings(Path file) {
        this.file = file;
        this.workspaceDirectory = file.getParent().resolve("workspaces");
    }

    /** {@code classrevive.home} when set (tests), else {@code %APPDATA%\ClassRevive} on Windows, else {@code ~/.classrevive}. */
    public static Path home() {
        String override = System.getProperty("classrevive.home");
        if (override != null && !override.isBlank()) return Path.of(override);
        String appData = System.getenv("APPDATA");
        if (System.getProperty("os.name", "").startsWith("Windows") && appData != null && !appData.isBlank())
            return Path.of(appData, "ClassRevive");
        return Path.of(System.getProperty("user.home"), ".classrevive");
    }

    public static GuiSettings load() { return load(home().resolve("settings.properties")); }

    static GuiSettings load(Path file) {
        var settings = new GuiSettings(file);
        if (!Files.isRegularFile(file)) return settings;
        var values = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { values.load(reader); }
        catch (IOException | IllegalArgumentException unreadable) { return settings; }
        settings.theme = choice(ThemeChoice.class, values.getProperty("theme"), settings.theme);
        settings.language = choice(Language.class, values.getProperty("language"), settings.language);
        settings.fontSize = number(values.getProperty("editor.fontSize"), settings.fontSize, MIN_FONT, MAX_FONT);
        settings.profile = choice(Profile.class, values.getProperty("decompile.profile"), settings.profile);
        String custom = values.getProperty("decompile.customEngines");
        if (custom != null && valid(custom)) settings.customEngines = custom;
        settings.timeoutSeconds = number(values.getProperty("decompile.timeoutSeconds"), settings.timeoutSeconds,
            RequestLimits.MIN_TIMEOUT_SECONDS, RequestLimits.MAX_TIMEOUT_SECONDS);
        settings.stubs = flag(values.getProperty("decompile.stubs"), settings.stubs);
        settings.engineCache = flag(values.getProperty("decompile.engineCache"), settings.engineCache);
        settings.showInspector = flag(values.getProperty("view.inspector"), settings.showInspector);
        // A new key: files written before 1.1 stored "shown" for everyone, whether or not the user had chosen it.
        settings.showActivity = flag(values.getProperty("view.bottomPanel"), settings.showActivity);
        settings.showExplorer = flag(values.getProperty("view.explorer"), settings.showExplorer);
        settings.showMemory = flag(values.getProperty("view.memory"), settings.showMemory);
        settings.deobfuscate = flag(values.getProperty("decompile.deobfuscate"), settings.deobfuscate);
        settings.accent = choice(Accent.class, values.getProperty("theme.accent"), settings.accent);
        settings.textSize = choice(TextSize.class, values.getProperty("view.textSize"), settings.textSize);
        settings.density = choice(Density.class, values.getProperty("view.density"), settings.density);
        settings.codeFont = values.getProperty("editor.font", settings.codeFont).strip();
        settings.wordWrap = flag(values.getProperty("editor.wordWrap"), settings.wordWrap);
        settings.lineNumbers = flag(values.getProperty("editor.lineNumbers"), settings.lineNumbers);
        settings.highlightLine = flag(values.getProperty("editor.highlightLine"), settings.highlightLine);
        settings.markOccurrences = flag(values.getProperty("editor.markOccurrences"), settings.markOccurrences);
        settings.codeFolding = flag(values.getProperty("editor.folding"), settings.codeFolding);
        settings.previewTabs = flag(values.getProperty("tabs.preview"), settings.previewTabs);
        settings.maxTabs = number(values.getProperty("tabs.max"), settings.maxTabs, MIN_TABS, MAX_TABS);
        settings.followEditor = flag(values.getProperty("explorer.followEditor"), settings.followEditor);
        settings.packages = choice(Packages.class, values.getProperty("explorer.packages"), settings.packages);
        settings.reopenLast = flag(values.getProperty("start.reopenLast"), settings.reopenLast);
        settings.notifyWhenDone = flag(values.getProperty("decompile.notify"), settings.notifyWhenDone);
        settings.maximized = flag(values.getProperty("window.maximized"), settings.maximized);
        settings.window = rectangle(values.getProperty("window.bounds"));
        settings.explorerWidth = number(values.getProperty("window.explorerWidth"), settings.explorerWidth, MIN_PANEL, MAX_PANEL);
        settings.inspectorWidth = number(values.getProperty("window.inspectorWidth"), settings.inspectorWidth, MIN_PANEL, MAX_PANEL);
        settings.bottomHeight = number(values.getProperty("window.bottomHeight"), settings.bottomHeight, MIN_PANEL, MAX_PANEL);
        settings.sessionPath = path(values.getProperty("session.path"), null);
        for (int i = 0; i < MAX_SESSION_TABS; i++) {
            String tab = values.getProperty("session.tab." + i);
            if (tab != null && !tab.isBlank()) settings.sessionTabs.add(tab);
        }
        settings.workspaceDirectory = path(values.getProperty("workspace.directory"), settings.workspaceDirectory);
        settings.lastDirectory = path(values.getProperty("files.lastDirectory"), null);
        for (int i = 0; i < MAX_RECENT; i++) {
            Path recent = path(values.getProperty("recent." + i), null);
            if (recent != null && !settings.recent.contains(recent)) settings.recent.add(recent);
        }
        return settings;
    }

    /** Writes the file through a temporary sibling, so a crash never leaves it half written. */
    public void save() throws IOException {
        var values = new Properties();
        values.setProperty("theme", theme.name());
        values.setProperty("language", language.name());
        values.setProperty("editor.fontSize", Integer.toString(fontSize));
        values.setProperty("decompile.profile", profile.name());
        values.setProperty("decompile.customEngines", customEngines);
        values.setProperty("decompile.timeoutSeconds", Integer.toString(timeoutSeconds));
        values.setProperty("decompile.stubs", Boolean.toString(stubs));
        values.setProperty("decompile.engineCache", Boolean.toString(engineCache));
        values.setProperty("view.inspector", Boolean.toString(showInspector));
        values.setProperty("view.bottomPanel", Boolean.toString(showActivity));
        values.setProperty("view.explorer", Boolean.toString(showExplorer));
        values.setProperty("view.memory", Boolean.toString(showMemory));
        values.setProperty("decompile.deobfuscate", Boolean.toString(deobfuscate));
        values.setProperty("theme.accent", accent.name());
        values.setProperty("view.textSize", textSize.name());
        values.setProperty("view.density", density.name());
        values.setProperty("editor.font", codeFont);
        values.setProperty("editor.wordWrap", Boolean.toString(wordWrap));
        values.setProperty("editor.lineNumbers", Boolean.toString(lineNumbers));
        values.setProperty("editor.highlightLine", Boolean.toString(highlightLine));
        values.setProperty("editor.markOccurrences", Boolean.toString(markOccurrences));
        values.setProperty("editor.folding", Boolean.toString(codeFolding));
        values.setProperty("tabs.preview", Boolean.toString(previewTabs));
        values.setProperty("tabs.max", Integer.toString(maxTabs));
        values.setProperty("explorer.followEditor", Boolean.toString(followEditor));
        values.setProperty("explorer.packages", packages.name());
        values.setProperty("start.reopenLast", Boolean.toString(reopenLast));
        values.setProperty("decompile.notify", Boolean.toString(notifyWhenDone));
        values.setProperty("window.maximized", Boolean.toString(maximized));
        if (window != null) values.setProperty("window.bounds", window.x + "," + window.y + "," + window.width + "," + window.height);
        values.setProperty("window.explorerWidth", Integer.toString(explorerWidth));
        values.setProperty("window.inspectorWidth", Integer.toString(inspectorWidth));
        values.setProperty("window.bottomHeight", Integer.toString(bottomHeight));
        if (sessionPath != null) values.setProperty("session.path", sessionPath.toString());
        for (int i = 0; i < sessionTabs.size(); i++) values.setProperty("session.tab." + i, sessionTabs.get(i));
        values.setProperty("workspace.directory", workspaceDirectory.toString());
        if (lastDirectory != null) values.setProperty("files.lastDirectory", lastDirectory.toString());
        for (int i = 0; i < recent.size(); i++) values.setProperty("recent." + i, recent.get(i).toString());
        Files.createDirectories(file.getParent());
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) { values.store(writer, "ClassRevive desktop settings"); }
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** The settings of a first run, for a "back to defaults" that is only kept when saved. */
    static GuiSettings defaults(GuiSettings like) { return new GuiSettings(like.file); }

    /** What was open when the application closed: the file or result folder, and the classes in its tabs. */
    public void session(Path path, List<String> tabs) {
        sessionPath = path;
        sessionTabs.clear();
        tabs.stream().limit(MAX_SESSION_TABS).forEach(sessionTabs::add);
    }
    public Path sessionPath() { return sessionPath; }
    public List<String> sessionTabs() { return List.copyOf(sessionTabs); }

    /** The engines a decompile runs with the current profile. */
    public List<DecompilerEngine> engines() {
        return switch (profile) {
            case FAST -> EngineRegistry.parse("cfr,vineflower");
            case COMPLETE -> EngineRegistry.all();
            case CUSTOM -> EngineRegistry.parse(customEngines);
        };
    }

    /** Puts {@code path} first in the recent list (inputs and result folders alike). */
    public void remember(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        recent.remove(normalized);
        recent.addFirst(normalized);
        while (recent.size() > MAX_RECENT) recent.removeLast();
    }

    public void forget(Path path) { recent.remove(path.toAbsolutePath().normalize()); }

    /** Phase G8: empties the recent list (the files themselves are untouched). */
    public void clearRecent() { recent.clear(); }

    public Path engineCacheDirectory() { return file.getParent().resolve("engine-cache"); }
    public Path cacheDirectory() { return file.getParent().resolve("cache"); }

    public ThemeChoice theme() { return theme; }
    public void theme(ThemeChoice value) { theme = Objects.requireNonNull(value); }
    public Language language() { return language; }
    public void language(Language value) { language = Objects.requireNonNull(value); }
    public int fontSize() { return fontSize; }
    public void fontSize(int value) { fontSize = Math.max(MIN_FONT, Math.min(MAX_FONT, value)); }
    public Profile profile() { return profile; }
    public void profile(Profile value) { profile = Objects.requireNonNull(value); }
    public String customEngines() { return customEngines; }
    public void customEngines(String value) { if (!valid(value)) throw new IllegalArgumentException(value); customEngines = value; }
    public int timeoutSeconds() { return timeoutSeconds; }
    public void timeoutSeconds(int value) { RequestLimits.timeoutSeconds(value); timeoutSeconds = value; }
    public boolean stubs() { return stubs; }
    public void stubs(boolean value) { stubs = value; }
    public boolean engineCache() { return engineCache; }
    public void engineCache(boolean value) { engineCache = value; }
    public boolean showInspector() { return showInspector; }
    public void showInspector(boolean value) { showInspector = value; }
    public boolean showActivity() { return showActivity; }
    public void showActivity(boolean value) { showActivity = value; }
    public boolean deobfuscate() { return deobfuscate; }
    public void deobfuscate(boolean value) { deobfuscate = value; }
    public boolean showExplorer() { return showExplorer; }
    public void showExplorer(boolean value) { showExplorer = value; }
    public boolean showMemory() { return showMemory; }
    public void showMemory(boolean value) { showMemory = value; }
    public Accent accent() { return accent; }
    public void accent(Accent value) { accent = Objects.requireNonNull(value); }
    public TextSize textSize() { return textSize; }
    public void textSize(TextSize value) { textSize = Objects.requireNonNull(value); }
    public Density density() { return density; }
    public void density(Density value) { density = Objects.requireNonNull(value); }
    public boolean wordWrap() { return wordWrap; }
    public void wordWrap(boolean value) { wordWrap = value; }
    public boolean lineNumbers() { return lineNumbers; }
    public void lineNumbers(boolean value) { lineNumbers = value; }
    public boolean highlightLine() { return highlightLine; }
    public void highlightLine(boolean value) { highlightLine = value; }
    public boolean markOccurrences() { return markOccurrences; }
    public void markOccurrences(boolean value) { markOccurrences = value; }
    public boolean codeFolding() { return codeFolding; }
    public void codeFolding(boolean value) { codeFolding = value; }
    public boolean previewTabs() { return previewTabs; }
    public void previewTabs(boolean value) { previewTabs = value; }
    public boolean followEditor() { return followEditor; }
    public void followEditor(boolean value) { followEditor = value; }
    public Packages packages() { return packages; }
    public void packages(Packages value) { packages = Objects.requireNonNull(value); }
    public boolean reopenLast() { return reopenLast; }
    public void reopenLast(boolean value) { reopenLast = value; }
    public boolean notifyWhenDone() { return notifyWhenDone; }
    public void notifyWhenDone(boolean value) { notifyWhenDone = value; }
    public boolean maximized() { return maximized; }
    public void maximized(boolean value) { maximized = value; }
    /** The code font's family, or empty for the first good one installed. */
    public String codeFont() { return codeFont; }
    public void codeFont(String value) { codeFont = value == null ? "" : value.strip(); }
    public int maxTabs() { return maxTabs; }
    public void maxTabs(int value) { maxTabs = Math.max(MIN_TABS, Math.min(MAX_TABS, value)); }
    /** The window's last place on screen, or null before the first run. */
    public java.awt.Rectangle window() { return window == null ? null : new java.awt.Rectangle(window); }
    public void window(java.awt.Rectangle value) { window = value == null ? null : new java.awt.Rectangle(value); }
    public int explorerWidth() { return explorerWidth; }
    public void explorerWidth(int value) { explorerWidth = panel(value, explorerWidth); }
    public int inspectorWidth() { return inspectorWidth; }
    public void inspectorWidth(int value) { inspectorWidth = panel(value, inspectorWidth); }
    public int bottomHeight() { return bottomHeight; }
    public void bottomHeight(int value) { bottomHeight = panel(value, bottomHeight); }
    public Path workspaceDirectory() { return workspaceDirectory; }
    public void workspaceDirectory(Path value) { workspaceDirectory = value.toAbsolutePath().normalize(); }
    public Path lastDirectory() { return lastDirectory; }
    public void lastDirectory(Path value) { lastDirectory = value; }
    public List<Path> recent() { return List.copyOf(recent); }

    private static boolean valid(String engines) {
        try { EngineRegistry.parse(engines); return true; } catch (IllegalArgumentException invalid) { return false; }
    }
    private static <E extends Enum<E>> E choice(Class<E> type, String value, E fallback) {
        if (value == null) return fallback;
        try { return Enum.valueOf(type, value); } catch (IllegalArgumentException unknown) { return fallback; }
    }
    private static int number(String value, int fallback, int min, int max) {
        if (value == null) return fallback;
        try { int parsed = Integer.parseInt(value.trim()); return parsed < min || parsed > max ? fallback : parsed; }
        catch (NumberFormatException bad) { return fallback; }
    }
    private static boolean flag(String value, boolean fallback) {
        return value == null ? fallback : value.equals("true") ? true : value.equals("false") ? false : fallback;
    }
    private static int panel(int value, int fallback) { return value < MIN_PANEL || value > MAX_PANEL ? fallback : value; }
    /** "x,y,width,height" with a usable size, or null. */
    private static java.awt.Rectangle rectangle(String value) {
        if (value == null) return null;
        String[] parts = value.split(",");
        if (parts.length != 4) return null;
        try {
            var found = new java.awt.Rectangle(Integer.parseInt(parts[0].strip()), Integer.parseInt(parts[1].strip()),
                Integer.parseInt(parts[2].strip()), Integer.parseInt(parts[3].strip()));
            return found.width < 400 || found.height < 300 ? null : found;
        } catch (NumberFormatException bad) { return null; }
    }
    private static Path path(String value, Path fallback) {
        if (value == null || value.isBlank()) return fallback;
        try { return Path.of(value); } catch (InvalidPathException bad) { return fallback; }
    }
}
