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

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.megamek.launcher.channel.FollowChannel;
import org.megamek.launcher.channel.QuickInstallOption;
import org.megamek.launcher.release.OfficialRepository;

import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.accessibility.AccessibleRole;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;
import javax.swing.plaf.basic.BasicHTML;
import javax.swing.text.View;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FirstLaunchPanelTest {
    @TempDir Path temp;

    @Test
    void bundledArtworkKeepsSuppliedDimensions() throws Exception {
        BufferedImage image = FirstLaunchPanel.loadArtwork();
        assertEquals(1280, image.getWidth());
        assertEquals(719, image.getHeight());
    }

    @Test
    void actionsAndResponsiveLayoutsRemainUsableAcrossPixelDensities() throws Exception {
        BufferedImage artwork = FirstLaunchPanel.loadArtwork();
        onEdt(() -> {
            List<String> actions = new ArrayList<>();
            FirstLaunchPanel panel = panel(artwork, GuiScale.DEFAULT, actions);
            for (double density : new double[]{1, 1.25, 1.5, 2}) {
                BufferedImage rendered = render(panel, 1180, 760, density);
                assertEquals((int) Math.round(1180 * density), rendered.getWidth());
                assertEquals((int) Math.round(760 * density), rendered.getHeight());
                assertActionsWithinPanel(panel);
                assertActionGroupCentered(panel);
                saveReviewImage("wide-" + (int) (density * 100) + ".png", rendered);
            }
            for (int width : new int[]{800, 680}) {
                BufferedImage rendered = render(panel, width, 560, 1);
                assertActionsWithinPanel(panel);
                saveReviewImage("compact-" + width + ".png", rendered);
            }
            FirstLaunchSplitButton split = (FirstLaunchSplitButton)
                    findComponent(panel, "firstLaunchSplitButton");
            assertEquals(5, split.popupMenu().getComponentCount());
            assertFalse(find(panel, "downloadAndInstallButton").isEnabled());
            assertFalse(find(panel, "downloadAndInstallButton").isFocusable());
            assertFalse(find(panel, "downloadOptionsButton").isEnabled());
            assertFalse(find(panel, "downloadOptionsButton").isFocusable());
            assertTrue(find(panel, "useExistingCopyButton").isEnabled());
            for (Component component : split.popupMenu().getComponents()) {
                JMenuItem item = (JMenuItem) component;
                assertFalse(item.isEnabled());
                assertTrue(item.getText().endsWith("(Loading…)"));
            }
            split.setOptions(QuickInstallTestData.snapshot("0.51.0", "0.52.0"));
            find(panel, "downloadAndInstallButton").doClick();
            for (Component component : split.popupMenu().getComponents()) {
                ((JMenuItem) component).doClick();
            }
            find(panel, "useExistingCopyButton").doClick();
            assertEquals(List.of("downloadAndInstallButton",
                    "latestMegaMekCoreMenuItem",
                    "latestMegaMekLabCoreMenuItem",
                    "latestMekHQExperimentalMenuItem",
                    "latestMegaMekExperimentalMenuItem",
                    "latestMegaMekLabExperimentalMenuItem",
                    "useExistingCopyButton"), actions);
            assertEquals(List.of(
                            "Install latest MegaMek Core (0.51.0)",
                            "Install latest MegaMekLab Core (0.51.0)",
                            "Install latest MekHQ Experimental (0.52.0)",
                            "Install latest MegaMek Experimental (0.52.0)",
                            "Install latest MegaMekLab Experimental (0.52.0)"),
                    java.util.Arrays.stream(split.popupMenu().getComponents())
                            .map(JMenuItem.class::cast).map(JMenuItem::getText).toList());
            assertEquals(UIManager.getColor("PopupMenu.background"),
                    split.popupMenu().getBackground());
            for (Component component : split.popupMenu().getComponents()) {
                JMenuItem item = (JMenuItem) component;
                assertEquals(UIManager.getColor("MenuItem.foreground"),
                        item.getForeground());
                assertNotNull(item.getAccessibleContext().getAccessibleName());
                assertNotNull(item.getAccessibleContext().getAccessibleDescription());
                assertNull(item.getToolTipText());
            }
            assertTrue(find(panel, "downloadAndInstallButton").isFocusable());
            assertTrue(find(panel, "downloadOptionsButton").isFocusable());
            assertTrue(find(panel, "useExistingCopyButton").isFocusable());
            // First launch is a game screen: buttons show upper case in the condensed face,
            // while screen readers keep the sentence-case label
            assertEquals("USE EXISTING INSTALLATION",
                    find(panel, "useExistingCopyButton").getText());
            assertEquals("Use existing installation",
                    find(panel, "useExistingCopyButton").getAccessibleContext().getAccessibleName());
            assertEquals("Roboto Condensed Medium",
                    find(panel, "useExistingCopyButton").getFont().getFamily());
            // The caps label stays a short frame; the version is a sentence-case detail line
            assertEquals("INSTALL LATEST",
                    find(panel, "downloadAndInstallButton").getText());
            assertEquals("MekHQ Core · 0.51.0",
                    ButtonDetail.detail(find(panel, "downloadAndInstallButton")));
            assertEquals("Install latest MekHQ Core (0.51.0)",
                    find(panel, "downloadAndInstallButton").getAccessibleContext()
                            .getAccessibleName());
            assertNull(find(panel, "downloadAndInstallButton").getToolTipText());
            assertEquals("Choose another application and release type",
                    find(panel, "downloadOptionsButton").getAccessibleContext()
                            .getAccessibleName());
            assertEquals(AccessibleRole.PUSH_BUTTON,
                    find(panel, "downloadAndInstallButton").getAccessibleContext()
                            .getAccessibleRole());
            assertEquals(AccessibleRole.PUSH_BUTTON,
                    find(panel, "downloadOptionsButton").getAccessibleContext()
                            .getAccessibleRole());
            assertNotNull(find(panel, "downloadAndInstallButton").getAccessibleContext()
                    .getAccessibleDescription());
            assertNotNull(find(panel, "downloadOptionsButton").getAccessibleContext()
                    .getAccessibleDescription());
            split.setEnabled(false);
            assertFalse(find(panel, "downloadAndInstallButton").isEnabled());
            assertFalse(find(panel, "downloadOptionsButton").isEnabled());
            split.setEnabled(true);
            assertTrue(find(panel, "downloadAndInstallButton").isEnabled());
            assertTrue(find(panel, "downloadOptionsButton").isEnabled());

            FirstLaunchPanel zoomed = panel(artwork, new GuiScale(1.5f), new ArrayList<>());
            render(zoomed, 1312, 700, 1);
            JScrollPane scroll = (JScrollPane) zoomed.getComponent(1);
            assertFalse(scroll.getHorizontalScrollBar().isVisible());
            return null;
        });
    }

    @Test
    void frontScreensUseGameTypeWhileAppScreensKeepSentenceCase() throws Exception {
        BufferedImage artwork = FirstLaunchPanel.loadArtwork();
        onEdt(() -> {
            JPanel appScreen = new JPanel();
            JButton appButton = new FirstLaunchButton("Open settings", "appButton", false, GuiScale.DEFAULT);
            appScreen.add(appButton);
            assertEquals("Open settings", appButton.getText());
            assertFalse(appButton.getFont().getFamily().contains("Condensed"));

            JPanel controls = new JPanel();
            JButton homeButton = new FirstLaunchButton("Installations", "homeButton", false, GuiScale.DEFAULT);
            controls.add(homeButton);
            JPanel home = FirstLaunchPanel.managedHome(artwork, GuiScale.DEFAULT, controls);
            assertEquals("INSTALLATIONS", homeButton.getText());
            assertEquals("Installations", homeButton.getAccessibleContext().getAccessibleName());
            assertEquals("Roboto Condensed Medium", homeButton.getFont().getFamily());

            // A button added after the screen is built follows it, and moving back to an app screen restores it
            JButton late = new FirstLaunchButton("Settings", "lateButton", false, GuiScale.DEFAULT);
            controls.add(late);
            assertEquals("SETTINGS", late.getText());
            controls.remove(late);
            appScreen.add(late);
            assertEquals("Settings", late.getText());
            assertFalse(late.getFont().getFamily().contains("Condensed"));
            assertNotNull(home);
            return null;
        });
    }

    @Test
    void channelCaptionIsSeparateAndRedundantCopyIsAbsent() throws Exception {
        BufferedImage artwork = FirstLaunchPanel.loadArtwork();
        onEdt(() -> {
            FirstLaunchSplitButton download = new FirstLaunchSplitButton(GuiScale.DEFAULT,
                    () -> {}, key -> {}, () -> {});
            JButton existing = new FirstLaunchButton("Use existing installation",
                    "useExistingCopyButton", false, GuiScale.DEFAULT);
            JLabel status = new JLabel("");
            FirstLaunchPanel panel = new FirstLaunchPanel(artwork, GuiScale.DEFAULT,
                    download, existing, status);
            render(panel, 1180, 760, 1);
            JLabel existingCaption = (JLabel) findComponent(panel, "existingCopyCaption");
            assertNull(findComponent(panel, "releaseChannelLabel"));
            download.setOptions(QuickInstallTestData.snapshot("0.51.0"));
            assertEquals("INSTALL LATEST", download.primaryButton().getText());
            assertEquals("MekHQ Core · 0.51.0",
                    ButtonDetail.detail(download.primaryButton()));
            assertEquals("Install latest MekHQ Core (0.51.0)",
                    download.primaryButton().getAccessibleContext().getAccessibleName());
            assertEquals("MegaMek, MekHQ, or MegaMekLab", existingCaption.getText());
            Rectangle buttonBounds = SwingUtilities.convertRectangle(download.getParent(),
                    download.getBounds(), panel);
            Rectangle existingBounds = SwingUtilities.convertRectangle(existing.getParent(),
                    existing.getBounds(), panel);
            assertTrue(existingBounds.x > buttonBounds.x + buttonBounds.width);
            assertEquals(buttonBounds.y, existingBounds.y);
            assertEquals(buttonBounds.width, existingBounds.width);
            assertNull(findComponent(panel, "homeTitle"));
            assertTrue(status.isVisible());
            assertEquals("", status.getText());
            assertEquals(SwingConstants.LEFT, status.getHorizontalAlignment());
            Rectangle statusBounds = SwingUtilities.convertRectangle(status.getParent(),
                    status.getBounds(), panel);
            assertTrue(statusBounds.y + statusBounds.height <= buttonBounds.y,
                    "the message row sits above the actions, like managed Home's information line");
            assertTrue(statusBounds.x < buttonBounds.x, "the message row starts at the deck's left");
            List<String> labels = new ArrayList<>();
            collectLabels(panel, labels);
            for (String removed : List.of("review", "all three", "stay where", "approval",
                    "Get the current", "MEGAMEK SUITE")) {
                assertTrue(labels.stream().noneMatch(text -> text.contains(removed)), removed);
            }
            return null;
        });
    }

    @Test
    void statusMessagesComingAndGoingNeverMoveTheActions() throws Exception {
        BufferedImage artwork = FirstLaunchPanel.loadArtwork();
        onEdt(() -> {
            JLabel status = new JLabel("");
            FirstLaunchSplitButton download = new FirstLaunchSplitButton(GuiScale.DEFAULT,
                    () -> {}, key -> {}, () -> {});
            FirstLaunchPanel panel = new FirstLaunchPanel(artwork, GuiScale.DEFAULT, download,
                    new FirstLaunchButton("Use existing installation", "useExistingCopyButton",
                            false, GuiScale.DEFAULT),
                    status);
            for (Dimension size : List.of(new Dimension(1180, 760), new Dimension(680, 470))) {
                panel.setSize(size);
                status.setText("");
                invalidateTree(panel);
                layout(panel);
                invalidateTree(panel);
                layout(panel);
                Rectangle empty = SwingUtilities.convertRectangle(download.getParent(),
                        download.getBounds(), panel);
                for (String text : List.of("Checking launcher release…", "Launcher is up to date.")) {
                    status.setText(text);
                    invalidateTree(panel);
                    layout(panel);
                    invalidateTree(panel);
                    layout(panel);
                    assertEquals(empty, SwingUtilities.convertRectangle(download.getParent(),
                            download.getBounds(), panel), size + ": " + text);
                }
            }
            return null;
        });
    }

    @Test
    void longStatusGuidanceWrapsToTheDeckWidthInsteadOfClipping() throws Exception {
        BufferedImage artwork = FirstLaunchPanel.loadArtwork();
        onEdt(() -> {
            JLabel status = new JLabel("");
            FirstLaunchPanel panel = new FirstLaunchPanel(artwork, GuiScale.DEFAULT,
                    new FirstLaunchSplitButton(GuiScale.DEFAULT, () -> {}, key -> {}, () -> {}),
                    new FirstLaunchButton("Use existing installation", "useExistingCopyButton",
                            false, GuiScale.DEFAULT),
                    status);
            panel.setSize(680, 470);
            layout(panel);
            status.setText("<html><div style='text-align:center'>"
                    + "Long translated guidance keeps going past one line. ".repeat(5)
                    + "</div></html>");
            invalidateTree(panel);
            layout(panel);
            invalidateTree(panel);
            layout(panel);
            Insets insets = status.getInsets();
            int width = status.getWidth() - insets.left - insets.right;
            assertTrue(width > 0);
            // A separate view measures the wrapped text without resizing the label's own view.
            View view = BasicHTML.createHTMLView(status, status.getText());
            view.setSize(width, 0);
            int wrapped = (int) Math.ceil(view.getPreferredSpan(View.Y_AXIS));
            int line = status.getFontMetrics(status.getFont()).getHeight();
            assertTrue(wrapped > 2 * line, "fixture text must wrap: " + wrapped);
            assertTrue(status.getHeight() - insets.top - insets.bottom >= wrapped,
                    "status height " + status.getHeight() + " clips wrapped text " + wrapped);
            return null;
        });
    }

    @Test
    void styledPopupRetainsHighContrastKeyboardAccessibilityAndUnavailableDisabling()
            throws Exception {
        onEdt(() -> {
            Object previous = UIManager.get("Theme.highContrast");
            UIManager.put("Theme.highContrast", Boolean.TRUE);
            try {
                FirstLaunchSplitButton split = new FirstLaunchSplitButton(GuiScale.DEFAULT,
                        () -> {}, key -> {}, () -> {});
                assertEquals(UIManager.getColor("MenuItem.background") == null
                                ? java.awt.Color.BLACK
                                : UIManager.getColor("MenuItem.background"),
                        split.popupMenu().getBackground());
                JButton arrow = split.optionsButton();
                Object binding = arrow.getInputMap(JComponent.WHEN_FOCUSED).get(
                        javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F4, 0));
                assertNotNull(binding);
                assertNotNull(arrow.getActionMap().get(binding));
                assertNotNull(split.popupMenu().getAccessibleContext().getAccessibleDescription());

                split.setOptions(QuickInstallTestData.snapshot("0.51.0"));
                assertEquals(2, split.popupMenu().getComponentCount(),
                        "Experimental is not offered until the player opts in");
                for (Component component : split.popupMenu().getComponents()) {
                    assertTrue(component.isEnabled());
                }
                assertThrows(IllegalArgumentException.class, () -> split.setOptions(
                        QuickInstallTestData.snapshot("0.51.0", "0.52.0")));
                split.setOptionsUnavailable("Offline fixture");
                assertEquals(3, split.popupMenu().getComponentCount());
                for (int index = 0; index < 2; index++) {
                    Component component = split.popupMenu().getComponent(index);
                    assertFalse(component.isEnabled());
                    assertTrue(((JMenuItem) component).getAccessibleContext()
                            .getAccessibleDescription().contains("Offline fixture"));
                }
                JMenuItem retry = (JMenuItem) split.popupMenu().getComponent(2);
                assertTrue(retry.isEnabled());
                assertTrue(retry.getAccessibleContext().getAccessibleDescription()
                        .contains("Offline fixture"));
            } finally {
                if (previous == null) UIManager.getDefaults().remove("Theme.highContrast");
                else UIManager.put("Theme.highContrast", previous);
            }
            return null;
        });
    }

    @Test
    @org.junit.jupiter.api.Tag("native-gui")
    void firstLaunchTransitionsToExistingManagedPresentationWithoutChangingRegistration()
            throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        Path registry = temp.resolve("registry.json");
        CountDownLatch metadataStarted = new CountDownLatch(1);
        CountDownLatch releaseMetadata = new CountDownLatch(1);
        LauncherServices services = new LauncherServices(registry) {
            @Override public org.megamek.launcher.channel.QuickInstallSnapshot
                    quickInstallSnapshot(boolean showExperimental) throws InterruptedException {
                metadataStarted.countDown();
                releaseMetadata.await();
                return QuickInstallTestData.offered(QuickInstallTestData.snapshot("0.51.0", "0.52.0"), showExperimental);
            }
        };
        LauncherFrame frame = onEdt(() -> new LauncherFrame(services));
        try {
            onEdt(() -> { frame.showWindow(); return null; });
            waitFor(() -> findComponent(frame, "firstLaunchPanel") != null);
            assertTrue(metadataStarted.await(5, TimeUnit.SECONDS));
            releaseMetadata.countDown();
            waitFor(() -> "Install latest MekHQ Core (0.51.0)".equals(
                    SwingTestSupport.spoken(find(frame, "downloadAndInstallButton"))));
            assertNull(onEdt(() -> findComponent(frame, "releaseChannelLabel")));
            onEdt(() -> {
                assertTrue(GuiScale.usableBounds(frame.getGraphicsConfiguration()).contains(frame.getBounds()));
                String expected = System.getProperty("mm.launcher.expectedDeviceScale");
                if (expected != null) {
                    assertEquals(Double.parseDouble(expected),
                            frame.getGraphicsConfiguration().getDefaultTransform().getScaleX(), 0.01);
                }
                return null;
            });
            assertFalse(Files.exists(registry));
            Path root = Files.createDirectory(temp.resolve("copy"));
            Files.createDirectories(root.resolve("data"));
            Files.createDirectories(root.resolve("lib"));
            Files.createDirectories(root.resolve("mmconf"));
            Manifest manifest = new Manifest();
            manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "megamek.MegaMek");
            try (JarOutputStream ignored = new JarOutputStream(
                    Files.newOutputStream(root.resolve("MegaMek.jar")), manifest)) {
            }
            var record = services.register("Test copy", root);
            byte[] before = Files.readAllBytes(registry);
            onEdt(() -> { frame.showWindow(); return null; });
            waitFor(() -> find(frame, "launch-megamek-button") != null);
            assertNull(onEdt(() -> findComponent(frame, "firstLaunchPanel")));
            JPanel managed = (JPanel) onEdt(
                    () -> findComponent(frame, "managedHomePanel"));
            Component artwork = onEdt(() -> findComponent(frame, "homeArtwork"));
            Component deck = onEdt(() -> findComponent(frame, "managedHomeDeckScroller"));
            assertNotNull(managed);
            assertNotNull(artwork);
            assertNotNull(deck);
            assertEquals("Launch MegaMek (unknown)", onEdt(() ->
                    SwingTestSupport.spoken(find(frame, "launch-megamek-button"))));
            assertNull(onEdt(() -> findComponent(frame, "releaseChannelLabel")));
            onEdt(() -> {
                frame.setSize(820, 560);
                frame.validate();
                assertEquals(0, artwork.getX());
                assertEquals(0, artwork.getY());
                assertEquals(managed.getWidth(), artwork.getWidth(),
                        "managed artwork is full width rather than a left rail");
                assertEquals(managed.getWidth(), deck.getWidth());
                assertEquals(artwork.getHeight(), deck.getY(),
                        "the dark control deck sits directly below the artwork");
                for (String action : List.of("launch-megamek-button",
                        "manageInstallationsButton", "settingsButton")) {
                    Component component = findComponent(frame, action);
                    Rectangle bounds = SwingUtilities.convertRectangle(component.getParent(),
                            component.getBounds(), managed);
                    assertTrue(new Rectangle(managed.getSize()).contains(bounds), action);
                }
                frame.setSize(680, 470);
                frame.validate();
                assertEquals(managed.getWidth(), artwork.getWidth());
                assertEquals(managed.getWidth(), deck.getWidth());
                for (String action : List.of("launch-megamek-button",
                        "manageInstallationsButton", "settingsButton")) {
                    Component component = findComponent(frame, action);
                    Rectangle bounds = SwingUtilities.convertRectangle(component.getParent(),
                            component.getBounds(), managed);
                    assertTrue(new Rectangle(managed.getSize()).contains(bounds),
                            action + " remains reachable in compact managed Home");
                }
                return null;
            });
            assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(registry)));
            JLabel status = (JLabel) onEdt(() -> findComponent(frame, "homeStatusLabel"));
            assertNull(status, "managed Home uses the single homeInformationMessage instead");
        } finally {
            releaseMetadata.countDown();
            onEdt(() -> {
                for (var window : frame.getOwnedWindows()) window.dispose();
                frame.dispose();
                return null;
            });
        }
    }

    @Test
    @org.junit.jupiter.api.Tag("native-gui")
    void sixChoiceLookupDisablesInstallSegmentsWithoutBlockingExistingImport()
            throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicInteger requests = new AtomicInteger();
        LauncherServices services = new LauncherServices(temp.resolve("metadata.json")) {
            @Override boolean showExperimental() {
                return true;
            }

            @Override public org.megamek.launcher.channel.QuickInstallSnapshot
                    quickInstallSnapshot(boolean showExperimental) throws InterruptedException {
                requests.incrementAndGet();
                started.countDown();
                try {
                    release.await();
                    return QuickInstallTestData.offered(QuickInstallTestData.snapshot("9.9.9", "9.10.0"), showExperimental);
                } catch (InterruptedException error) {
                    interrupted.set(true);
                    throw error;
                }
            }
        };
        LauncherFrame frame = onEdt(() -> new LauncherFrame(services));
        try {
            onEdt(() -> { frame.showWindow(); return null; });
            waitFor(() -> findComponent(frame, "firstLaunchPanel") != null);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertEquals("Install latest MekHQ Core (Loading…)", onEdt(() ->
                    SwingTestSupport.spoken(find(frame, "downloadAndInstallButton"))));
            assertFalse(onEdt(() -> find(frame, "downloadAndInstallButton").isEnabled()));
            assertFalse(onEdt(() -> find(frame, "downloadAndInstallButton").isFocusable()));
            assertFalse(onEdt(() -> find(frame, "downloadOptionsButton").isEnabled()));
            assertFalse(onEdt(() -> find(frame, "downloadOptionsButton").isFocusable()));
            assertTrue(onEdt(() -> find(frame, "useExistingCopyButton").isEnabled()));
            JLabel status = (JLabel) onEdt(() ->
                    findComponent(frame, "homeStatusLabel"));
            assertEquals("", onEdt(status::getText));
            assertTrue(onEdt(status::isVisible));
            SwingTestSupport.awaitSettled(frame);
            Rectangle actionsBefore = onEdt(() -> {
                frame.validate();
                return findComponent(frame, "firstLaunchActions").getBounds();
            });
            int centreBefore = onEdt(() -> centreOffset(findComponent(frame, "firstLaunchActions")));
            onEdt(() -> {
                find(frame, "downloadOptionsButton").doClick();
                return null;
            });
            FirstLaunchSplitButton split = (FirstLaunchSplitButton) onEdt(
                    () -> findComponent(frame, "firstLaunchSplitButton"));
            assertFalse(onEdt(() -> split.popupMenu().isVisible()));
            assertEquals(1, requests.get(), "menu opening must start zero new requests");
            for (Component component : split.popupMenu().getComponents()) {
                assertFalse(component.isEnabled());
            }
            assertFalse(interrupted.get());
            release.countDown();
            waitFor(() -> "Install latest MekHQ Core (9.9.9)".equals(
                    SwingTestSupport.spoken(find(frame, "downloadAndInstallButton"))));
            assertFalse(interrupted.get());
            assertTrue(onEdt(() -> find(frame, "downloadAndInstallButton").isEnabled()));
            assertTrue(onEdt(() -> find(frame, "downloadOptionsButton").isEnabled()));
            assertEquals("Install latest MekHQ Experimental (9.10.0)", onEdt(() ->
                    ((JMenuItem) split.popupMenu().getComponent(2)).getText()));
            assertEquals("", onEdt(status::getText));
            assertTrue(onEdt(status::isVisible));
            Rectangle actionsAfter = onEdt(() -> {
                frame.validate();
                return findComponent(frame, "firstLaunchActions").getBounds();
            });
            assertEquals(actionsBefore.y, actionsAfter.y,
                    "metadata completion must not move the action row vertically");
            assertEquals(actionsBefore.getSize(), actionsAfter.getSize());
            int centreAfter = onEdt(() -> centreOffset(findComponent(frame, "firstLaunchActions")));
            // The centred row may settle by up to 2 px on Linux and macOS, where the window lays out again late
            assertTrue(Math.abs(centreBefore - centreAfter) <= 4,
                    "metadata completion must not shift the action row beyond layout rounding: "
                            + centreBefore + " -> " + centreAfter);
            onEdt(() -> {
                split.closePopup();
                return null;
            });
        } finally {
            release.countDown();
            onEdt(() -> {
                for (var window : frame.getOwnedWindows()) window.dispose();
                frame.dispose();
                return null;
            });
        }
    }

    @Test
    @org.junit.jupiter.api.Tag("native-gui")
    void unavailableSnapshotDisablesInstallAndRetriesOnlyFromExplicitCommand() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        AtomicInteger requests = new AtomicInteger();
        LauncherServices services = new LauncherServices(temp.resolve("offline.json")) {
            @Override public org.megamek.launcher.channel.QuickInstallSnapshot
                    quickInstallSnapshot(boolean showExperimental) throws java.io.IOException {
                requests.incrementAndGet();
                throw new java.io.IOException("fixture offline");
            }
        };
        LauncherFrame frame = onEdt(() -> new LauncherFrame(services));
        try {
            onEdt(() -> { frame.showWindow(); return null; });
            waitFor(() -> {
                JMenuItem item = menuItem(frame, "latestMegaMekCoreMenuItem");
                return item != null && item.getText().endsWith("(Unavailable)");
            });
            assertEquals("Install latest MekHQ Core (Unavailable)", onEdt(() ->
                    SwingTestSupport.spoken(find(frame, "downloadAndInstallButton"))));
            assertFalse(onEdt(() -> find(frame, "downloadAndInstallButton").isEnabled()));
            FirstLaunchSplitButton split = (FirstLaunchSplitButton) onEdt(
                    () -> findComponent(frame, "firstLaunchSplitButton"));
            assertEquals(3, split.popupMenu().getComponentCount());
            for (int index = 0; index < 2; index++) {
                Component component = split.popupMenu().getComponent(index);
                assertFalse(component.isEnabled());
                assertTrue(((JMenuItem) component).getText().endsWith("(Unavailable)"));
            }
            JMenuItem retry = (JMenuItem) split.popupMenu().getComponent(2);
            assertEquals("Retry version check", retry.getText());
            assertTrue(retry.isEnabled());
            onEdt(() -> {
                find(frame, "downloadOptionsButton").doClick();
                return null;
            });
            assertEquals(1, requests.get(),
                    "first opening only shows unavailable rows");
            onEdt(() -> {
                retry.doClick();
                return null;
            });
            waitFor(() -> requests.get() == 2);
            assertFalse(Files.exists(temp.resolve("offline.json")));
        } finally {
            onEdt(() -> {
                for (var window : frame.getOwnedWindows()) window.dispose();
                frame.dispose();
                return null;
            });
        }
    }

    @Test
    @org.junit.jupiter.api.Tag("native-gui")
    void failedPartialRefreshRetainsExperimentalChoicesAndAllowsASuccessfulRetry() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        for (String failure : List.of("exception", "null", "interrupted")) {
            AtomicInteger requests = new AtomicInteger();
            LauncherServices services = new LauncherServices(temp.resolve(failure + ".json")) {
                @Override boolean showExperimental() {
                    return true;
                }

                @Override public org.megamek.launcher.channel.QuickInstallSnapshot
                        quickInstallSnapshot(boolean showExperimental) throws java.io.IOException, InterruptedException {
                    int attempt = requests.incrementAndGet();
                    if (attempt == 1) return QuickInstallTestData.experimentalOnly("0.51.01");
                    if (attempt == 2) {
                        return switch (failure) {
                            case "null" -> null;
                            case "interrupted" -> throw new InterruptedException("fixture interrupted");
                            default -> throw new java.io.IOException("fixture refresh offline");
                        };
                    }
                    return QuickInstallTestData.offered(QuickInstallTestData.snapshot("0.51.02", "0.51.03"), showExperimental);
                }
            };
            LauncherFrame frame = onEdt(() -> new LauncherFrame(services));
            try {
                onEdt(() -> { frame.showWindow(); return null; });
                waitFor(() -> {
                    JMenuItem experimental = menuItem(frame, "latestMekHQExperimentalMenuItem");
                    return experimental != null && experimental.isEnabled();
                });
                String capturedLabel = onEdt(() ->
                        menuItem(frame, "latestMekHQExperimentalMenuItem").getText());
                onEdt(() -> {
                    menuItem(frame, "retryQuickInstallMetadataMenuItem").doClick();
                    return null;
                });
                waitFor(() -> ((JLabel) findComponent(frame, "homeStatusLabel"))
                        .getText().contains("Version refresh failed"));
                assertEquals(2, requests.get());
                assertFalse(onEdt(() -> find(frame, "downloadAndInstallButton").isEnabled()));
                assertEquals(capturedLabel, onEdt(() ->
                        menuItem(frame, "latestMekHQExperimentalMenuItem").getText()));
                for (OfficialRepository repository : OfficialRepository.values()) {
                    assertTrue(onEdt(() -> menuItem(frame,
                            "latest" + repository.productName() + "ExperimentalMenuItem").isEnabled()));
                }
                assertNotNull(onEdt(() -> ((JLabel) findComponent(frame, "homeStatusLabel"))
                        .getToolTipText()));
                assertTrue(onEdt(() -> menuItem(frame, "retryQuickInstallMetadataMenuItem").isEnabled()));
                onEdt(() -> {
                    menuItem(frame, "retryQuickInstallMetadataMenuItem").doClick();
                    return null;
                });
                waitFor(() -> find(frame, "downloadAndInstallButton").isEnabled());
                assertEquals(3, requests.get());
                assertEquals("Install latest MekHQ Core (0.51.02)", onEdt(() ->
                        SwingTestSupport.spoken(find(frame, "downloadAndInstallButton"))));
                assertEquals("Install latest MekHQ Experimental (0.51.03)", onEdt(() ->
                        menuItem(frame, "latestMekHQExperimentalMenuItem").getText()));
                assertEquals("", onEdt(() -> ((JLabel) findComponent(frame, "homeStatusLabel")).getText()));
                assertNull(onEdt(() -> ((JLabel) findComponent(frame, "homeStatusLabel")).getToolTipText()));
                assertFalse(Files.exists(temp.resolve(failure + ".json")));
            } finally {
                onEdt(() -> {
                    for (var window : frame.getOwnedWindows()) window.dispose();
                    frame.dispose();
                    return null;
                });
            }
        }
    }

    @Test
    @org.junit.jupiter.api.Tag("native-gui")
    void reloadedFirstLaunchReusesTheInFlightSessionSnapshot() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch holdFirst = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        LauncherServices services = new LauncherServices(temp.resolve("stale.json")) {
            @Override public org.megamek.launcher.channel.QuickInstallSnapshot
                    quickInstallSnapshot(boolean showExperimental) throws InterruptedException {
                requests.incrementAndGet();
                firstStarted.countDown();
                holdFirst.await();
                return QuickInstallTestData.offered(QuickInstallTestData.snapshot("1.0.0", "1.1.0"), showExperimental);
            }
        };
        LauncherFrame frame = onEdt(() -> new LauncherFrame(services));
        try {
            onEdt(() -> { frame.showWindow(); return null; });
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            onEdt(() -> { frame.showWindow(); return null; });
            waitFor(() -> find(frame, "downloadAndInstallButton") != null);
            assertEquals(1, requests.get());
            holdFirst.countDown();
            waitFor(() -> "Install latest MekHQ Core (1.0.0)".equals(
                    SwingTestSupport.spoken(find(frame, "downloadAndInstallButton"))));
            assertEquals("Install latest MekHQ Core (1.0.0)", onEdt(() ->
                    SwingTestSupport.spoken(find(frame, "downloadAndInstallButton"))));
            assertEquals(1, requests.get());
        } finally {
            holdFirst.countDown();
            onEdt(() -> {
                for (var window : frame.getOwnedWindows()) window.dispose();
                frame.dispose();
                return null;
            });
        }
    }

    private static FirstLaunchPanel panel(BufferedImage image, GuiScale scale, List<String> actions) {
        FirstLaunchSplitButton download = new FirstLaunchSplitButton(scale,
                () -> actions.add("downloadAndInstallButton"),
                key -> actions.add(actionName(key)), () -> {}, true);
        JButton existing = new FirstLaunchButton("Use existing installation",
                "useExistingCopyButton", false, scale);
        existing.addActionListener(event -> actions.add(existing.getName()));
        return new FirstLaunchPanel(image, scale, download, existing, new JLabel(""));
    }

    @Test
    void experimentalOnlyBootstrapEnablesExperimentalChoicesWithoutChangingCoreDefault() throws Exception {
        onEdt(() -> {
            List<QuickInstallOption.Key> selected = new ArrayList<>();
            AtomicInteger retries = new AtomicInteger();
            FirstLaunchSplitButton split = new FirstLaunchSplitButton(GuiScale.DEFAULT,
                    () -> { throw new AssertionError("unavailable Core must not install"); },
                    selected::add, retries::incrementAndGet, true);
            split.setOptions(QuickInstallTestData.experimentalOnly("0.51.01"));
            assertFalse(split.primaryButton().isEnabled());
            assertTrue(split.optionsButton().isEnabled());
            assertTrue(split.primaryButton().getToolTipText().contains("Core"));
            for (Component component : split.popupMenu().getComponents()) {
                JMenuItem item = (JMenuItem) component;
                if (item.getName().contains("Experimental")) {
                    assertTrue(item.isEnabled());
                    item.doClick();
                } else if (item.getName().equals("retryQuickInstallMetadataMenuItem")) {
                    item.doClick();
                } else assertFalse(item.isEnabled());
            }
            assertEquals(3, selected.size());
            assertTrue(selected.stream().allMatch(key -> key.channel() == FollowChannel.EXPERIMENTAL));
            assertEquals(1, retries.get());
            return null;
        });
    }

    private static String actionName(QuickInstallOption.Key key) {
        return "latest" + key.repository().productName() + key.channel() + "MenuItem";
    }

    private static void collectLabels(Container root, List<String> labels) {
        for (Component child : root.getComponents()) {
            if (child instanceof JLabel label && label.getText() != null) labels.add(label.getText());
            if (child instanceof Container container) collectLabels(container, labels);
        }
    }

    private static BufferedImage render(FirstLaunchPanel panel, int width, int height, double density) {
        panel.setSize(width, height);
        layout(panel);
        BufferedImage rendered = new BufferedImage((int) Math.round(width * density),
                (int) Math.round(height * density), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rendered.createGraphics();
        try {
            graphics.scale(density, density);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            panel.printAll(graphics);
        } finally {
            graphics.dispose();
        }
        return rendered;
    }

    private static void assertActionsWithinPanel(FirstLaunchPanel panel) {
        for (String name : List.of("downloadAndInstallButton", "downloadOptionsButton",
                "useExistingCopyButton")) {
            JButton button = find(panel, name);
            assertNotNull(button, name);
            Rectangle bounds = SwingUtilities.convertRectangle(button.getParent(),
                    button.getBounds(), panel);
            assertTrue(bounds.width > 0 && bounds.height > 0, name + " must have space");
            assertTrue(new Rectangle(panel.getSize()).contains(bounds), name + ": " + bounds);
            if (button.getText() != null && !button.getText().isEmpty()) {
                int textWidth = button.getFontMetrics(button.getFont())
                        .stringWidth(button.getText());
                assertTrue(textWidth + button.getInsets().left + button.getInsets().right
                                <= bounds.width,
                        name + " text must not be clipped");
            }
        }
    }

    private static void assertActionGroupCentered(FirstLaunchPanel panel) {
        Component actions = findComponent(panel, "firstLaunchActions");
        Component scroller = findComponent(panel, "firstLaunchControlsScroller");
        Rectangle actionsBounds = SwingUtilities.convertRectangle(actions.getParent(),
                actions.getBounds(), panel);
        Rectangle deckBounds = SwingUtilities.convertRectangle(scroller.getParent(),
                scroller.getBounds(), panel);
        int groupCenter = actionsBounds.y + actionsBounds.height / 2;
        int deckCenter = deckBounds.y + deckBounds.height / 2;
        assertTrue(Math.abs(groupCenter - deckCenter) <= 50,
                "title/action group should be centered in the control deck: " + groupCenter);
    }

    private static void invalidateTree(Container parent) {
        parent.invalidate();
        for (Component child : parent.getComponents()) {
            if (child instanceof Container container) invalidateTree(container);
        }
    }

    private static void layout(Container parent) {
        parent.doLayout();
        for (Component child : parent.getComponents()) {
            if (child instanceof Container container) layout(container);
        }
    }

    private static void saveReviewImage(String name, BufferedImage image) throws Exception {
        String directory = System.getenv("MM_LAUNCHER_REVIEW_IMAGES");
        if (directory != null) {
            Path path = Path.of(directory);
            Files.createDirectories(path);
            ImageIO.write(image, "PNG", path.resolve(name).toFile());
        }
    }

    private static JButton find(Container root, String name) {
        Component found = findComponent(root, name);
        return found instanceof JButton button ? button : null;
    }

    private static JMenuItem menuItem(Container root, String name) {
        Component split = findComponent(root, "firstLaunchSplitButton");
        if (split instanceof FirstLaunchSplitButton button) {
            for (Component component : button.popupMenu().getComponents()) {
                if (name.equals(component.getName()) && component instanceof JMenuItem item) {
                    return item;
                }
            }
        }
        return null;
    }

    /** Twice the distance of {@code component}'s centre from its parent's centre. */
    private static int centreOffset(Component component) {
        return 2 * component.getX() + component.getWidth() - component.getParent().getWidth();
    }

    private static Component findComponent(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container container) {
                Component found = findComponent(container, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void waitFor(Callable<Boolean> condition) throws Exception {
        SwingTestSupport.awaitCondition("home presentation", condition);
    }

    private static <T> T onEdt(Callable<T> operation) throws Exception {
        return SwingTestSupport.onEdt(operation);
    }
}
