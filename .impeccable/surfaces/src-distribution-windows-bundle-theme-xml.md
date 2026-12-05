---
version: 1
slug: "src-distribution-windows-bundle-theme-xml"
primary_target: "src/distribution/windows/bundle/theme.xml"
related_targets: ["src/distribution/windows/bundle/theme.wxl"]
---

Scope: the Windows setup window (WixStdBA theme): Help, Loading, Install, Progress, Modify, Success, Failure. Mode: Operate. Primary audience: first-time players installing the launcher; self-updates run /passive and show Progress only.

Constraints: thmutil draws only solid-colour labels, images, image buttons, a stretched progress image and hypertext; no text over images, no embedded fonts (Bahnschrift display, Segoe UI body), colours are BGR, no animation.

## Direction contract

THESIS: A calm two-column setup: one tall slice of MegaMek suite art carries the mood, the right column carries a single clear task. Refuses the stock wizard of banner, body text and grey buttons.

OWN-WORLD: The launcher's dark tokens: base #0E1314, cream inverse primary button, mint #82E2CE only for the accent edge, overline, focus and progress; danger #F2777A on failure. Corner-ticked frame around the one decision (install folder). Upper-case Bahnschrift display.

STORY: The player sees which program family this is, where it will install, and presses INSTALL; progress, success and failure keep the same frame so the result is obvious.

FIRST VIEWPORT: 900x480 client. Art strip 0-340 with a 2px accent edge (danger on failure; each page uses different suite art). Right column at x 384: overline with version, MEGAMEK LAUNCHER title, page header, framed folder block with CHANGE..., shortcut checkbox, CANCEL and INSTALL bottom-right.

FORM: Refined split, option 3 of 3 dealt; seed:0d5c03889213d84d. Approved comp: .impeccable/mocks/decision/split.png

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance
