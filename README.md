# Aether — Precision Radiometric Thermal Imaging

[![Build & Release](https://img.shields.io/github/v/release/nphil/aether?label=Release&color=FF8C42)](https://github.com/nphil/aether/releases)

**Aether** (`net.nateshome.thermal`) is a high-performance, camera-first Android thermal imaging application built around a portable C++20 radiometric core (`libthermalcore`) for the **Revasri R-T256** (`VID=0x04B4, PID=0x000A`, `256×192` 14-bit @ `25 Hz`).

Designed for large tablets (`Xiaomi Pad 8 Pro`, `3200×2136` @ `144 Hz`) and modern Android phones, with Material 3 Expressive theming, Qualcomm Hexagon NPU super-resolution, Vulkan 1.3 multi-frame sub-pixel reconstruction, rear-camera MSX fusion, optional Root/LSPosed hardware hooks, and complete reverse-engineering & iOS sideloading documentation.

---

## Screenshots (Xiaomi Pad 8 Pro Hardware)

![Aether Fullscreen Thermal Viewfinder](docs/screenshots/live-fullscreen.jpg)

| Measurement & ROIs | Post-Capture Re-Analysis |
|---|---|
| ![Measure Tools & Line Profile](docs/screenshots/live-measure.jpg) | ![Radiometric JPEG Re-Analysis & PDF](docs/screenshots/gallery-reanalyze.jpg) |

| 20 Dark + 20 Light Custom Palettes (+ Material You) | Hexagon NPU, Vulkan GPU & Root Telemetry |
|---|---|
| ![40 Custom Palettes & Material You](docs/screenshots/themes-grid.jpg) | ![Settings & Hardware Benchmarks](docs/screenshots/settings-npu.jpg) |

---

## Features & Architecture

- **Camera-First Immersive Fullscreen Viewfinder:** True edge-to-edge `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` display keeping the aspect-locked `4:3` thermal canvas in an optically neutral `#07080A` bezel (~85%+ of tablet viewport), flanked by a calibrated `Auto/Lock` draggable Colorbar, ergonomic right-thumb camera strip (live Gallery thumbnail beside Shutter, Freeze, NUC, Gain `120°/400°`, Torch, MSX), and an on-demand slide-out / pinnable Inspector Drawer (`Look`, `Measure`, `Radiometry`).
- **25 Hz Full-Pipeline Native C++20 Core ([`android/app/src/main/cpp/core/`](android/app/src/main/cpp/core)):**
  - Zero-drop 6-URB async Linux `usbfs` bulk reader (`25 Hz`, `7 × 14,348 B` packets)
  - Two-point linear float NUC (`0x8081` factory `K` table + 4-frame settled `0x8000` shutter `B` calibration), bad-pixel healing, high-pass column FPN destriping, and motion-adaptive temporal IIR filtering
  - Complete radiometric atmospheric transmittance $\tau(d, T_{\text{air}}, \text{RH})$ model, custom emissivity presets (`0.10..1.00`), Smart FPA Drift Shutter Guard, 128-bin histogram, and unlimited Spot / Line / Box / Circle ROIs with $\Delta T$ and live line thermal profile
  - Built-in **25 Hz Synthetic Demo Engine** so offline exploration exercises the genuine NUC, Vulkan, and NPU pipeline identically
- **Vulkan 1.3 Compute MFSR + Qualcomm Hexagon NPU 2x Super-Resolution (`256×192 → 512×384`):**
  - Dual compute shaders ([`mfsr_splat.comp`](android/app/src/main/cpp/shaders/mfsr_splat.comp) & [`dde_colormap_msx.comp`](android/app/src/main/cpp/shaders/dde_colormap_msx.comp)) running with Inverse-Compositional Lucas-Kanade sub-pixel shift estimation, cored DDE detail sharpening, 12 colormaps, and multi-mode isotherms
  - Clean-room static `QDQ INT8/UINT8` ONNX model ([`build_sr_model.py`](tools/sr-model/build_sr_model.py)) accelerated via **ONNX Runtime QNN Execution Provider (`libQnnHtp.so`)** with sanity-probed `NPU -> Adreno QNN GPU -> ARM64 CPU` fallback
- **Measured Performance on Xiaomi Pad 8 Pro (`SM8750P` Snapdragon 8 Elite):**
  - **Qualcomm Hexagon NPU (`QNN HTP v79`):** `3.73 ms` avg (`p95 5.57 ms`, live end-to-end stream ~`5.1–11 ms`)
  - **Qualcomm Adreno 830 QNN GPU:** `2.98 ms` avg (`p95 4.04 ms`)
  - **ARM64 CPU SIMD (ORT MLAS):** `2.74 ms` avg (`p95 3.66 ms`)
  - **Vulkan 1.3 Compute + SurfaceView:** `144 Hz` UI & overlay compositing (`Adreno (TM) 830`)
- **Rear-Camera MSX Fusion, Low-Light Boost & Precision Torch:** `CameraX` `640×480` Y-luma visible edge embossing (`Edges / Blend / PiP`) with manual `X / Y / Zoom` parallax calibration, `Camera2` low-light ISO/EV boost, and variable rear torch dimmer (`turnOnTorchWithStrengthLevel` + optional root PM8550 400-step dimming).
- **Lossless `AETHERIR` Radiometric JPEGs & PDF Reports:** Every capture embeds compressed raw `float[256×192]` NUC counts, factory `K`-table, and telemetry in a custom JPEG `APP2` chunk for full non-destructive post-capture colormap/emissivity/probe re-analysis and A4 PDF inspection report export.
- **Material You + 40 Custom Material 3 Schemes:** Dynamic Color + 20 custom palette families × Dark & Light variants verified to `>= 4.5:1` WCAG AA contrast in [`PalettesContrastTest.kt`](android/app/src/test/java/net/nateshome/thermal/PalettesContrastTest.kt).
- **Optional Root & LSPosed (API 102) Power Features:** Works cleanly without root on standard Android, and unlocks zero-tap USB attach (`SCM_RIGHTS` via `libthermal_usbfd.so` + SystemUI `UsbPermissionActivity` hook), HyperOS 120/144 Hz lock (`powerkeeper` hook), `SCHED_FIFO` USB reader thread priority, software USB port hard-reset (`sysfs authorized`), and SoC/Battery telemetry HUD when granted root.

---

## Install via Obtainium (Recommended)

1. Open **Obtainium** → **Add App**.
2. Paste the repository URL:
   ```text
   https://github.com/nphil/aether
   ```
3. Obtainium tracks GitHub Releases (`aether-<version>.apk`) directly using the neutral upgrade-safe application ID **`net.nateshome.thermal`**.

---

## Easy 1-Line Rebranding

The Android `applicationId` stays **`net.nateshome.thermal`** while all UI titles, notifications, capture prefixes, About text, and PDF headers come from [`brand/brand.properties`](brand/brand.properties):

```properties
name=Aether
slug=aether
tagline=Precision thermal imaging for Android
repo=nphil/aether
applicationId=net.nateshome.thermal
seedColor=#FF8C42
```

Change `name=` or `slug=`, verify with `bash tools/check-brand.sh`, and rebuild — zero code edits required.

---

## Build From Source

```bash
# 1. Verify zero hardcoded brand strings
bash tools/check-brand.sh

# 2. (Optional) Regenerate clean-room ONNX 2x SR model
python3 tools/sr-model/build_sr_model.py

# 3. Run unit tests & assemble APKs (Android SDK 36, NDK 28.2, CMake 3.22.1, JDK 21)
cd android
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

---

## Reverse-Engineering Docs, Hardware Research & iOS Port Guide

All reverse-engineering findings, protocol documentation, design tokens, and the iOS porting blueprint are included in [`docs/`](docs/):

- [`docs/01-camera-plus-decompile-and-protocol.md`](docs/01-camera-plus-decompile-and-protocol.md) — Clean-room decompilation of `Camera+` (`libbasicAL.so`, USB `04b4:000a` commands, frame/K-table telemetry layout, and radiometric physics bug analysis)
- [`docs/02-hardware-capabilities-and-ios-notes.md`](docs/02-hardware-capabilities-and-ios-notes.md) — Direct R-T256 hardware probe characterization (NETD, dual gain, shutter timing, iAP2/MFi descriptors)
- [`docs/03-feature-research-and-architecture.md`](docs/03-feature-research-and-architecture.md) — Thermal imaging feature roadmap & Vulkan/NPU architecture
- [`docs/04-firmware-probe-and-superres-pipeline.md`](docs/04-firmware-probe-and-superres-pipeline.md) — USB endpoint probe verification & clean-room MFSR + NPU SR math
- [`docs/05-thermpal-windows-decompile.md`](docs/05-thermpal-windows-decompile.md) — Complete Windows `ThermPal 1.0.17` analysis confirming USB firmware capabilities
- [`docs/06-ios-porting-guide.md`](docs/06-ios-porting-guide.md) — **Detailed iOS & iPadOS sideloading port guide** (`ThermalCore` C++20 Swift package, `ExternalAccessory` / `USBDriverKit` / Jailbreak `IOKit`, Metal 3 shaders, CoreML ANE SR, AVFoundation MSX + Pro LiDAR parallax, 40 SwiftUI themes, AltStore/SideStore JSON feed)
- [`PRODUCT.md`](PRODUCT.md) & [`DESIGN.md`](DESIGN.md) — Product specification, Material 3 tokens, and verified contrast contracts
