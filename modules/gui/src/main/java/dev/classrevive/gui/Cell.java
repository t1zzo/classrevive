package dev.classrevive.gui;

import java.awt.*;
import java.util.*;
import java.util.List;
import javax.accessibility.*;
import javax.swing.*;

/**
 * A row of a list or tree: an icon and pieces of text, each with its own tone, painted directly. The rows used to be HTML
 * labels, and Swing parses and lays out the HTML again every time it paints a row; this draws the same row with plain text
 * calls, so long lists scroll smoothly. Text that does not fit ends in "…".
 */
final class Cell extends JComponent {
    /** One piece of text; {@code color} null is the row's normal text color, {@code font} null its normal font. */
    private record Piece(String text, Color color, Font font) {}

    private final List<Piece> pieces = new ArrayList<>();
    private final boolean list;
    private JComponent owner;
    private Icon icon;
    private String right = "";
    private boolean selected;
    private int gap = 7;
    private static final Map<Font,Font> bold = new WeakHashMap<>();

    /** {@code list}: also paints the row's selection, which a tree paints by itself. */
    Cell(boolean list) { this.list = list; }

    /** Starts a new row for {@code owner}. */
    Cell row(JComponent owner, boolean selected, Icon icon) {
        this.owner = owner;
        this.selected = selected;
        this.icon = icon;
        right = "";
        pieces.clear();
        setToolTipText(null);
        setFont(owner.getFont());
        setEnabled(owner.isEnabled());
        return this;
    }

    Cell text(String text) { return add(text, null, null); }
    Cell strong(String text) { return add(text, null, bold(getFont())); }
    /** Supporting text after a gap. */
    Cell quiet(String text) { return add("  " + text, Theme.muted(), null); }
    /** {@code color} is dropped on a selected row, where only the row's own text color is sure to be readable. */
    Cell add(String text, Color color, Font font) {
        if (!text.isEmpty()) pieces.add(new Piece(text, color, font));
        return this;
    }

    /** A quiet note at the right edge of a list row: a shortcut, a kind. */
    Cell right(String text) { right = text; return this; }

    /** {@code text} with its first {@code needle} (any case) in the accent; {@code font} is for the whole text. */
    Cell marked(String text, String needle, Font font) {
        int hit = SourceSearch.indexOf(text, needle, 0, false);
        return hit < 0 ? add(text, null, font) : marked(text, hit, hit + needle.length(), font, font);
    }

    /** {@code text} with the characters {@code from} to {@code to} in the accent and in {@code mark}. */
    Cell marked(String text, int from, int to, Font font, Font mark) {
        int start = Math.max(0, Math.min(from, text.length())), end = Math.max(start, Math.min(to, text.length()));
        return add(Ui.visible(text.substring(0, start)), null, font).add(Ui.visible(text.substring(start, end)), Theme.accentText(), mark)
            .add(Ui.visible(text.substring(end)), null, font);
    }

    static Font bold(Font font) {
        return bold.computeIfAbsent(font, plain -> plain.deriveFont(Font.BOLD));
    }

    /** The whole row as plain text. */
    String plainText() {
        var out = new StringBuilder();
        for (var piece : pieces) out.append(piece.text());
        return right.isEmpty() ? out.toString() : out + "  " + right;
    }

    private Color foreground() {
        if (!isEnabled()) return Theme.muted();
        if (!selected) return Theme.foreground();
        return Theme.color(list ? "List.selectionForeground" : "Tree.selectionForeground", Theme.foreground());
    }

    @Override public Dimension getPreferredSize() {
        int width = icon == null ? 0 : icon.getIconWidth() + gap, height = icon == null ? 0 : icon.getIconHeight();
        for (var piece : pieces) {
            var metrics = getFontMetrics(piece.font() == null ? getFont() : piece.font());
            width += metrics.stringWidth(piece.text());
            height = Math.max(height, metrics.getHeight());
        }
        return new Dimension(width + (list ? 24 : 4), height + 4);
    }

    @Override protected void paintComponent(Graphics g) {
        var g2 = (Graphics2D) g.create();
        try {
            var hints = (Map<?,?>) Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
            if (hints != null) g2.addRenderingHints(hints);
            else g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int x = 0, edge = getWidth();
            if (list) {
                x = 12;
                edge -= 10;
                if (selected) {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(Theme.palette().selection());
                    g2.fillRoundRect(4, 0, getWidth() - 8, getHeight(), 8, 8);
                }
            }
            if (icon != null) {
                icon.paintIcon(owner, g2, x, (getHeight() - icon.getIconHeight()) / 2);
                x += icon.getIconWidth() + gap;
            }
            Color normal = foreground();
            if (!right.isEmpty()) {
                var metrics = getFontMetrics(getFont());
                edge -= metrics.stringWidth(right);
                g2.setFont(getFont());
                g2.setColor(selected ? normal : Theme.muted());
                g2.drawString(right, edge, (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
                edge -= 14;
            }
            for (var piece : pieces) {
                var font = piece.font() == null ? getFont() : piece.font();
                var metrics = getFontMetrics(font);
                String text = piece.text();
                int width = metrics.stringWidth(text);
                boolean cut = list && x + width > edge;
                if (cut) { text = fit(text, metrics, edge - x); width = metrics.stringWidth(text); }
                g2.setFont(font);
                g2.setColor(piece.color() == null || selected || !isEnabled() ? normal : piece.color());
                g2.drawString(text, x, (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
                x += width;
                if (cut) break;
            }
        } finally { g2.dispose(); }
    }

    /** The longest start of {@code text} that fits in {@code width} with "…" after it. */
    static String fit(String text, FontMetrics metrics, int width) {
        int low = 0, high = text.length();
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (metrics.stringWidth(text.substring(0, middle) + "…") <= width) low = middle; else high = middle - 1;
        }
        return text.substring(0, low) + "…";
    }

    // A cell is stamped, never laid out or repainted on its own.
    @Override public void revalidate() {}
    @Override public void invalidate() {}
    @Override public void repaint(long tm, int x, int y, int width, int height) {}
    @Override public void repaint(Rectangle area) {}
    @Override public boolean isOpaque() { return false; }

    @Override public AccessibleContext getAccessibleContext() {
        if (accessibleContext == null) accessibleContext = new AccessibleJComponent() {
            @Override public AccessibleRole getAccessibleRole() { return AccessibleRole.LABEL; }
            @Override public String getAccessibleName() { return plainText().strip(); }
        };
        return accessibleContext;
    }
}
