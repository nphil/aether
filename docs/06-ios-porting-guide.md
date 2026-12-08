# 06 — Complete iOS & iPadOS Sideloading Port Guide

> This guide maps every subsystem of **Aether** (`net.nateshome.thermal` / [brand/brand.properties](file:///data/home/ThermalCam/brand/brand.properties)) to a native **SwiftUI + Metal 3 + CoreML (ANE) + Shared C++20** iOS / iPadOS app designed for sideloading via **SideStore / AltStore / Xcode** (standard jailed iPhone/iPad) or **TrollStore / Dopamine** (unsandboxed / jailbroken iOS).
>
> Approximately **80% of the DSP, protocol framing, radiometry, MFSR shift estimation, and radiometric JPEG code runs unchanged on iOS** by compiling `android/app/src/main/cpp/core/` directly as a SwiftPM C++20 target.

---

## 1. Repository & Code-Sharing Architecture

### 1.1 Shared C++20 Core (`ThermalCore` Swift Package)
Swift 5.9+ natively imports C++ headers with zero Objective-C wrapper boilerplate (`cxxInteroperabilityMode = .cxx`).

Create `ios/Packages/ThermalCore/Package.swift` pointing directly to the repository's existing shared core sources:

```swift
// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "ThermalCore",
    platforms: [.iOS(.v17)],
    products: [
        .library(name: "ThermalCore", targets: ["ThermalCore"])
    ],
    targets: [
        .target(
            name: "ThermalCore",
            path: "../../../android/app/src/main/cpp/core",
            sources: [
                "protocol.cpp",
                "radiometry.cpp",
                "mfsr_ref.cpp",
                "radiometric_io.cpp"
            ],
            publicHeadersPath: ".",
            cxxSettings: [
                .headerSearchPath("."),
                .unsafeFlags(["-std=c++20", "-O3"])
            ],
            linkerSettings: [
                .linkedLibrary("z") // Apple system libz for AETHERIR radiometric JPEG chunks
            ]
        )
    ]
)
```

Create `android/app/src/main/cpp/core/module.modulemap`:

```modulemap
module ThermalCore {
    header "protocol.h"
    header "radiometry.h"
    header "mfsr_ref.h"
    header "radiometric_io.h"
    export *
}
```

Enable Swift/C++ Interop in Xcode (`Build Settings -> Swift Compiler - Language -> C++ and Objective-C Interoperability = C++ / Objective-C++`), then call C++ types directly from Swift:

```swift
import ThermalCore

final class NativeEngineHost {
    private var assembler = thermalcore.PacketAssembler()
    private var radiometry = thermalcore.RadiometryEngine()
    private var mfsr = thermalcore.RollingMfsrRef()
    // Zero-rewrite byte ingest from EASession InputStream or DriverKit IOUSBHostPipe:
    func feedUsbBytes(_ data: UnsafePointer<UInt8>, length: Int32, timestampNs: UInt64) { ... }
}
```

*(Recommended: keep one thin `.mm` / C++ facade header `ios/ThermalBridge.hpp` wrapping `EngineState` similar to [jni_bridge.cpp](file:///data/home/ThermalCam/android/app/src/main/cpp/android/jni_bridge.cpp) so Swift calls clean plain-C/Value types without fighting C++ `std::function` lambdas across the Swift bridge.)*

---

## 2. USB Connectivity Paths on Sideloaded iOS (Jailed vs iPadOS vs Jailbroken)

Unlike Android `UsbManager` / Linux `usbfs`, iOS separates USB device access into three distinct paths depending on hardware MFi certification, iPadOS vs iPhone, and jailbreak/TrollStore entitlements.

### 2.1 Path A — Standard Jailed iPhone Sideloading (`ExternalAccessory` MFi)
From direct USB descriptor inspection ([02-hardware-capabilities-and-ios-notes.md](file:///data/home/ThermalCam/docs/02-hardware-capabilities-and-ios-notes.md)), the Revasri R-T256 hardware exposes:
- **IF 0 Protocol String:** `"com.white.ThermPalProtocol"`
- **IF 1:** Apple iAP Interface (`Class 0xFF, Subclass 0xF0, Protocol 0x00`, EP `0x81` Bulk IN / EP `0x01` Bulk OUT)

Declare the protocol in `Info.plist`:

```xml
<key>UISupportedExternalAccessoryProtocols</key>
<array>
    <string>com.white.ThermPalProtocol</string>
</array>
```

Connect using `EAAccessoryManager` + non-blocking `EASession` `StreamDelegate` on a dedicated high-priority `DispatchQueue`:

```swift
import ExternalAccessory

final class EAAccessoryThermalTransport: NSObject, StreamDelegate {
    static let targetProtocol = "com.white.ThermPalProtocol"
    private var session: EASession?
    private var readBuf = [UInt8](repeating: 0, count: 16384)
    var onBytesReceived: ((UnsafePointer<UInt8>, Int) -> Void)?

    func connectFirstMatchingAccessory() -> Bool {
        EAAccessoryManager.shared().registerForLocalNotifications()
        guard let acc = EAAccessoryManager.shared().connectedAccessories.first(where: {
            $0.protocolStrings.contains(Self.targetProtocol)
        }) else { return false }

        guard let s = EASession(accessory: acc, forProtocol: Self.targetProtocol),
              let inp = s.inputStream, let out = s.outputStream else { return false }

        session = s
        [inp, out].forEach { stream in
            stream.delegate = self
            stream.schedule(in: .current, forMode: .default)
            stream.open()
        }
        return true
    }

    func sendCommand(_ cmdBigEndian: UInt16) {
        guard let out = session?.outputStream, out.hasSpaceAvailable else { return }
        var bytes: [UInt8] = [UInt8((cmdBigEndian >> 8) & 0xFF), UInt8(cmdBigEndian & 0xFF)]
        out.write(&bytes, maxLength: 2)
    }

    func stream(_ aStream: Stream, handle eventCode: Stream.Event) {
        guard eventCode == .hasBytesAvailable, let inp = aStream as? InputStream else { return }
        while inp.hasBytesAvailable {
            let n = inp.read(&readBuf, maxLength: readBuf.count)
            if n > 0 {
                readBuf.withUnsafeBufferPointer { ptr in
                    onBytesReceived?(ptr.baseAddress!, n)
                }
            }
        }
    }
}
```

**Important MFi Caveat to Test on Your Hardware:** Some Android-only USB-C batches of `04b4:000a` omit the hardware Apple MFi authentication IC even though they leave the `"com.white.ThermPalProtocol"` string descriptor intact. Plug the camera into a USB-C iPhone (`15/16/17`) running the snippet above:
- If `connectedAccessories` lists the R-T256 -> Path A works on jailed SideStore/AltStore with zero jailbreak!
- If `connectedAccessories` stays empty -> your specific dongle lacks an MFi auth chip and requires either Path B (`USBDriverKit` on USB-C iPadOS), Path C (TrollStore/Jailbreak `IOKit`), or a USB-C iAP2/MFi bridge dongle.

### 2.2 Path B — USB-C iPadOS (`USBDriverKit` — Works Without MFi Chip!)
USB-C iPads (M-series / A14+ with `com.apple.developer.driverkit.transport.usb` + `vendor-id = 0x04B4`) can load a `DriverKit` `.dext` extension claiming Interface 0 (`Bulk IN 0x82` / `Bulk OUT 0x06`, altsetting `1`), completely bypassing MFi requirements! Mirror `usb_usbfs.cpp`'s 6-URB ring using an `IOUSBHostPipe::AsyncIO` pool inside `IOUserUSBSerial` / `IOUSBHostInterface` and stream raw `14,348`-byte packets over `DriverKit` `IOUserClient::CopyClientMemoryForType` shared memory to the host Swift app.

### 2.3 Path C — Jailbroken / TrollStore iOS (`IOKit` / `libusb` Direct Raw Bulk USB)
On a **Dopamine / palera1n / TrollStore** iPhone or iPad, you regain the exact equivalent of Android's root `SCM_RIGHTS` `usbfs` access:
1. Sign the app with `com.apple.private.security.no-sandbox` and `com.apple.iokit.usb` / `IOUSBHostFamily` entitlements using `ldid`.
2. Match `IOServiceMatching("IOUSBHostDevice")` where `idVendor == 0x04B4 && idProduct == 0x000A`, open `IOUSBHostInterface`, call `SelectAlternateSetting(1)`, queue 6 asynchronous `IOUSBHostPipe::AsyncIO` bulk reads on `0x82`, and send 2-byte commands (`0x8081`, `0x8000`, `0x8020`, `0x8021`) to EP `0x06`.
3. Alternatively, bundle `libusb` statically with `-framework IOKit -framework CoreFoundation` — because TrollStore removes sandbox USB restrictions when properly entitled.

---

## 3. Feature Parity Matrix — Including "Root" Equivalents on iOS

| Feature in Android Aether | Jailed Sideloaded iOS (SideStore / AltStore) | TrollStore / Jailbroken iOS (Dopamine) |
|---|---|---|
| **25 Hz `PacketAssembler` + 2-pt Float NUC + Destripe + Atmospheric $\tau$** | **100% Identical** (`ThermalCore` C++20) | **100% Identical** (`ThermalCore` C++20) |
| **USB Camera Transport (`04b4:000a`)** | `ExternalAccessory` (if unit has MFi IC) or `USBDriverKit` (USB-C iPad) | **100% Raw `IOUSBHostInterface`** (even without MFi chip!) |
| **Zero-Tap Auto-Attach (Android Root/LSPosed)** | `EAAccessoryDidConnectNotification` — **native zero prompt once paired!** | `IONotificationPortCreate` — **zero prompt for any VID/PID** |
| **Vulkan 1.3 MFSR + DDE + 12 Colormaps + Isotherm** | **100% Ported to Metal 3 Compute** | **100% Ported to Metal 3 Compute** |
| **Hexagon NPU `QNN HTP` 2x Super-Resolution** | **Apple Neural Engine (`CoreML`)** + ANE -> Metal GPU -> CPU sanity probe | **Apple Neural Engine (`CoreML`)** |
| **Rear Camera MSX Fusion (`Edges / Overlay / PiP`)** | **100% + Better:** `AVCaptureDataOutputSynchronizer` + **Pro LiDAR auto-parallax** | **100% Identical** |
| **Low-Light MSX Boost & Stepless Torch (`0..100%`)** | **Native (no root needed!):** `AVCaptureDevice.setTorchModeOn(level:)` is continuously variable on iOS + manual ISO/exposure | **Same + hardware PMU LED override if needed** |
| **HyperOS 120/144 Hz Lock (Android Root/LSPosed)** | **Native ProMotion 120 Hz:** `CADisableMinimumFrameDurationOnPhone = YES` + `preferredFrameRateRange = .init(80...120, preferred: 120)` | Same + ProMotion override tweaks if on 60 Hz panel |
| **`SCHED_FIFO` RT USB Thread (Android Root)** | **Native Mach Real-Time Thread Policy** (`THREAD_TIME_CONSTRAINT_POLICY`) on USB read thread | Same |
| **SoC / Thermal / Battery HUD** | **Partial (Native):** `ProcessInfo.processInfo.thermalState` + battery % | **Full Sensors:** `IOHIDEventSystemClient` die temps + `AppleSmartBattery` wattage/voltage/current in `mW`! |
| **USB Port Hard-Reset (`sysfs authorized`)** | N/A (sandboxed) — `EASession` close/reopen | `IOUSBDeviceInterface::ResetDevice()` / `USBDeviceReEnumerate()`! |
| **Material You + 20 Dark / 20 Light Themes** | iOS Tinted Accent toggle + **40 Identical SwiftUI Schemes** | Identical |
| **Lossless `AETHERIR` JPEG + Post-Capture Re-Analysis + PDF** | **100% Cross-Compatible** (`ImageIO` + `UIGraphicsPDFRenderer`) | **100% Cross-Compatible** |
| **Obtainium Auto-Updates** | **AltStore / SideStore JSON Source Feed** in GitHub Releases | **TrollApps / Repo JSON** |

---

## 4. Metal 3 Compute Pipeline (1:1 Port of Vulkan Shaders)

Translate [mfsr_splat.comp](file:///data/home/ThermalCam/android/app/src/main/cpp/shaders/mfsr_splat.comp) and [dde_colormap_msx.comp](file:///data/home/ThermalCam/android/app/src/main/cpp/shaders/dde_colormap_msx.comp) cleanly to a single `.metal` file (`ThermalShaders.metal`):

### 4.1 Push Constants -> Metal Uniform Struct
Notice in GLSL push constants become a single `constant SplatUniforms &pc [[buffer(3)]]` (or `setBytes` — zero buffer allocation per frame!), and `image2D outImg` becomes `texture2d<half, access::write> outImg [[texture(0)]]` attached directly to `MTKView.currentDrawable!.texture` or an offscreen `.rgba8Unorm` `MTLTexture` blitted to `CAMetalLayer`:

```metal
#include <metal_stdlib>
using namespace metal;

struct MfsrUniforms {
    int width;
    int height;
    int hrWidth;
    int hrHeight;
    float dx;
    float dy;
    int mfsrEnabled;
    int resetAccum;
};

kernel void mfsr_splat(
    device const float *tempIn [[buffer(0)]],
    device float2 *accum [[buffer(1)]],
    device float *hrTemp [[buffer(2)]],
    constant MfsrUniforms &pc [[buffer(3)]],
    uint2 gid [[thread_position_in_grid]]
) {
    int hx = int(gid.x), hy = int(gid.y);
    if (hx >= pc.hrWidth || hy >= pc.hrHeight) return;
    int hIdx = hy * pc.hrWidth + hx;

    float fx = float(hx) * 0.5 + pc.dx;
    float fy = float(hy) * 0.5 + pc.dy;
    float clampedX = clamp(fx, 0.0, float(pc.width - 1));
    float clampedY = clamp(fy, 0.0, float(pc.height - 1));

    if (pc.mfsrEnabled == 0) {
        int x0 = int(floor(clampedX)), y0 = int(floor(clampedY));
        int x1 = min(pc.width - 1, x0 + 1), y1 = min(pc.height - 1, y0 + 1);
        float tx = clampedX - float(x0), ty = clampedY - float(y0);
        float val = mix(
            mix(tempIn[y0 * pc.width + x0], tempIn[y0 * pc.width + x1], tx),
            mix(tempIn[y1 * pc.width + x0], tempIn[y1 * pc.width + x1], tx),
            ty
        );
        accum[hIdx] = float2(val, 1.0);
        hrTemp[hIdx] = val;
        return;
    }

    int cx = int(round(clampedX)), cy = int(round(clampedY));
    float sumW = 0.0, sumV = 0.0;
    for (int oy = -1; oy <= 1; ++oy) {
        int sy = clamp(cy + oy, 0, pc.height - 1);
        float ddy = (float(sy) - pc.dy) * 2.0 - float(hy);
        for (int ox = -1; ox <= 1; ++ox) {
            int sx = clamp(cx + ox, 0, pc.width - 1);
            float ddx = (float(sx) - pc.dx) * 2.0 - float(hx);
            float w = exp(-2.2 * (ddx * ddx + ddy * ddy));
            sumV += w * tempIn[sy * pc.width + sx];
            sumW += w;
        }
    }
    float curSample = (sumW > 1e-5) ? (sumV / sumW) : tempIn[cy * pc.width + cx];
    if (pc.resetAccum != 0) {
        accum[hIdx] = float2(curSample, 1.0);
        hrTemp[hIdx] = curSample;
        return;
    }
    float2 prev = accum[hIdx];
    float prevMean = (prev.y > 1e-4) ? (prev.x / prev.y) : curSample;
    float err = abs(curSample - prevMean);
    float decay = (err > 0.45) ? 0.35 : 0.74;
    float newW  = (err > 0.45) ? 0.85 : 0.34;
    float2 next = float2(prev.x * decay + curSample * newW, prev.y * decay + newW);
    accum[hIdx] = next;
    hrTemp[hIdx] = next.x / max(1e-4, next.y);
}
```

Translate `dde_colormap_msx.comp` with identical math in kernel #2: write output directly to `outImg.write(half4(half3(rgb), 1.0h), gid)` with threadgroup size `MTLSize(width: 16, height: 16, depth: 1)` matching Vulkan. Configure `MTKView`:
- `view.framebufferOnly = false` (allows compute shader direct write to drawable texture!)
- `view.preferredFramesPerSecond = 120` (and add `<key>CADisableMinimumFrameDurationOnPhone</key><true/>` in `Info.plist` for ProMotion 120 Hz on iPhone Pro models!).

---

## 5. CoreML + Apple Neural Engine (ANE) 2x Super-Resolution

Apple's ANE runs static-shape `MLProgram` models in native **FP16** cleanly at <1 ms for `1x1x192x256 -> 1x1x384x512`.

### 5.1 Export Script (Converts Our Exact Clean-Room SR Graph to `.mlpackage`)
Save under `tools/sr-model/export_coreml.py` using `build_cleanroom_weights()` from [build_sr_model.py](file:///data/home/ThermalCam/tools/sr-model/build_sr_model.py):

```python
import coremltools as ct
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from build_sr_model import build_cleanroom_weights

class CleanThermalSR2x(nn.Module):
    def __init__(self):
        super().__init__()
        w1, b1, w2, b2, w3, b3 = build_cleanroom_weights()
        self.c1 = nn.Conv2d(1, 16, 3, padding=1)
        self.c2 = nn.Conv2d(16, 16, 3, padding=1)
        self.c3 = nn.Conv2d(16, 4, 3, padding=1)
        with torch.no_grad():
            self.c1.weight.copy_(torch.from_numpy(w1)); self.c1.bias.copy_(torch.from_numpy(b1))
            self.c2.weight.copy_(torch.from_numpy(w2)); self.c2.bias.copy_(torch.from_numpy(b2))
            self.c3.weight.copy_(torch.from_numpy(w3)); self.c3.bias.copy_(torch.from_numpy(b3))

    def forward(self, x):
        base = F.interpolate(x, scale_factor=2.0, mode="bilinear", align_corners=False)
        f = F.relu(self.c1(x))
        f = F.relu(self.c2(f))
        res = F.pixel_shuffle(self.c3(f), upscale_factor=2)
        return torch.clamp(base + res, 0.0, 1.0)

model = CleanThermalSR2x().eval()
traced = torch.jit.trace(model, torch.rand(1, 1, 192, 256))
mlmodel = ct.convert(
    traced,
    convert_to="mlprogram",
    compute_precision=ct.precision.FLOAT16,
    minimum_deployment_target=ct.target.iOS17,
    inputs=[ct.TensorType(name="thermal_lr", shape=(1, 1, 192, 256), dtype=np.float32)],
    outputs=[ct.TensorType(name="thermal_hr", dtype=np.float32)]
)
mlmodel.save("ios/Aether/Resources/AetherSR2x.mlpackage")
```

### 5.2 Swift Sanity-Probed Tier Cascade (`ANE -> Metal GPU -> CPU`)
Mirror `NpuUpscaler.kt` with a synthetic ramp probe before accepting `.all` (ANE):

```swift
import CoreML

enum AneBackendPref { case auto, ane, gpu, cpu }

func loadVerifiedModel(pref: AneBackendPref) throws -> (MLModel, Double) {
    let url = Bundle.main.url(forResource: "AetherSR2x", withExtension: "mlmodelc")!
    let tiers: [MLComputeUnits] = switch pref {
    case .auto: [.all, .cpuAndGPU, .cpuOnly]
    case .ane:  [.all, .cpuOnly]
    case .gpu:  [.cpuAndGPU, .cpuOnly]
    case .cpu:  [.cpuOnly]
    }
    for tier in tiers {
        let cfg = MLModelConfiguration()
        cfg.computeUnits = tier
        if let m = try? MLModel(contentsOf: url, configuration: cfg),
           let probeMs = runRampSanityProbe(m) {
            return (m, probeMs)
        }
    }
    throw NSError(domain: "ThermalSR", code: -1)
}
```

---

## 6. AVFoundation MSX, Stepless Torch, Low-Light Boost & LiDAR Auto-Parallax

iOS provides superior camera/flash primitives compared to Android — **without requiring root**:

1. **Zero-Copy Visible Luma (`AVCaptureVideoDataOutput`):** Request `kCVPixelFormatType_420YpCbCr8BiPlanarFullRange` (`.builtInWideAngleCamera`, `640x480` preset), lock base address of plane `0` (Y-plane), and either pass `CVPixelBufferGetBaseAddressOfPlane(buf, 0)` directly into our `dde_colormap_msx` Metal texture via `CVMetalTextureCacheCreateTextureFromImage`, or copy Y bytes into `NativeEngineHost`.
2. **Stepless Rear Torch Dimmer (Native!):** Unlike older Android Camera2 APIs that were on/off only, EVERY modern iPhone/iPad supports continuous hardware PWM/current dimming from `0.01` to `1.00`:
   ```swift
   try device.lockForConfiguration()
   if level <= 0.005 {
       device.torchMode = .off
   } else {
       try device.setTorchModeOn(level: max(0.01, min(1.0, level)))
   }
   device.unlockForConfiguration()
   ```
3. **Low-Light MSX Gain Boost:** Boost ISO/exposure via `device.setExposureTargetBias(1.5)` or `device.setExposureModeCustom(duration: ..., iso: min(device.activeFormat.maxISO * 0.65, 3200))` for crisp structural edges in dark mechanical rooms.
4. **Pro LiDAR Auto-Parallax (iPhone/iPad Pro Bonus):** Pair `AVCaptureDevice.DeviceType.builtInLiDARDepthCamera` with `AVCaptureDataOutputSynchronizer`. Sample center depth $d$ (in meters) and compute dynamic parallax offset $\Delta u \approx \frac{b}{d \cdot \tan(\text{FOV}/2)}$ (where $b \approx 0.035\text{ m}$ baseline between rear lens and plugged-in bottom USB-C thermal dongle) automatically!

---

## 7. SwiftUI Architecture, 40 Themes, Brand Portability & File Compatibility

1. **UI / HIG Adaptation (Do NOT Copy Android Chrome Blindly):**
   - On **iPhone**: Bottom native `TabView` (`Live`, `Gallery`, `Themes`, `Settings`), collapsible bottom inspector `.sheet(detents: [.medium, .large])` over the hero `MTKView`, SF Symbols (`thermometer.medium`, `photo.on.rectangle`, `paintpalette`, `gearshape`), haptic feedback (`UIImpactFeedbackGenerator(style: .light)` on probe snap & `medium` on capture).
   - On **iPad**: `NavigationSplitView` / compact floating rail + persistent `340 pt` right Inspector column matching our tablet Operate aesthetic.
   - Apply `monospacedDigit()` (iOS equivalent of `tnum`) to every live readout, colorbar tick, and ROI temperature pill.
2. **All 20 Dark + 20 Light Themes:** Port `AppPalettes` from [Palettes.kt](file:///data/home/ThermalCam/android/app/src/main/java/net/nateshome/thermal/ui/theme/Palettes.kt) 1:1 into `ThemeCatalog.swift` with exact hexes and WCAG contrast adjustment, adding an **iOS System Accent** toggle (`Color.accentColor`) alongside the 40 palettes (just like Material You on Android).
3. **1-Line Brand Portability (`brand/brand.properties` -> `Brand.xcconfig`):**
   Add a small Xcode Pre-Action / Run Script reading `brand/brand.properties` into `ios/Generated/Brand.xcconfig`:
   ```sh
   set -a; . ../brand/brand.properties; set +a
   cat > ios/Generated/Brand.xcconfig <<EOF
   APP_DISPLAY_NAME = $name
   PRODUCT_BUNDLE_IDENTIFIER = $applicationId
   APP_REPO = $repo
   EOF
   ```
   Reference `$(APP_DISPLAY_NAME)` in `Info.plist` `CFBundleDisplayName` and a generated `Brand.swift`.
4. **100% Cross-Compatible `AETHERIR` Captures & PDF Reports:**
   Since `embedRadiometricApp2IntoJpeg` and `extractRadiometricApp2FromJpeg` come straight from shared `ThermalCore` (`radiometric_io.cpp`), a radiometric `.jpg` captured on your Xiaomi Pad 8 Pro opens with full 14-bit NUC counts, emissivity editing, and spot probing on your iPhone (and vice versa!). Use `UIGraphicsPDFRenderer` + `UIActivityViewController` to generate matching A4 inspection PDFs.

---

## 8. Obtainium Equivalent on iOS — AltStore / SideStore Repo & GitHub CI

Configure GitHub Actions to produce an unsigned `.ipa` (and `.tipa` for TrollStore) on every release tag alongside the Android APK, plus publish `docs/altstore-source.json`:

```json
{
  "name": "Aether Releases",
  "identifier": "net.nateshome.thermal.source",
  "apps": [
    {
      "name": "Aether",
      "bundleIdentifier": "net.nateshome.thermal",
      "developerName": "nphil",
      "localizedDescription": "High-performance Radiometric Thermal Camera for Revasri R-T256",
      "versions": [
        {
          "version": "1.0.0",
          "date": "2026-12-07",
          "downloadURL": "https://github.com/nphil/aether/releases/download/v1.0.0/Aether-1.0.0.ipa",
          "size": 0
        }
      ]
    }
  ]
}
```

Paste `https://raw.githubusercontent.com/nphil/aether/main/docs/altstore-source.json` into **SideStore** or **AltStore** -> automatic sideloaded updates matching Android Obtainium!
