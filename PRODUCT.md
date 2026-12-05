# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

The launcher is a Java Swing desktop app for Windows, Linux and macOS; its Windows setup `.exe`
is a WiX 7 Burn bundle whose screens are a WiX standard bootstrapper theme
(`src/distribution/windows/bundle/theme.xml`). Neither is a browser surface; `web` is the closest
schema value, and design work targets those two toolkits.

## Users

BattleTech fans who play with the MegaMek suite (MegaMek, MegaMekLab and MekHQ), from first-time
players to long-time users, with a wide range of technical comfort. On Windows they meet the full
setup once, when they first install the launcher; first-time installers come first. Afterwards the
launcher updates itself by running setup with `/passive`, so returning users see only its progress
screen.

## Product Purpose

The MegaMek Launcher installs, updates and launches the MegaMek suite and its bundled Java, so
players don't manage Java or archives by hand. Setup succeeds when a player gets the launcher
installed, in a folder that is safe to own, and running, without doubt about what happened.

## Positioning

The official, free launcher for the MegaMek suite, built by the same volunteer team, and the one
place that installs and keeps every suite program current.

## Operating Context

- Setup is downloaded from GitHub releases and run once; self-updates rerun it unattended.
- It installs per user (no administrator prompt) into a "MegaMek Launcher" folder that must be new or
  empty, because updates and uninstall may remove what is in it.
- It can create a desktop shortcut and launch the launcher when it finishes.

## Capabilities and Constraints

- Screens are limited to what the WiX standard bootstrapper theme engine draws: images, labels,
  image buttons, checkboxes, hypertext and a progress bar, at fixed logical positions. No
  animation, no embedded fonts (Windows system fonts only), and themed checkboxes draw their own
  caption in black.
- Pages: Install (folder choice and desktop-shortcut option), Progress, Modify (repair or
  uninstall), Success, Failure, Help and Files in use.
- The text lives in `theme.wxl` so it can be translated.

## Brand Commitments

- The installer follows the launcher's dark design language: the design tokens in
  `src/main/resources/org/megamek/launcher/design/design-tokens.json` (surfaces, cream primary
  face, mint accent for focus, progress and links, corner-tick frames). It must not name or
  reference any private or unreleased project that design language comes from.
- Game-mode voice and case: short framing labels such as headers and buttons are upper case, with
  light game flavor ("READY TO DEPLOY", "MISSION COMPLETE", "Commander"); body text stays sentence
  case and plain.
- MegaMek is a non-profit, volunteer, GPL project with no income under Microsoft's Game Content
  Usage Rules.

## Evidence on Hand

- Art the installer may use: MegaMek imagery only, such as the MegaMek, MegaMekLab and MekHQ splash,
  start and loading screens (`megamek/data/images/misc/megamek_splash_*.png`,
  `MekHQ Load_*.png`, `MekHQ Start_*.png`, `mml_start_*.jpg`, `mml_load_*.jpg`, `mml-logo.png`) and
  `artwork/MekHQ_Load_spooky_uhd.webp`. The setup exe's art comes from `artwork/setup/`, which
  holds cut-down copies of those splash screens.
- Nothing official from BattleTech may be used: no BattleTech logos, art or other trademarked
  material.

## Product Principles

1. First-time install is the moment that matters; make it confident and quick.
2. The launcher's look and the installer's look are one family.
3. Never risk a player's files: be explicit about where things go.
4. Flavor in the framing, clarity in the content.
