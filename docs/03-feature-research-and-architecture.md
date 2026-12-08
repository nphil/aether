# 03 — Competitive Research, Xiaomi Pad 8 Pro Hardware Audit & Native App Architecture

> **REA Evidence Standard:** Tablet hardware facts below are directly observed from `dumpsys` and `/vendor/lib64` on the connected Xiaomi Pad 8 Pro (`25091RP04G`, `piano`, `SM8750P`, Android 16 / SDK 36). Design references are cited directly from [Homelabber](file:///data/home/Homelabber/app/android/gradle/libs.versions.toml), [Lucent](file:///data/home/lucent-ha/src/tokens/tokens-css.ts), and [Impeccable](file:///data/home/.agents/skills/impeccable/reference/operate.md). Competitive feature summaries reflect online research performed during Phase 1.

---

## 1. Competitive Landscape & Feature Backlog (P0 / P1 / P2)

### 1.1 Market Comparison Summary
| Platform / App | Standout Strengths to Adopt | Critical Pain Points to Avoid |
|---|---|---|
| **FLIR Mobile / Thermal Studio** | **MSX** visible-edge embossing, **VividIR** multi-frame super-resolution, **1-Touch Level/Span** tap-to-auto-range ROI, standardized radiometric JPEG (`APP1 FLIR FFF` / embedded raw PNG) | Heavy subscription/cloud lock-in; slower report export on field hardware |
| **Hikmicro Viewer / SuperIR** | Live GPU/NPU **SuperIR** sharpening (toggleable real-time + post-capture), fast gallery re-analysis, clean Spot/Line/Box delta-T callouts | Over-sharpened halos if AI boost isn't blendable |
| **Topdon TopInfrared / Thermal Master** | Smooth **isotherm threshold overlays** (above / below / interval color isolation), quick PC/PCB trace inspection presets, dual-range auto-hinting | Cluttered industrial toolbars, modal orientation locks, proprietary image formats |
| **Seek Thermal / Guide MobIR / Fluke iSee** | Minimalist thumb-reachable "Operate" HUD (Seek), post-capture ROI placement & re-parameterization (MobIR), field-ready PDF inspection reports & thermal alerts (Fluke) | Entry feature paywalls, janky Android USB permission crashes, untranslated strings, 3–6 Hz readout lag |

### 1.2 Prioritized Feature Roadmap

#### **P0 — Core Precision Instrument (Launch MVP)**
- **Zero-Jank USB-C Driver & Frame Streamer:** Async multi-URB `usbfs` (`USBDEVFS_SUBMITURB`) ring buffer claiming `04b4:000a` IF0 Alt1 cleanly — locked **25.00 Hz** thermal delivery with **zero frame clones**.
- **GPU Radiometry & True Physics Engine:** Vulkan compute shader pipeline reading `k_table` (`0x8081`) + closed-shutter `B`-table + `Row 192..194` calibration floats:
  - Per-pixel continuous 32-bit float radiometry every frame (25 Hz, NOT `frame & 7`!).
  - Physics-accurate $\tau(d, T_{\text{air}}, \text{RH})$ transmittance + per-ROI **independent emissivity** ($\varepsilon$), reflected temperature ($T_{\text{refl}}$), air temperature ($T_{\text{air}}$), humidity, and distance.
- **Professional Thermal Imaging Controls:**
  - **Auto-Range + Manual Level/Span** with gesture drag (`vertical = level`, `pinch/span-bar = width`) + **1-Touch ROI Auto-Span** (tap any region to optimize contrast for that object).
  - **Custom 16-bit GPU Colormaps** (Ironbow, Inferno, White Hot, Black Hot, Rainbow Hi, Medical, Arctic/IceFire, Copper, Lava + user LUTs) rendered natively without 8-bit quantization banding.
  - **Live Isotherm Engine:** Above, Below, Interval, and Dual-Band highlight with animated micro-contouring or LUT punch-through.
  - **Unlimited Multi-ROI Analytics:** Draggable Spots (`P1..Pn`), Profile Lines (`L1..Ln` with live temperature cross-section chart), Rectangles & Circles (`R1..Rn`, `C1..Cn` with min/max/avg/std-dev + $\Delta T$ comparison chip between any two markers).
- **Tablet & Phone Adaptive "Operate" HUD (120/144 Hz):** Unified portrait + landscape responsiveness (no forced orientation flips!).
- **Lossless Radiometric Photo + H.265/MP4 Video Recording:** Saves standard viewing JPEG **with embedded full 14-bit raw/NUC frame + K-table + calibration parameters** so saved images can be re-leveled, re-paletted, re-emissivity'd, and re-analyzed later.

#### **P1 — Tablet Superpowers (Xiaomi Pad 8 Pro GPU/NPU & Multi-Sensor)**
- **NPU / GPU Live 2x Super-Resolution (`384x288` or `512x384`):** Run an improved clean-room ESPCN/DepthToSpace SR model on Hexagon NPU (**QNN HTP v79** / LiteRT) or Vulkan FP16 compute with real-time blend slider (`0%–100%`) so edges crisp up cleanly without synthetic hallucinations.
- **MSX / Visible-Thermal Edge Fusion + PiP:** Live `CameraX` (`4080x3060` 4:3 rear camera, `63.5° x 49.8°` FOV) synchronized to a Vulkan Sobel/Laplacian high-pass kernel embossed onto thermal luminosity, with interactive **parallax X/Y + zoom calibration slider** saved per focus distance (`0.3m`, `1m`, `3m+`).
- **Live Radiometric Waveform / Histogram & Temporal Charting:** 120 fps Jetpack Compose histogram beside temperature range bar + live min/max/center strip-chart recorder (`CSV` + interactive scrub) for electronics PCB thermals and battery load tests.
- **Pro PDF Inspection Report Builder:** Clean Material 3 report composer embedding radiometric frame, visible reference photo, ROI table (`Min/Max/Avg/Delta`), environment metadata, and technician notes.

#### **P2 — Field & Research Extensions**
- **Timelapse & Anomaly Trigger Recording:** Record long-duration PCB burn-in or HVAC runs; auto-record video when any ROI crosses $T_{\text{thresh}}$ or slope $dT/dt$.
- **Smart FPA-Drift Shutter Guard:** Predict shutter NUC necessity from `Row 192[1]` ($T_{\text{FPA}}$ drift rate), display a subtle 1-second countdown pill before shutter click, and allow shutter Lock during short high-precision measurements.
- **USB-C External Monitor / Split-Screen Presentation & iPhone Companion (`ExternalAccessory`):** Exact shared `libthermalcore` C++ core + Metal shader parity for future iPhone 15/16/17 port.

---

## 2. Xiaomi Pad 8 Pro (`piano`) Hardware Audit & Build Verification (Observed)

| Subsystem | Observed Hardware Specification | App Exploitation Strategy |
|---|---|---|
| **SoC & NPU** | Qualcomm **SM8750P** (Snapdragon 8 Elite); `/vendor/lib64/libQnnHtp.so`, `libQnnHtpV79Stub.so`, `libQnnGpu.so`, `libQnnHtpPrepare.so` | Delegate clean-room INT8/FP16 2x thermal SR & edge-denoise models via **LiteRT + QNN HTP v79** off the GPU/CPU critical path |
| **GPU & Compute** | Adreno 830 (`/vendor/lib64/hw/vulkan.adreno.so`, `libOpenCL_adreno.so`, `libGLESv2_adreno.so`, Pre-release Game Driver `com.qualcomm.qti.gpudrivers.sun.api35`) | Pure **Vulkan 1.3 Compute Pipeline** (2-point NUC -> destripe -> temporal IIR -> bilateral/Gaussian DDE -> 32-bit float colormap/isotherm -> `AHardwareBuffer` swapchain), offloading all `libbasicAL`/`libirOpencl` work to GPU |
| **Display Panel** | `3200 x 2136` landscape (`2136 x 3200` portrait), 440/377 dpi, HDR10/HLG/Dolby (`maxLuminance=1000 nits`), modes **`144.00 Hz` / `120.00 Hz` / `90.00 Hz`** | Set `WindowManager.LayoutParams.preferredRefreshRate` to max supported (`144 Hz` or `120 Hz`, matching Homelabber `MainActivity.preferHighestRefreshRate()`) and request `Surface.setFrameRate` / choreographer alignment cleanly |
| **Rear Camera** | Back `4.22 mm f/1.8`, `5.222 x 3.917 mm`, `4080 x 3060` (**exact 4:3**), `HFOV = 63.5°`, `VFOV = 49.8°`, `10/15/24/25/30 fps` AE ranges | Native 4:3 aspect matches R-T256 `256x192`; `~1.15x–1.3x` center crop aligns rear camera FOV to thermal optics for GPU MSX edge fusion + optical PiP (`25/30 fps` matched!) |
| **USB Host** | USB 2.0 High-Speed (`480 Mbps`, `500 mA` port budget) | Thermal stream needs only `~2.51 MB/s` (`~5%` USB 2.0 HS bandwidth). Async queued `USBDEVFS_SUBMITURB` ring guarantees 0 dropped packets |

### Build Environment Verification
- **Local Machine (`/data/home/.cache/android-sdk`):** `build-tools` `35.0.0` / `36.0.0` / `37.0.0`, `cmake 3.22.1`, `ndk 28.2.13676358`, `platforms` `android-36`, `android-37.0`, `android-37.2`, and `jdk21` (`/data/home/toolchains/jdk21`). Cross-compilation verified (`aarch64-linux-android35-clang` built `rt256_probe` cleanly).
- **Cody Proxmox Worker (`x86_64`, 16 cores):** Has `cmake`, `ninja`, `python3`, and `/data/home/toolchains/jdk21/bin/java` (`OpenJDK 21.0.13`), while `/data/home/.cache/android-sdk` is not present on the Proxmox worker by default. Phase 2 Gradle/NDK builds will target local SDK paths or bundle required SDK/NDK flags explicitly when dispatching heavy Gradle/CMake builds.

---

## 3. Native High-Performance 120/144 Hz Architecture

### 3.1 Threading & Zero-Copy Pipeline
```
  [USB Host 04b4:000a EP 0x82]
         | (6 in-flight async USBDEVFS_SUBMITURB 14,348B URBs; dedicated RT thread)
         v
  [Lock-Free SPSC Ring Buffer -> libthermalcore (C++20)]
     |-- Strips 12B headers, parses Row 192..194 telemetry + frame ms clock
     |-- Shutter detection / B-frame accumulation (settled plateau frames 18..21)
         |
         +--> [Vulkan 1.3 Compute Graph] (target < 2 ms per 256x192 frame on Adreno 830 — estimated, to be profiled in Phase 2)
         |      1. NUC + Dead-Pixel Heal (K==0 neighbor inpainting) + Column Destripe
         |      2. Temporal IIR (motion-aware edge-preserving weights -> cut RMS ~2x)
         |      3. Bilateral Base + Gaussian Detail Layer (BFG-DDE in FP16/FP32)
         |      4. Radiometric LUT / Emissivity Map -> Optional LiteRT QNN 2x SR
         |      5. Optional Rear Camera MSX High-Pass Emboss (SurfaceTexture OES)
         |      6. Continuous Colormap + Isotherm -> AHardwareBuffer Swapchain Surface
         |
         +--> [Lock-Free Triple-Buffered Telemetry Snapshot] (25 Hz atomic swap)
                | (ROI min/max/avg, Temp histogram bins, FPA/Shut/fps metrics)
                v
         [Jetpack Compose UI @ 120/144 Hz Display Refresh]
                |-- Video Surface stays hardware-composited independently via AndroidView/Surface
                |-- Instant smooth drag/pinch span, vector Spot/Line/Box overlays, waveforms
```

Why this delivers **constant 120/144 Hz responsiveness**:
- The **Jetpack Compose UI thread never waits on USB I/O, CPU loops, or shader dispatch**: all ROI pinch/drag, drawer animations, histogram scrubbing, and spot-readout transitions run at the full `120–144 Hz` panel cadence, while new `25 Hz` thermal sensor textures update seamlessly underneath on `SurfaceView` / `ExternalSurface` via `AHardwareBuffer` with **0 Java `byte[]`/`float[]` allocations per frame**.

---

## 4. UI / UX & Visual Design System (`Operate` Mode)

Synthesizing **Material 3 Expressive (`composeBom 2025.12.01`, `material3 1.4.0`)**, **Homelabber** (`Palettes.kt` 6-seed color generation + `LocalStatusColors`/`LocalBackdropColors` + `movableContentOf` adaptive tablet panes), **Lucent** (per-viewport profile density, `>=48 dp` touch targets, `tabular-nums`, tight `90–220 ms` motion), and **Impeccable** ([operate.md](file:///data/home/.agents/skills/impeccable/reference/operate.md)):

### 4.1 Core Design Commitments (`Operate` Mode Discipline)
- **Thermal Canvas Is Hero (>72% Viewport):** In tablet landscape (`3200 x 2136`), use a clean asymmetric split: left **Docked Instrument Viewport** with unobtrusive corner HUD telemetry chips (`FPA`, `fps`, `ε`, shutter status, gain range pill) and right **Compact Inspector Rail (`320–360 dp`)** housing the Interactive Span/Level Histogram Slider, Palette Strip, Measurement Tools (`Spot / Line / Box / Circle / Isotherm / MSX`), and Environment Params (`Emissivity, T_refl, T_air, RH, Distance`).
- **One Layout Graph (`movableContentOf`):** Follow Homelabber [SettingsScreen.kt](file:///data/home/Homelabber/app/android/app/src/main/java/net/nateshome/homelabber/ui/screens/SettingsScreen.kt#L155-L175) so rotating or resizing between phone compact sheet and tablet landscape split never tears down USB/camera pipelines or resets active sliders.
- **Anti-Clip & Expressive Hierarchy:** Enforce Homelabber [Type.kt](file:///data/home/Homelabber/app/android/app/src/main/java/net/nateshome/homelabber/ui/theme/Type.kt) `fontFeatureSettings = "tnum"` (`tabular-nums`) on **all** live temperatures so digits never jitter horizontally at 25 Hz, plus M3 Expressive asymmetric corner shapes and tactile spring physics (`spring(dampingRatio = 0.85f, stiffness = 500f)`).
- **Dark-Room-Safe Seeded Color System:** Derive `ColorScheme` from curated 6-seed palettes (`Thermal Slate`, `Obsidian Lab`, `Amber Optics`, plus `Material You` dynamic option — never harsh neon on `#000000`, instead deep neutral slate grounds `#0B0D11` with surface steps so false-color thermal imagery stays perceptually uncorrupted).
- **High-Craft Physical Tactility:** Detented haptic ticks (`HapticFeedbackType.TextHandleMove` / `SegmentTick`) when crossing 1°C/0.5°C span ticks, dragging ROI crosshairs, or triggering mechanical shutter NUC.

---

## 5. Phase 2 Confirmation Checklist (For User Approval)

Before writing Android/Kotlin/C++/Vulkan production code in Phase 2, please confirm your preferences on these four points:
1. **App Name & Package ID:** Working title suggestion — e.g., **`ThermLab` / `PrismIR` / `VoxelIR`** (or your preferred name and `applicationId`).
2. **Default Theme Direction:** Dark Instrument Slate (`#0B0D11` ground for unbiased false-color contrast, with optional palette theme picker inspired by Homelabber) vs Material You dynamic + dark/light toggle?
3. **Phase 2 Scope Ordering:** Ship **P0 Core + GPU Vulkan Pipeline + Radiometric JPEG Export + Tablet Split HUD** first cleanly, then layer **P1 CameraX MSX Fusion + QNN NPU 2x Super-Res + PDF Report**?
4. **MSX & Super-Res Focus:** Should **MSX rear-camera edge fusion** or **NPU 2x Super-Resolution** come first immediately after P0 streaming & radiometry?
