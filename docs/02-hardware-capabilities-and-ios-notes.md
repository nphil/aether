# 02 — Revasri R-T256 Hardware Characterization & iOS Port Notes

> **REA Evidence Standard:** Measurements below come from direct USB `rt256_probe` captures on the physical Revasri R-T256 (`VID=0x04b4`, `PID=0x000a`, `SN=C501000-ABI0797`, FW `1.10.2025070715`) connected to the Xiaomi Pad 8 Pro ([re/captures](file:///data/home/ThermalCam/re/captures)) and verified by [analyze_capture.py](file:///data/home/ThermalCam/tools/rt256-probe/analyze_capture.py). Unverified optical datasheet figures are explicitly labeled as inferred/unknown.

---

## 1. Empirical Hardware Capabilities (Observed)

| Parameter | Observed Measurement | Evidence Source |
|---|---|---|
| **Sensor Array & Telemetry** | `256 x 192` active pixels (`49,152` px) + `4 x 256` embedded telemetry rows (`256 x 196` logical frame) | `stream_100.bin`, `libbasicAL.so` |
| **Native Bit Depth** | True **14-bit** radiometric ADU (`0..16383`, scene raw `0..7954`, settled range400 `12440 ADU`) | `stream_100.bin[50]`, `range400_60.bin[59]` |
| **USB Link Speed & Power** | USB 2.0 High-Speed (`480 Mbps`), `500 mA` declared max draw; Bulk payload throughput ~`2.51 MB/s` (`25 Hz * 100,436 B`) | `sysfs`, `probe.log` |
| **Frame Rate & Camera Tick** | Nominal **25.00 Hz** (`40 ms` camera internal timestamp period; `range120_20` measured `25.222 fps`, `p50=39.721 ms`, `stdev=0.943 ms`) | `probe.log`, `range120_20_timing.csv` |
| **Sync vs Async Host Sensitivity** | Synchronous blocking `ioctl(USBDEVFS_BULK)` in `stream_100` yielded `23.274 fps` (`p95=79.531 ms`, `20` short-read drops across 100 frames) — **async queued `USBDEVFS_SUBMITURB` ring buffer is mandatory** | `stream_100_timing.csv`, `probe.log` |
| **Factory K-Table & Bad Pixels** | `192 x 256` Q14 (`16384 = 1.0x`), range `[15791..17713]` (`0.9638x..1.0811x`), median `16336`; **2 factory-masked bad pixels (`K=0`)** at `(14, 105)` and `(10, 171)` | `k_table.bin`, `analyze_capture.py` |
| **FPA & Shutter Sensors** | Live `FPA = 28.17°C` (`raw=8309`), internal shutter `25.25°C` (`raw=404 @ 0.0625°C/LSB`) | `stream_100.bin[50]` |
| **Shutter Timing (`0x8000`)** | Closes by frame `1` (`~40 ms`), uniform closed paddle across frames `1..22` (`~880 ms`), reopens frame `23` (`~920 ms`), settled live scene frame `24` (`~960 ms`). Averaging settled plateau frames `18..21` yields crisp B-calibration | `shutter_35.bin` |
| **Empirical Radiometry (e=0.98)** | Desk/room scene verified at `Center = 18.67°C`, `Min = 17.59°C`, `Max = 20.09°C`, `Mean = 18.73°C` (`raw=6604.8 -> NUC=5623`) | [analyze_capture.py](file:///data/home/ThermalCam/tools/rt256-probe/analyze_capture.py), [verified_frame.png](file:///data/home/ThermalCam/re/captures/verified_frame.png) |
| **Empirical NETD (Sensitivity)** | Static 40-frame per-pixel RMS = `2.637 ADU` median (`1.672 min`, `3.176 p95`); local slope = `33.40 mK/ADU` -> **~88.1 mK raw pre-filter NETD** (~`45 mK` after temporal IIR averaging — *Inferred from $\sqrt{N}$ temporal reduction*) | `stream_100.bin[40..79]` |
| **Dual Gain Switch (`0x8021` / `0x8020`)** | `0x8021` blanks pixels to `0` for `53` frames (`~2.1 s`), updates `shutAvg=2000` & low-gain coefficients (`a=0.011245`, `b=5.89534`), outputs ~4x compressed thermal contrast (`sd=24.3 ADU`). `0x8020` restores ~4x higher spatial contrast (`sd=92.3..104.0 ADU`) starting ~1.2–3.2 s later (`r193[0]` requires longer settle / shutter cycle) | `range400_60.bin`, `range120_80.bin` |

*Unknown hardware specs (not present in USB descriptors/telemetry):* Exact Germanium lens focal length / `f/`-number / IFOV (typical white-label 256x192 modules use ~3.2 mm `f/1.1` fixed-focus ~`56° x 42°` FOV) and exact VOx ROIC part number.

### Visual Proof of Recovered Pipeline
See [verified_frame.png](file:///data/home/ThermalCam/re/captures/verified_frame.png):
- Left panel: raw uncalibrated 14-bit sensor data (`0..7954 ADU`) showing heavy vertical/column FPN stripes and hot/dead pixel artifacts.
- Right panel: clean-room 2-point NUC (`K` from `0x8081` + `B` from `shutter[18..21]`), bad-pixel healing `(14,105)`/`(10,171)`, column destriping, Ironbow LUT, and radiometric overlay (`17.6°C..20.1°C`).

---

## 2. Untapped Hardware Capabilities (Beyond `Camera+`)

1. **Full 25 Hz Radiometry (vs 3 Hz Jittery Overlay):** Every single USB frame carries full 14-bit radiometric counts. Evaluating isotherms, min/max peak tracking, spot meters, histograms, and ROI statistics every frame (25 Hz) while compositing HUD UI at 120–144 Hz eliminates the `frameCounter & 7` bottleneck completely.
2. **Physics-Correct Environmental Model:** Instead of `Camera+`'s `-0.0` atmospheric tau bug and miswired ambient/emissivity arguments, a Vulkan LUT generator can compute true humidity + air-temperature vapor pressure (`CalcFixRaw`) + real transmittance $\tau(d, T_{\text{air}}, \text{RH})$ + per-ROI independent emissivity (so a shiny copper heatsink at $\varepsilon=0.20$ and black tape at $\varepsilon=0.95$ can be measured accurately side by side!).
3. **16-Bit Continuous Span / Level & Palette Precision:** `Camera+` quantizes to 8-bit gray (`0..255`) BEFORE `maptoPalette`, losing 6 bits (`64x`) of thermal dynamic range and banding smooth gradients. Our Vulkan pipeline maps **directly from float/14-bit NUC/Temp -> 32-bit float -> HDR/10-bit RGBA LUT**!
4. **Live MSX / Edge Fusion with Xiaomi Pad 8 Pro Camera:** The tablet's rear 50MP camera (`4.22 mm`, `f/1.8`, `4080x3060` 4:3, `63.5° x 49.8°` FOV) cleanly covers the thermal FOV in the same 4:3 aspect ratio, enabling true GPU high-pass visible-edge embossing (MSX) and manual parallax calibration.
5. **User-Triggered or Smart Drift Shutter:** Rather than blind 90-second timer interruptions, monitor $|\Delta T_{\text{FPA}}|$ (available in `Row 192[1]` every frame!) and pre-notify the user ~1 s before a shutter NUC when FPA drifts $>0.3^\circ\text{C}$, or lock/suppress shutter during precision recording.
6. **Hardware Gain Telemetry:** Reading both Gain-120 (`Row 194 +0x60`) and Gain-400 (`Row 194 +0x8a`) polynomial blocks lets the app cross-check active hardware gain and automatically suggest range switching when >5% of scene pixels approach `>115°C` (`ADU > 15,000`) or saturate `0x3fff`.

---

## 3. iOS / iPhone Port Architecture Notes

### 3.1 Physical & Apple Framework Discovery (Observed)
The R-T256 hardware explicitly exposes an Apple **MFi iAP2 Bulk Interface** alongside the Android protocol:
- **USB Interface 1:** `iAP Interface` (`Class 0xFF, Subclass 0xF0, Protocol 0x00`), `EP 0x81` (Bulk IN 64 B), `EP 0x01` (Bulk OUT 64 B).
- **USB Interface 0 Protocol String:** `"com.white.ThermPalProtocol"` — directly structured as an Apple **ExternalAccessory (`EAProtocolString`)** identifier (`UISupportedExternalAccessoryProtocols` in `Info.plist`).

### 3.2 iPhone Connectivity Paths & Regulatory Constraints (Inferred from Apple Platform Docs)
- **Path A — Standard iOS `ExternalAccessory` Framework (`EAAccessoryManager` / `EASession`):**
  - The Lightning or USB-C R-T256 model carrying an MFi authentication coprocessor negotiates **iAP2 Link + External Accessory native transport** over IF1 (`0x81`/`0x01`), then opens an `EASession(accessory, forProtocol: "com.white.ThermPalProtocol")`!
  - Inside `EASession`'s `InputStream` / `OutputStream`: the exact same **`0x8081` / `0x8000` / `0x8020` / `0x8021`** 2-byte commands and **`7 x 14,348`-byte** `0x0C` packets stream over `OutputStream`/`InputStream` without kernel drivers!
  - *Constraint:* Requires no App Store Distribution hurdles if the camera holds an MFi chip; however, `ExternalAccessory` requires matching the exact MFi Protocol String `"com.white.ThermPalProtocol"` and note App Store submission with an undocumented third-party MFi PPID requires either Personal/Enterprise signing (`AltStore`/`Xcode` dev build for own hardware) or vendor PPID authorization.
- **Path B — `DriverKit` (`USBDriverKit` on USB-C iPadOS; *NOT iOS iPhone*):** `USBDriverKit` (`IOUSBHostInterface`) is restricted to **iPadOS** with M-series SoCs + Apple DriverKit entitlement (`com.apple.developer.driverkit.transport.usb`). iPhone iOS does NOT support arbitrary raw bulk USB (`USBHost`) user-space access outside MFi `ExternalAccessory` (`EASession`) or UVC (`AVCaptureDevice`).
- **Recommendation for Later iPhone App:** Build a personal/SideStore-or-Developer Xcode Swift app using `ExternalAccessory` (`com.white.ThermPalProtocol` in `Info.plist`) to test whether this specific USB-C unit (`04b4:000a`) enumerates as `EAAccessory` on a USB-C iPhone (`15/16/17`).

### 3.3 Cross-Platform Code-Sharing Blueprint (Android & iOS)
Design **Phase 2** right now so **~80% of the DSP, protocol, and radiometry** compiles identically on both Android and iOS:
- **Shared Core (`libthermalcore`, C++20 Static/Shared Library):**
  - **Packet State Machine & Frame Assembler:** Zero-allocation ring buffer parser consuming arbitrary `uint8_t` chunks from either Linux `usbfs` URBs (Android) or `EAStream` `InputStream` bytes (iOS), emitting validated `256 x 196` frames + decoded `TelemetryBlock`.
  - **NUC & Radiometric Engine:** Calibration LUT builder, two-point NUC, bad-pixel mask/neighbor interpolation, column destripe, ROI solver (spot/line/rect/circle/polygon min/max/avg), dual-emissivity LUT lookup, FLIR FFF / radiometric PNG-in-JPEG encoder.
  - **iOS Swift-C++ Interop:** Swift 5.9+ natively imports C++ headers via modulemap (`SWIFT_OBJC_INTEROP_MODE`), zero Objective-C bridging overhead.
- **GPU Shaders (`Shader` Parity):** Write the exact same algorithmic stages (bilateral DDE, temporal IIR, continuous colormap, isotherm highlight, MSX Sobel/Laplacian visible-edge emboss) in **GLSL->SPIR-V** (Android Vulkan Compute) and **MSL** (iOS Metal Compute / `MTKView` / ProMotion 120Hz `CAMetalLayer`).
- **UI/Theme Parity:** Port `Palettes.kt` 6-seed color system (`AppPalette` + `backdropColors`) to Swift `ShapeStyle`/`Color` (exact pattern noted in Homelabber `Palettes.kt` comments!). Follow Impeccable [ios.md](file:///data/home/.agents/skills/impeccable/reference/ios.md) for iPhone (native `TabView`, SF Symbols, Dynamic Type, `44x44 pt` targets, safe areas around Dynamic Island).
