# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Stack

Kotlin + Jetpack Compose (Material 3 Expressive, composeBom 2025.12.01) + C++20 NDK (`libthermalcore` shared core + `usbfs` async URB reader) + Vulkan 1.3 Compute (`glslc` SPIR-V) + ONNX Runtime QNN (`libQnnHtp.so` Hexagon HTP v79) + CameraX MSX fusion + `libsu` 6.0.0 + `libxposed` 102 (optional LSPosed perks)

## Users

Hardware engineers, electronics troubleshooters, HVAC/building diagnostics users, and makers using a USB-C Revasri R-T256 (`04b4:000a`) thermal camera on an Android tablet (primary: Xiaomi Pad 8 Pro `3200x2136` @ 120/144 Hz, Magisk root + Vector/LSPosed) and Android phones, with clean-room C++20 DSP/radiometry designed for a later iPhone port.

## Product Purpose

Deliver a smooth, bare-metal replacement for the vendor's buggy Camera+ app where the live thermal video feed dominates the screen (`>72%` viewport), surrounded by intuitive, lag-free (`120/144 Hz`) Material 3 telemetry, multi-ROI analytics, GPU Multi-Frame Sub-Pixel Super-Resolution, NPU 2x AI upscaling, rear-camera MSX edge superimposition, and lossless radiometric capture/re-analysis.

## Positioning

True 14-bit raw USB access + full 25 Hz per-pixel GPU radiometry + physics-accurate environmental transmittance (eliminating Camera+'s broken `-0.0` attenuation bug and 3 Hz UI throttling), paired with Vulkan MFSR + Hexagon HTP QDQ INT8 AI super-resolution while isolating radiometric temperature readouts strictly to pristine native 256x192 NUC counts.

## Operating Context

Used handheld and on workbenches under dim lab lighting or bright field environments. Supports zero-install-friction GitHub Releases via Obtainium, automatic offline Demo Mode when no camera is attached (exercising the real native NUC/Vulkan/NPU pipeline), and optional Root + LSPosed enhancements with clean non-root fallbacks.

## Capabilities and Constraints

- Active hardware: Revasri R-T256 (`04b4:000a` IF0 Alt1, `EP 0x82` 7x14,348B frames @ 25 Hz, `EP 0x06` commands `0x8081`/`0x8000`/`0x8020`/`0x8021`).
- Clean-room only: zero vendor binaries, `.so`, `.dll`, or encrypted `.abc`/`.bin` weights redistributed.
- Easy 1-line display-name rename driven from `brand/brand.properties` with a text-free abstract launcher mark and neutral `net.nateshome.thermal` package ID.
- 20 curated Dark + 20 Light Material 3 palettes alongside Material You Dynamic Color.

## Brand Commitments

- Working brand: `Aether` (configurable via `brand/brand.properties`).
- Design discipline: Material 3 Expressive (`material3 1.4.0`), adaptive Tablet/Phone `Operate` layout keeping the video stream unbroken on rotation, dark-room-safe neutral matte canvas frame (`#07080A`) isolating false-color thermal fidelity from UI theme tints.

## Evidence on Hand

- Reverse-engineering docs [01](docs/01-camera-plus-decompile-and-protocol.md)–[05](docs/05-thermpal-windows-decompile.md)
- Read-only USB hardware verification (`re/fw_probe/fw_probe.log`) and MFSR prototype (`tools/rt256-probe/demo_mfsr.py`)

## Product Principles

1. Video leads, controls orbit smoothly around it at locked panel refresh rates.
2. Radiometric measurements always reflect true linear 14-bit NUC counts—never interpolated or hallucinated pixels.
3. Optional hardware acceleration (Vulkan, Hexagon HTP NPU, Root, LSPosed) degrades gracefully and truthfully shows what backend is active.
4. No forced orientation switches, modal traps, or hidden paywalls.
