# Revasri R-T256 Read-Only Firmware Probe & GPU/NPU Super-Resolution Pipeline

**Scope & Evidence Standard:** This report documents (1) the strictly read-only USB firmware/control probe executed live against the **Revasri R-T256** (`04b4:000a`, `SN=C501000-ABI0797`) attached to the **Xiaomi Pad 8 Pro**, and (2) the clean-room **16-frame Multi-Frame Sub-Pixel Super-Resolution (MFSR) + noise-cored DDE** prototype on real captured 14-bit frames, plus the production **Vulkan 1.3 + Hexagon NPU (QNN HTP)** architecture for Phase 2. Every fact is explicitly tagged as `[Observed]`, `[Inferred]`, or `[Unknown]`.

---

## 1. USB Attachment Topology (Browser vs. Container vs. Tablet)

- `[Observed]` **Linux Container USB Visibility:** Before probing, inspecting the local Linux container showed `/dev/bus/usb/` does not exist in this container, no `ttyUSB*`/`ttyACM*`/`hidraw*` nodes are present, and the two `vhci_hcd` USB/IP virtual root hubs (`usb3`, `usb4`) show no attached devices. Thus, connecting a USB device to the local browser WebUSB session does **not** expose a raw USB device node inside this agent container.
- `[Observed]` **Xiaomi Pad 8 Pro Live Attachment:** Querying `/sys/bus/usb/devices/` over SSH on the tablet confirmed the camera remained attached at `/sys/bus/usb/devices/1-1` (`04b4:000a Thermal Camera`, bus `001` dev `002`, High-Speed `480 Mbps`, `usb 2.00`, `bcdDevice=0101`), allowing direct root `usbfs` (`/dev/bus/usb/001/002`) probing via Android NDK binary [rt256_fw_probe.c](file:///data/home/ThermalCam/tools/rt256-probe/rt256_fw_probe.c) without modifying tablet bootloaders or app data.

---

## 2. Strictly Read-Only USB Firmware & Control Probe (`rt256_fw_probe`)

### 2.1 Safety Guarantees
- `[Observed]` The NDK probe tool enforces `assert((bRequestType & 0x80) == 0x80)` in `ctrl_in()` so **zero** host-to-device (`OUT`: `0x40`, `0x41`, `0x21`) control requests, **zero** unknown `EP 0x06` opcodes, and **zero** `EP 0x01` bulk writes can ever be transmitted—protecting factory blackbody flash calibration tables.
- `[Observed]` Temporary device files in `/data/local/tmp/` on the tablet were deleted and verified absent (`ls -la /data/local/tmp`) after pulling captures into [re/fw_probe/](file:///data/home/ThermalCam/re/fw_probe/fw_probe.log).

### 2.2 Probe A–E Observed Results ([fw_probe.log](file:///data/home/ThermalCam/re/fw_probe/fw_probe.log))

| Probe | Target / Request | Result | Key Data / Significance |
|---|---|---|---|
| **A1** | `GET_DESCRIPTOR` (`DEVICE`, `CONFIG`, `DEV_QUALIFIER`, `OTHER_SPEED_CFG`) | `ACK` | `CONFIG` = `64` B ([desc_config.bin](file:///data/home/ThermalCam/re/fw_probe/desc_config.bin)); `DEV_QUAL` (`10` B) & `OTHER_SPEED` (`9` B) present (`High-Speed` / `Full-Speed` dual config); `BOS` (`0x0F`) -> `EPIPE` (`32`, Broken pipe) |
| **A2** | `STRING[0..5]` | `ACK` | `STRING[0]` `0x0409` (`en-US`); `STRING[1]`=`"REVASRI"`; `STRING[2]`=`"Thermal Camera"`; `STRING[3]`=`"C501000-ABI0797"`; `STRING[4]`=`"iAP Interface"`; `STRING[5]`=`"com.white.ThermPalProtocol"` |
| **A3** | `STRING[6..16]` & `STRING[0xEE]` (MS OS) | `ACK` (`64` B each) | `[Observed]` Every out-of-range index returns 64 bytes of zero-padded memory containing `"PalProtocol"` at offset `0x20..0x35` — an out-of-bounds string descriptor lookup leak in USB descriptor firmware |
| **A4** | `DFU_FUNC_DESC (0x21)` (`0x80`/`0x81`, IF0/IF1) | `EPIPE` (`32`) | No DFU functional descriptor advertised |
| **A5** | `GET_STATUS` (`0x80`/`0x81`/`0x82` on Dev, IF0/1, all 4 EPs) | `ACK` (`2` B) | All `0x0000` (bus-powered, no remote wakeup, no halted endpoints) |
| **B** | Class `0xA1` (`DFU_GETSTATUS 0x03`, `DFU_GETSTATE 0x05`) on IF0 & IF1 | `EPIPE` (`32`) | Standard USB DFU runtime interface is not implemented |
| **C1** | `0xC0` `bRequest=0xA0` (`wValue=0x0000..0x3FC0`, `64` B chunks) | `ACK` (`16,384` B) | Saved to [dump_rtc0_req_a0.bin](file:///data/home/ThermalCam/re/fw_probe/dump_rtc0_req_a0.bin) (`sha256: 61ad00170741169401a96ba11a216339568dcec9ac9f8b8692d4e294a0932ca9`); see Section 2.3 |
| **C2** | `0xC0` `0xA1..0xAF`, `0x80..0x8F`, `0xB0..0xBF`, `0xE0..0xFF` & `0xC1` `0x02..0x07`, `0x0C..0x0F`, `0x80..0x8F` | `EPIPE` (`32`) | Cypress FX EEPROM read commands (`0xA2`, `0xA9`) and unmapped vendor IN reads all STALL safely |
| **C3** | `0xC0`/`0xC1` `0x08`, `0x0A` vs `0x01`, `0x09`, `0x0B` | Mixed | `0xC0 0x08`->`0x01`, `0xC0 0x0A`->`0x00`, `0xC1 0x08`->`0x00`, `0xC1 0x0A`->`0x00`; `0x01`/`0x09`/`0x0B` return `ETIMEDOUT` (`110`). `[Inferred]` Firmware EP0 dispatcher switches on `bRequest` alone for `GET_CONFIGURATION` (`0x08`) / `GET_INTERFACE` (`0x0A`), ignoring vendor `bRequestType` bits |
| **D** | Passive `IF1` Bulk IN read (`EP 0x81`, `300 ms`) | `ACK` (`6` B) | Immediately returned **`ff 55 02 00 ee 10`** ([bulk_if1.bin](file:///data/home/ThermalCam/re/fw_probe/bulk_if1.bin)) — the standard **Apple iAP2 link-detect packet** |
| **E** | Post-probe `IF0 Alt1` stream health check (`EP 0x82`) | `3/3` clean frames | Captured `3/3` aligned `100,352`-B frames in `31` reads ([health_frame0.bin](file:///data/home/ThermalCam/re/fw_probe/health_frame0.bin)): `r192[0]=6046` (`scene_mean`), `r192[1]=8191..8192` (`FPA_raw`), `r193[0]=2000` (`shutAvg`), `r193[1]=401` (`shut_raw`), `r194[0]=13635` |

### 2.3 Analysis of `0xC0 0xA0` (`dump_rtc0_req_a0.bin`) & Next Firmware Paths
- `[Observed]` Although the camera `ACK`ed every 64-byte `0xC0 0xA0` IN read across `wValue = 0x0000..0x3FC0` (`16,384` B total), binary inspection confirms it is **not** executable MCU/FX2LP firmware code or readable flash ROM:
  - Across `8,192` little-endian `uint16_t` words, only **647 constant runs** appear, with just **72 distinct byte values** and zero meaningful firmware strings.
  - Three single `uint16_t` values dominate the dump: `0xb182` (`2,871` occurrences, 35.0%), `0xc083` (`1,735`, 21.2%), and `0x7448` (`767`, 9.4%), repeating in contiguous blocks of ~4–20 identical `uint16_t` words per step (e.g., `chunk 0` contains only `[0xd086 x 14, 0xd084 x 18]`).
  - `[Inferred]` This matches unclocked/live 16-bit internal hardware bus, ADC/FIFO sampling, or EP0 shadow-buffer mirroring during a `0xA0` read loop rather than static EEPROM/RAM code image extraction.
- `[Observed]` **Hardware Limits & Remaining Firmware Dump Paths:**
  - Sensor physics: `R-T256` already streams the full `256x192` physical FPA array (unlike `R-T160`, where `Camera+` applies `cropKValueCenter` from row `36`, col `48`), so >`256x192` raw sensor readout does not exist in silicon; neither APK nor USB exposes an undocumented 50 Hz or raw-sensor overclock opcode (50 Hz in `libirOpencl.so` corresponds to separate hardware IDs).
  - Non-destructive USB read probes (`DFU`, `0xA2`/`0xA9` EEPROM, `0xC0`/`0xC1`) confirm firmware binaries cannot be dumped cleanly over stock USB endpoints without risking an unknown `OUT` command. The two remaining safe routes for full firmware RE are:
    1. **Windows `ThermPal` Software Package:** Inspect PC updater DLLs/binaries for documented vendor update/read opcodes (`EP 0x06` or `IF1` iAP2 custom session `com.white.ThermPalProtocol`) or embedded `.bin`/`.img` payloads.
    2. **Physical SOIC-8 SPI NOR Flash Clip Read:** Open the housing and read the external SPI flash chip externally with a SOIC-8 clamp (`3.3V` logic analyzer / CH341A with `3.3V` mod) while the camera is unpowered — 100% read-only and preserves factory blackbody calibration.

---

## 3. Multi-Frame Sub-Pixel Super-Resolution (MFSR) Prototype (`demo_mfsr.py`)

### 3.1 Pipeline Implementation ([demo_mfsr.py](file:///data/home/ThermalCam/tools/rt256-probe/demo_mfsr.py))
- `[Observed]` Input data: `16` consecutive real 14-bit frames (`stream_100.bin[40..55]`), factory Q14 `K` gain (`k_table.bin`), and closed-shutter `B` reference (`shutter_35.bin[18..21]`), with telemetry verifying Range 120 (`r193[0] = 6000`, `r192[0] = 6604`, `r192[1] = 8309`, `r193[1] = 404`).
- **Stage 1 — Clean-Room Linear NUC:** Float NUC `6000 + ((raw - B) * K) / 16384` (avoiding 1-ADU premature quantization), 8-neighbor dead-pixel heal at `K == 0` (`(14, 105)` and `(10, 171)`), and high-pass column FPN destriping (`|delta| <= 32` step estimation minus a 17-column moving-average baseline to preserve true horizontal scene thermal gradients).
- **Stage 2 — Inverse-Compositional Sub-Pixel Lucas-Kanade Alignment:** Computes spatial gradients once on reference frame `40` (`28,674` active pixels where `gx^2 + gy^2 >= 4.0`), removes inter-frame global mean drift, and solves `12`-iteration Huber-IRLS (`delta = 10.0` ADU) `2x2` Gauss-Newton translation `(dx, dy)` per frame, falling back cleanly if aligned RMSE fails to improve.
- **Stage 3 — `512x384` (2x) Sub-Pixel Gaussian Splatting:** Maps each native pixel `(u, v)` of frame `k` onto reference high-res grid `(2*(u - dx_k), 2*(v - dy_k))` via normalized `4x4` separable Gaussian accumulation (`sigma_hr = 0.42` HR px = `0.21` native px).
- **Stage 4 — Noise-Cored Bilateral DDE Sharpening:** Splits `512x384` MFSR output with a `5x5` edge-preserving bilateral filter (`sigma_s = 1.35`, `sigma_r = max(14, 0.085 * span)`) and applies a smooth coring curve (`eff_gain = 0.65 + (2.8 - 0.65) * d^2 / (d^2 + 1.1^2)`) so flat-zone FPN stays quiet while true structural thermal boundaries receive `~2.8x` crisp detail boost.

### 3.2 Empirical Quantitative Results

| Metric | Single-Frame `2x` Bilinear (Frame 40) | `16`-Frame MFSR (`512x384`) | `16`-Frame MFSR + Cored DDE |
|---|---|---|---|
| **Temporal Noise RMS (ADU)** | `2.489` | `0.522` *(Even/Odd 8f split `0.738 / sqrt(2)`)* | — |
| **Effective NETD** *(at `33.41 mK/ADU`)* | `~83.2 mK` | **`~17.4 mK` (`4.77x` SNR gain)** | — |
| **Quiet `32x32` Tile Spatial Std (ADU)** | `1.976` | **`1.373`** *(-30.5% spatial grain)* | `2.134` *(sharpened)* |
| **Top-5% Edge Sobel Gradient (ADU)** | `3.926` | `2.519` | **`4.322` (`+10.1%` vs Bilinear)** |
| **Mean Abs Laplacian Energy (ADU)** | `2.316` | `1.951` | **`3.268` (`+41.1%` vs Bilinear)** |
| **LK Sub-Pixel Jitter Tracked** | Reference `(0, 0)` | `dx in [-0.040, +0.048] px`, `dy in [-0.243, +0.062] px` | Avg align RMSE `3.61 -> 3.46` ADU |

- `[Observed]` Visual inspection of [mfsr_comparison.png](file:///data/home/ThermalCam/re/captures/mfsr_comparison.png) confirms `Panel 1` exhibits coarse blotchy thermal shot noise across the `[5599.4, 5655.3]` ADU (`~1.87°C`) desk scene, `Panel 2` eliminates the temporal grain cleanly while keeping curved edges smooth, and `Panel 3` restores sharp structural seams and hot-zone textures (`+10.1%` Top-5% edge gradient) without ringing halos.
- `[Inferred]` Because `stream_100.bin[40..55]` came from a stationary bench hold with tiny `0.24 px` vertical micro-drift, the `4.77x` SNR jump comes primarily from temporal multi-frame noise averaging plus fractional sub-pixel phase fill; **handheld tablet panning/breathing (`0.5–1.5 px` across both axes)** fills all `(0.0, 0.5)` fractional sub-pixel phases directly on GPU.

---

## 4. Phase 2 Production Architecture: Vulkan 1.3 + Hexagon QNN HTP + CameraX MSX

```
USB EP 0x82 (25 Hz, 14-bit Raw + Rows 192..195)
   │
   ├──► [Immortal Native Ring Buffer: Linear NUC Float16/Int32 256x192]
   │        ▲
   │        └── RADIOMETRIC METER / ROI / ISOTHERM / MIN-MAX ENGINE (PURE NATIVE 256x192 ADU ONLY)
   │
   └──► [Vulkan 1.3 Compute Pipeline @ 120/144 Hz Choreographer Display Loop]
            │  (Gyro IMU rotation hint + 2-level LK/Patch-Optical-Flow + Huber Outlier Gate)
            ├─► 1. Sub-Pixel Warp & Normalized Splatting into persistent 512x384 FP16 accumulator
            ├─► 2. [Optional NPU Toggle] Qualcomm QNN HTP v79 (Hexagon NPU):
            │        FP16->INT8 2x Residual Deconvolution & De-stripe Refinement (512x384)
            ├─► 3. Noise-Cored Bilateral DDE + Auto-AGC / Manual Span Mapping -> 256-entry LUT
            └─► 4. CameraX Visible High-Pass Edge Overlay (MSX / Parallax-calibrated UV offset)
```

### Key Production Engineering Rules
1. **Strict Radiometric Isolation Invariant:** Spot temperature readouts, area boxes, line profiles, alarms, and recorded `.irraw` metadata **MUST read exclusively from the pristine native `256x192` linear NUC buffer**, never from the MFSR accumulator, DDE sharpened layer, or QNN NPU output (which enhance perceptual edges/contrast rather than preserving radiometric blackbody linearity).
2. **Real-Time Rolling Ring Buffer (Zero Latency Lag):** Rather than batching 16 frames (`640 ms` latency), maintain an **exponentially decayed Huber-weighted `512x384` accumulator** (`alpha = 0.20..0.35`, modulated downward per pixel when local residual `|warped - accum| > 3 * sigma_netd` so fast-moving hands/targets do not ghost!).
3. **Tablet Motion & Rolling-Global Fusion:** Combine `SensorManager` (`TYPE_GYROSCOPE_UNCALIBRATED`) angular velocity over the `40 ms` frame interval as an affine initial guess `(dx0, dy0, dtheta)` before running a Vulkan compute subgroup reduction for `3x3` Lucas-Kanade refinement (`dx, dy, rotation`), allowing handheld sub-pixel and multi-pixel stabilization without ghosting.
4. **Hexagon NPU (`QNN HTP v79`) Budget:** At `512x384`, target a lightweight INT8-quantized residual block fitting inside a low-millisecond budget (compared against the `40 ms` `25 Hz` thermal arrival cadence), freeing Adreno GPU shaders to compose HUD charts, waveforms, MSX edge overlays, and Material 3 Expressive animations smoothly at locked **120/144 fps**.
5. **Cross-Platform iPhone Parity Path:** Every probe finding from Session 2 directly de-risks the later iOS port:
   - USB `IF1` natively speaks **Apple iAP2** (`ff 55 02 00 ee 10`) under MFi External Accessory protocol **`com.white.ThermPalProtocol`**.
   - The identical 4-stage pipeline (`256x192` linear radiometric truth + `512x384` `Metal` compute MFSR + cored DDE + CoreML ANE residual SR + ARKit/AVFoundation MSX) maps 1:1 from Vulkan/QNN to Apple `Metal` / `CoreML` using the same shared C++20 NUC/thermometry library.
