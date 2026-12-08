# Aether Design System (`DESIGN.md`)

> Derived directly from verified implementation files: [Palettes.kt](file:///data/home/ThermalCam/android/app/src/main/java/net/nateshome/thermal/ui/theme/Palettes.kt), [Theme.kt](file:///data/home/ThermalCam/android/app/src/main/java/net/nateshome/thermal/ui/theme/Theme.kt), [Type.kt](file:///data/home/ThermalCam/android/app/src/main/java/net/nateshome/thermal/ui/theme/Type.kt), [Shapes.kt](file:///data/home/ThermalCam/android/app/src/main/java/net/nateshome/thermal/ui/theme/Shapes.kt), and [LiveViewportScreen.kt](file:///data/home/ThermalCam/android/app/src/main/java/net/nateshome/thermal/ui/live/LiveViewportScreen.kt).

---

## 1. Visual Philosophy & Spatial Hierarchy

- **Operating Mode (`Operate`):** Precision optical instrument shell tuned for field inspection, PCB thermal debugging, and low-light hardware operation on large Android tablets (`3200x2136` @ `144 Hz`) and phones.
- **Camera-First Immersive Fullscreen:** Uses Android `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` edge-to-edge fullscreen without persistent navigation sidebars or docked chrome stealing viewfinder space. Swiping from top or bottom reveals transparent system bars cleanly.
- **Matte Optical Bezel (`#07080A`):** Surrounding the `4:3` calibrated thermal canvas (`LocalThermalBezelColor`), `#07080A` prevents chromatic adaptation error when inspecting radiometric LUTs regardless of whether the user runs a Light or Dark UI theme.

---

## 2. Color System — Material You + 40 Custom Schemes

Aether supports:
1. **Material You Dynamic Color** (`dynamicDarkColorScheme` / `dynamicLightColorScheme` on Android 12+).
2. **40 Hand-Tuned Schemes** generated from 20 palette families × 2 brightness modes (`dark` & `light`), each derived consistently from 6 semantic seeds (`primary`, `secondary`, `tertiary`, `background`, `backdropA`, `backdropB`) and verified at build time via [PalettesContrastTest.kt](file:///data/home/ThermalCam/android/app/src/test/java/net/nateshome/thermal/PalettesContrastTest.kt) to guarantee **>= 4.5:1 WCAG AA contrast** across `onSurface/surface`, `onPrimary/primary`, `primary/surface`, `onSurfaceVariant/surfaceContainerHigh`, and `onPrimaryContainer/primaryContainer`.

### Default Precision Theme — `obsidian` ("Obsidian Slate")

| Role | Dark Hex | Light Hex | Purpose |
|---|---|---|---|
| `background` / `surface` | `#0E1116` | `#F4F6F9` | Primary workspace backdrop |
| `surfaceContainer` | `#1B1E23` | `#EBECEF` | Inspector drawer & strip chrome |
| `surfaceContainerHigh` | `#23262B` | `#E3E5E9` | Control cards & settings groups |
| `primary` | `#FF9852` | `#C24D0E` | Primary shutter, active pills, sliders |
| `secondary` | `#6EC8FF` | `#0E639C` | Cold markers & secondary toggles |
| `tertiary` | `#E5C07B` | `#8C5A00` | Warm highlights & badges |
| Matte Thermal Bezel | `#07080A` | `#07080A` | Optical calibration frame |

### Full 20-Palette Spectrum Catalog
`obsidian`, `ironbow`, `nord`, `catppuccin`, `tokyo`, `gruvbox`, `dracula`, `rosepine`, `solarized`, `everforest`, `kanagawa`, `monokai`, `ayu`, `onedark`, `cobalt`, `copper`, `emerald`, `crimson`, `amethyst`, `sandstone`.

---

## 3. Typography & Tabular Numerals

- **Font Stack:** Android system `FontFamily.SansSerif` with expressive weight hierarchy (`SemiBold` headings/titles, `Normal` body copy, `Medium` labels).
- **`ThermalNumericStyle`:** `13.sp`, `SemiBold`, **`fontFeatureSettings = "tnum"`** (`tabular-nums`) enforced on every live FPS counter, temperature probe pill, colorbar limit, NPU latency (`ms`), and histogram scale so live updating values never jitter horizontally.
- **Line & Width Restraint:** Inspector labels apply `maxLines = 1, overflow = TextOverflow.Ellipsis` alongside `softWrap = false` numeric readouts so accessibility scaling up to `1.3x` never wraps units vertically.

---

## 4. Layout Grid, Touch Targets & Surfaces

- **Shape Scale (`Shapes.kt`):** `extraSmall = 6.dp` (pills), `small = 10.dp` (telemetry pills & colormap tiles), `medium = 14.dp` (canvas frame), `large = 20.dp` (cards/drawers), `extraLarge = 28.dp` (bottom sheets).
- **Minimum Touch Targets:** `48.dp` across all camera strip buttons, Colorbar Auto/Lock control, ROI Placement chips, and icon actions; `62.dp` primary Capture Shutter.
- **Expanded Tablet Landscape (`>= 720.dp`):** Fullscreen `4:3` viewfinder + aligned `84.dp` ColorbarRail + `120.dp` right-thumb camera strip (`Themes`, `Settings`, `Capture`, live `Gallery` thumbnail, `Freeze`, `NUC`, `Gain 120°/400°`, `Torch`, `MSX`, and `Look` / `Measure` / `Radiom.` triggers) + on-demand `356.dp` slide-out Inspector Drawer (optional Pin toggle -> `348.dp` side-by-side bench mode).
- **Compact Portrait Phone (`< 720.dp`):** Top compact telemetry + Themes/Settings icons -> full-width `4:3` viewfinder + ColorbarRail -> bottom camera bar + Material 3 `ModalBottomSheet` inspector.
