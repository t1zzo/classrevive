package dev.classrevive.gui;

import java.awt.*;
import java.awt.event.*;
import javax.swing.*;

/** A short message in the window's corner that goes away by itself, with an optional action. It never takes the focus. */
final class Toast extends Ui.Card {
    static final int MILLIS = 7000;
    private final Timer leave = new Timer(MILLIS, e -> close());
    private final JLayeredPane layer;
    private final ComponentAdapter follow = new ComponentAdapter() { @Override public void componentResized(ComponentEvent e) { place(); } };

    private Toast(JLayeredPane layer, String message, String action, Runnable run) {
        super(Theme.ACCENT);
        this.layer = layer;
        setLayout(new BorderLayout(10, 0));
        setBorder(Ui.padding(10, 16, 10, 8));
        var text = Ui.text(message, false);
        text.setSize(new Dimension(340, Short.MAX_VALUE));
        add(text, BorderLayout.CENTER);
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.setOpaque(false);
        if (action != null) buttons.add(Ui.link(action, () -> { close(); run.run(); }));
        var close = Ui.toolButton(Ui.action(Text.t("dialog.close"), Icons.of(Icons.Glyph.CLOSE, 12, Theme.secondary()), null, this::close));
        close.setHideActionText(true);
        close.getAccessibleContext().setAccessibleName(Text.t("dialog.close"));
        buttons.add(close);
        add(buttons, BorderLayout.EAST);
        leave.setRepeats(false);
        // Reading it, or reaching for its action, keeps it.
        addMouseListener(new MouseAdapter() { @Override public void mouseEntered(MouseEvent e) { leave.restart(); } });
    }

    /** Shows {@code message} over {@code frame}, replacing an earlier one. */
    static Toast show(JFrame frame, String message, String action, Runnable run) {
        var layer = frame.getLayeredPane();
        for (var child : layer.getComponents()) if (child instanceof Toast old) old.close();
        var toast = new Toast(layer, message, action, run);
        layer.add(toast, JLayeredPane.POPUP_LAYER);
        layer.addComponentListener(toast.follow);
        toast.place();
        toast.leave.start();
        return toast;
    }

    private void place() {
        int width = Math.min(470, layer.getWidth() - 32);
        setSize(width, getHeight());
        var size = getPreferredSize();
        setBounds(layer.getWidth() - width - 16, layer.getHeight() - size.height - 44, width, size.height);
        validate();
    }

    void close() {
        leave.stop();
        layer.removeComponentListener(follow);
        var area = getBounds();
        layer.remove(this);
        layer.repaint(area);
    }
}
