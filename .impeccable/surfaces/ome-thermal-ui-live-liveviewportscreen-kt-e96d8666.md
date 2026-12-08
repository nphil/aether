---
version: 1
slug: "ome-thermal-ui-live-liveviewportscreen-kt-e96d8666"
primary_target: "android/app/src/main/java/net/nateshome/thermal/ui/live/LiveViewportScreen.kt"
related_targets: []
---

# Live Thermal Instrument Viewport

Mode: Operate

## Scope
Primary live thermal imaging workspace (`LiveViewportScreen.kt`) with tablet landscape split (hero viewport + collapsible inspector rail) and responsive portrait/phone bottom-sheet inspector, preserving continuous USB/Vulkan/NPU/CameraX streaming without interruption on rotation.

## Direction contract

THESIS: Every control orbits the live 14-bit thermal feed; unlike consumer camera apps that bury imagery under chrome, Aether dedicates >75% of the tablet viewport to an optically neutral calibrated canvas paired with tactile precision controls.

OWN-WORLD: Calibrated obsidian-matte canvas frame (`#07080A`) surrounded by Material 3 Expressive adaptive surfaces — supporting Material You dynamic schemes plus 20 custom 6-seed Dark & 20 Light palettes — with `tabular-nums` (`tnum`) numeric readouts and 48dp+ tactile controls.

STORY: Connect the R-T256 over USB-C (auto-attached with Root/LSPosed) or preview offline in realistic Demo Mode; see instant Vulkan MFSR + Hexagon HTP 2x AI upscaled imagery with rear-camera MSX edges, drag spots/lines/boxes for 25 Hz delta-T analytics, adjust continuous span/level right beside the feed, and capture lossless radiometric JPEGs.

FIRST VIEWPORT: True immersive edge-to-edge fullscreen (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`, no persistent NavigationRail or system bars) -> Hero calibrated `4:3` thermal canvas filling ~85%+ of the display in `#07080A` matte bezel with slim top telemetry bar (no overlap even at 1.3x scale) and aligned interactive Colorbar -> Ergonomic right-thumb camera strip (Themes/Settings, live Gallery thumbnail beside Capture shutter, Freeze, NUC, Gain, Torch, MSX, and Look/Measure/Radiometry drawer triggers) -> On-demand slide-out Inspector Drawer (collapsed by default, with Pin button for optional bench side-by-side mode).

FORM: seed: none (pinned) — "user pinned Material 3 Expressive + Material You + 20 Dark / 20 Light custom palettes + video-hero Operate HUD on Xiaomi Pad 8 Pro"

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance
