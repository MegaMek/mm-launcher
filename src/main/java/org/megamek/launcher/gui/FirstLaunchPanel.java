/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek Launcher.
 *
 * MegaMek Launcher is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek Launcher is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */

package org.megamek.launcher.gui;

import org.megamek.launcher.design.DesignTokens.Presentation;
import org.megamek.launcher.design.swing.TokenPresentation;
import org.megamek.launcher.internationalization.I18n;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.border.Border;
import javax.swing.plaf.basic.BasicHTML;
import javax.swing.text.View;
import java.awt.Color;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;

/** Empty-home presentation only; all user actions are supplied by the existing launcher frame. */
final class FirstLaunchPanel extends JPanel {
    private static final String BUNDLE = "org.megamek.launcher.gui.home";
    /** Matches the Home launch column cap. */
    private static final int ACTION_WIDTH = 380;
    static final String ART_RESOURCE = "/org/megamek/launcher/gui/first-launch-art.png";
    static final Color BACKGROUND = LauncherTheme.BACKGROUND;
    static final Color PANEL = LauncherTheme.PANEL;
    static final Color TEXT = LauncherTheme.TEXT;
    static final Color MUTED = LauncherTheme.MUTED;
    static final Color ACCENT = LauncherTheme.ACCENT;
    private final GuiScale scale;
    private final ArtworkPanel artwork;
    private final ContentPanel controls;
    private final JScrollPane scroller;
    private final JPanel actionRow;
    private final JPanel primaryAction;
    private final JPanel existingAction;
    private final Box.Filler verticalCenterBefore;
    private final Box.Filler verticalCenterAfter;
    private boolean compact;

    FirstLaunchPanel(BufferedImage image, GuiScale scale, FirstLaunchSplitButton download,
                     JButton useExisting, JLabel status) {
        this(image, scale, download, useExisting, status, null);
    }

    /** @param links optional navigation row shown below the status line, or {@code null} */
    FirstLaunchPanel(BufferedImage image, GuiScale scale, FirstLaunchSplitButton download,
                     JButton useExisting, JLabel status, JComponent links) {
        this.scale = scale;
        setName("firstLaunchPanel");
        setLayout(null);
        setBackground(BACKGROUND);
        artwork = new ArtworkPanel(image, scale, true);
        artwork.setName("firstLaunchArtwork");
        artwork.getAccessibleContext().setAccessibleName(I18n.getTextAt(BUNDLE, "FirstLaunchPanel.artworkName"));
        add(artwork);

        controls = new ContentPanel();
        controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));
        controls.setBackground(PANEL);
        controls.setBorder(deckPadding(false));
        Font base = UIManager.getFont("Label.font");
        status.setForeground(ACCENT);
        status.setFont(scale.font(base, "small"));
        status.setHorizontalAlignment(SwingConstants.LEFT);
        status.setVerticalAlignment(SwingConstants.TOP);
        status.setName("homeStatusLabel");
        status.setVisible(true);
        // Like managed Home's information line: top-left of the deck, always one line tall, so
        // messages coming and going never move the actions. HTML guidance wraps to the deck
        // width, so its height follows that width.
        JPanel statusRow = new JPanel(new BorderLayout()) {
            @Override public Dimension getPreferredSize() {
                Insets row = getInsets();
                Insets label = status.getInsets();
                int height = status.getFontMetrics(status.getFont()).getHeight();
                Object html = status.getClientProperty(BasicHTML.propertyKey);
                Insets deck = controls.getInsets();
                int width = controls.getWidth() - deck.left - deck.right - row.left - row.right;
                if (html instanceof View view && width > 0) {
                    view.setSize(Math.max(1, width - label.left - label.right), 0);
                    height = Math.max(height, (int) Math.ceil(view.getPreferredSpan(View.Y_AXIS)));
                }
                return new Dimension(0, height + label.top + label.bottom + row.top + row.bottom);
            }

            @Override public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        statusRow.setName("homeStatusRow");
        statusRow.setOpaque(false);
        statusRow.setAlignmentX(CENTER_ALIGNMENT);
        statusRow.setBorder(BorderFactory.createEmptyBorder(0, scale.space("md"),
                scale.space("lg"), scale.space("md")));
        statusRow.add(status, BorderLayout.CENTER);
        controls.add(statusRow);
        verticalCenterBefore = flexibleSpace();
        controls.add(verticalCenterBefore);
        primaryAction = new JPanel(new BorderLayout());
        primaryAction.setOpaque(false);
        primaryAction.add(download, BorderLayout.CENTER);

        existingAction = new JPanel(new BorderLayout(0, scale.space("xs")));
        existingAction.setOpaque(false);
        existingAction.add(useExisting, BorderLayout.CENTER);
        JLabel existingCaption = label(I18n.getTextAt(BUNDLE, "FirstLaunchPanel.existingCaption"),
                scale.font(base, "small"), MUTED);
        existingCaption.setName("existingCopyCaption");
        existingCaption.setHorizontalAlignment(SwingConstants.CENTER);
        existingAction.add(existingCaption, BorderLayout.SOUTH);
        int actionWidth = scale.scaleForGUI(ACTION_WIDTH);
        primaryAction.setPreferredSize(new Dimension(actionWidth,
                primaryAction.getPreferredSize().height));
        existingAction.setPreferredSize(new Dimension(actionWidth,
                existingAction.getPreferredSize().height));

        actionRow = new JPanel(new GridBagLayout());
        actionRow.setName("firstLaunchActions");
        actionRow.setOpaque(false);
        actionRow.setAlignmentX(CENTER_ALIGNMENT);
        layoutActions(false);
        actionRow.setMaximumSize(actionRowMaximum());
        controls.add(actionRow);
        controls.add(Box.createVerticalStrut(scale.space("lg")));
        if (links != null) {
            controls.add(Box.createVerticalStrut(scale.space("xl")));
            links.setAlignmentX(CENTER_ALIGNMENT);
            controls.add(links);
        }
        verticalCenterAfter = flexibleSpace();
        controls.add(verticalCenterAfter);

        scroller = new JScrollPane(controls, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        LauncherTheme.styleScrollPane(scroller, scale);
        scroller.setName("firstLaunchControlsScroller");
        scroller.setBorder(BorderFactory.createEmptyBorder());
        scroller.getViewport().setBackground(PANEL);
        add(scroller);
        TokenPresentation.setMode(this, Presentation.GAME);
    }

    static BufferedImage loadArtwork() throws IOException {
        try (var input = FirstLaunchPanel.class.getResourceAsStream(ART_RESOURCE)) {
            if (input == null) throw new IOException("Bundled launcher artwork is missing");
            BufferedImage image = ImageIO.read(input);
            if (image == null) throw new IOException("Bundled launcher artwork could not be decoded");
            return image;
        }
    }

    /** Reuses the accepted full-aspect artwork for managed, unavailable, and recovery Home. */
    static JPanel managedHome(BufferedImage image, GuiScale scale, JPanel controls) {
        return new ManagedHomePanel(image, scale, controls, null);
    }

    /**
     * Managed Home with {@code overlay} floating over the artwork's top-right corner. The overlay is hidden
     * when the visible artwork is too small to hold it without covering the launch controls.
     */
    static JPanel managedHome(BufferedImage image, GuiScale scale, JPanel controls, JComponent overlay) {
        return new ManagedHomePanel(image, scale, controls, overlay);
    }

    private JLabel label(String text, Font font, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(font);
        label.setForeground(color);
        label.setAlignmentX(LEFT_ALIGNMENT);
        return label;
    }

    private Box.Filler gap(String space) {
        Dimension size = new Dimension(0, scale.space(space));
        return new Box.Filler(size, size, new Dimension(Short.MAX_VALUE, size.height));
    }

    private Box.Filler flexibleSpace() {
        Dimension zero = new Dimension();
        return new Box.Filler(zero, zero,
                new Dimension(Short.MAX_VALUE, Short.MAX_VALUE));
    }

    private void resizeGap(Box.Filler gap, String space) {
        Dimension size = new Dimension(0, scale.space(space));
        gap.changeShape(size, size, new Dimension(Short.MAX_VALUE, size.height));
    }

    private void layoutActions(boolean stacked) {
        actionRow.removeAll();
        GridBagConstraints primary = new GridBagConstraints();
        primary.gridx = 0;
        primary.gridy = 0;
        primary.weightx = 1;
        primary.fill = GridBagConstraints.HORIZONTAL;
        primary.anchor = GridBagConstraints.NORTH;
        primary.insets = stacked ? new Insets(0, 0, scale.space("lg"), 0)
                : new Insets(0, 0, 0, scale.space("md"));
        actionRow.add(primaryAction, primary);

        GridBagConstraints existing = new GridBagConstraints();
        existing.gridx = stacked ? 0 : 1;
        existing.gridy = stacked ? 1 : 0;
        existing.weightx = 1;
        existing.fill = GridBagConstraints.HORIZONTAL;
        existing.anchor = GridBagConstraints.NORTH;
        existing.insets = stacked ? new Insets(0, 0, 0, 0)
                : new Insets(0, scale.space("md"), 0, 0);
        actionRow.add(existingAction, existing);
        actionRow.revalidate();
    }

    /** Each action is a button-sized column, side by side or stacked, centered in the deck. */
    private Dimension actionRowMaximum() {
        int column = scale.scaleForGUI(ACTION_WIDTH);
        int width = compact ? column : 2 * column + 2 * scale.space("md");
        return new Dimension(width, actionRow.getPreferredSize().height);
    }

    @Override
    public Dimension getPreferredSize() {
        return scale.scaleForGUI(1180, 760);
    }

    @Override
    public void doLayout() {
        boolean nextCompact = getWidth() < scale.scaleForGUI(850)
                || getHeight() < scale.scaleForGUI(620);
        if (compact != nextCompact) {
            compact = nextCompact;
            verticalCenterBefore.setVisible(!compact);
            layoutActions(compact);
            actionRow.setMaximumSize(actionRowMaximum());
            controls.setBorder(deckPadding(compact));
            controls.revalidate();
        }
        int deckHeight = deckHeight();
        int artHeight = Math.max(0, getHeight() - deckHeight);
        artwork.setBounds(0, 0, getWidth(), artHeight);
        scroller.setBounds(0, artHeight, getWidth(), deckHeight);
    }

    private int deckHeight() {
        int minimumDeck = scale.scaleForGUI(compact ? 260 : 150);
        return Math.min(getHeight(), Math.max(minimumDeck, controls.getPreferredSize().height));
    }

    /** The controls deck's page padding, tighter vertically when the window is compact. */
    private Border deckPadding(boolean compact) {
        return compact ? scale.padding("xl", "xxl") : scale.padding("xxl", "xxl");
    }

    private final class ContentPanel extends JPanel implements Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return LauncherTheme.scrollLine(this, scale);
        }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            int line = LauncherTheme.scrollLine(this, scale);
            return Math.max(line, visible.height - line);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() != null && getParent().getHeight() >= getPreferredSize().height;
        }

        /**
         * The scroll pane is a validate root, so status text that arrives later never reaches the
         * outer layout that sizes the deck. Ask it to lay out again when the deck would change.
         */
        @Override public void doLayout() {
            super.doLayout();
            if (FirstLaunchPanel.this.getHeight() > 0 && deckHeight() != scroller.getHeight()) {
                FirstLaunchPanel.this.revalidate();
            }
        }
    }

    private static final class ManagedHomePanel extends JPanel {
        private final GuiScale scale;
        private final ArtworkPanel artwork;
        private final JPanel deck;
        private final JScrollPane scroller;
        private final JComponent overlay;

        private ManagedHomePanel(BufferedImage image, GuiScale scale, JPanel controls,
                                 JComponent overlay) {
            this.scale = scale;
            this.overlay = overlay;
            setName("managedHomePanel");
            TokenPresentation.setMode(this, Presentation.GAME);
            setLayout(null);
            setBackground(BACKGROUND);
            artwork = new ArtworkPanel(image, scale, true);
            artwork.setName("homeArtwork");
            artwork.getAccessibleContext().setAccessibleName(I18n.getTextAt(BUNDLE, "FirstLaunchPanel.artworkName"));
            controls.setOpaque(true);
            controls.setBackground(PANEL);
            controls.setBorder(scale.padding("xl", "xxl"));
            deck = new ManagedDeckPanel(scale);
            deck.setLayout(new BorderLayout());
            deck.add(controls, BorderLayout.CENTER);
            scroller = new JScrollPane(deck, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                    JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            LauncherTheme.styleScrollPane(scroller, scale);
            scroller.setName("managedHomeDeckScroller");
            scroller.setBackground(PANEL);
            scroller.setBorder(BorderFactory.createEmptyBorder());
            scroller.getViewport().setBackground(PANEL);
            // Lower indexes paint on top, so the overlay goes before the artwork.
            if (overlay != null) add(overlay);
            add(artwork);
            add(scroller);
        }

        @Override
        public boolean isOptimizedDrawingEnabled() {
            return overlay == null;
        }

        @Override
        public void doLayout() {
            // Measure responsive rows using the incoming deck/controls width;
            // the viewport has not laid out their children yet.
            Component controls = deck.getComponent(0);
            if (getWidth() != deck.getWidth() || getWidth() != controls.getWidth()) {
                deck.setSize(getWidth(), deck.getHeight());
                controls.setSize(getWidth(), controls.getHeight());
                // BoxLayout caches its children's preferred/maximum heights.
                // Those change when launch actions wrap to another row count.
                controls.invalidate();
                deck.invalidate();
            }
            int minimumArt = Math.min(scale.scaleForGUI(180),
                    Math.max(0, getHeight() * 35 / 100));
            int maximumDeck = Math.max(0, getHeight() - minimumArt);
            int deckHeight = Math.min(maximumDeck, deck.getPreferredSize().height);
            int artHeight = Math.max(0, getHeight() - deckHeight);
            artwork.setBounds(0, 0, getWidth(), artHeight);
            scroller.setBounds(0, artHeight, getWidth(), deckHeight);
            layoutOverlay(artHeight);
        }

        private void layoutOverlay(int artHeight) {
            if (overlay == null) return;
            int margin = scale.space("xl");
            int width = Math.min(scale.scaleForGUI(380), getWidth() - 2 * margin);
            if (width < scale.scaleForGUI(240)) {
                overlay.setVisible(false);
                return;
            }
            overlay.setSize(width, Math.max(1, artHeight));
            // Lay out once at the final width so wrapped headlines report their real height.
            overlay.validate();
            overlay.invalidate();
            int height = overlay.getPreferredSize().height;
            boolean fits = height + 2 * margin <= artHeight;
            overlay.setVisible(fits);
            if (fits) overlay.setBounds(getWidth() - width - margin, margin, width, height);
        }
    }

    private static final class ManagedDeckPanel extends JPanel implements Scrollable {
        private final GuiScale scale;

        private ManagedDeckPanel(GuiScale scale) {
            this.scale = scale;
            setBackground(PANEL);
        }

        @Override public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override public int getScrollableUnitIncrement(
                Rectangle visible, int orientation, int direction) {
            return LauncherTheme.scrollLine(this, scale);
        }

        @Override public int getScrollableBlockIncrement(
                Rectangle visible, int orientation, int direction) {
            int line = LauncherTheme.scrollLine(this, scale);
            return Math.max(line, visible.height - line);
        }

        @Override public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() != null && getParent().getHeight() >= getPreferredSize().height;
        }
    }

    private static final class ArtworkPanel extends JPanel {
        private final BufferedImage image;
        private final GuiScale scale;
        private final boolean fill;

        private ArtworkPanel(BufferedImage image, GuiScale scale, boolean fill) {
            this.image = image;
            this.scale = scale;
            this.fill = fill;
            setBackground(BACKGROUND);
        }

        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (image == null) {
                graphics.setColor(MUTED);
                graphics.drawString(I18n.getTextAt(BUNDLE, "FirstLaunchPanel.artworkUnavailable"),
                        scale.space("xxl"), scale.space("xxxl"));
                return;
            }
            Graphics2D canvas = (Graphics2D) graphics.create();
            try {
                canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                if (fill) {
                    double ratio = Math.max((double) getWidth() / image.getWidth(),
                            (double) getHeight() / image.getHeight());
                    int width = (int) Math.ceil(image.getWidth() * ratio);
                    int height = (int) Math.ceil(image.getHeight() * ratio);
                    canvas.drawImage(image, (getWidth() - width) / 2,
                            (getHeight() - height) / 2, width, height, this);
                } else {
                    Rectangle destination = GuiScale.fitImage(image.getWidth(), image.getHeight(),
                            getWidth(), getHeight());
                    canvas.drawImage(image, destination.x, destination.y,
                            destination.width, destination.height, this);
                }
            } finally {
                canvas.dispose();
            }
        }
    }
}
