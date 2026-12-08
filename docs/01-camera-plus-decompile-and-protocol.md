# 01 — `Camera+` (`com.inreii.neutralapp`) Decompile & Revasri R-T256 Wire Protocol

> **REA Evidence Standard:** Every claim below is separated into **Observed** (directly read from the pulled APK, JADX Java sources, Ghidra 12.1.4 native decompiles, ELF `.rodata`, or live USB captures from `04b4:000a`), **Inferred** (engineering deduction directly implied by observed code/captures), or **Unknown / Unverified** (not observed in the current artifacts). Clean-room policy: this document specifies protocol, data formats, and math only; proprietary vendor `.so` binaries and encrypted `.abc`/`.abd` TNN weights will not be redistributed.

---

## 1. APK Provenance & Manifest Profile (Observed)

| Artifact / Field | Observed Value | Source |
|---|---|---|
| Installed package | `com.inreii.neutralapp` (`versionCode=9`, `versionName=1.0.2.25121301`) | Tablet `dumpsys package` |
| APK path & size | `/data/home/ThermalCam/re/apk/base.apk` (`91,376,283` bytes) | Pulled from Xiaomi Pad 8 Pro |
| APK SHA-256 | `b80a3023d55d23e5994cc8b58fd32e8a75c56e99163aa629371ebc7c5a0e1d57` | `sha256sum` |
| Signing certificate (v2) | `CN=WX, O=WX, L=HeiFei, ST=AnHui` (`sha256: eb399722...`) | [apk-signature.json](file:///data/home/ThermalCam/re/rea/apk-signature.json) |
| SDK versions | `minSdkVersion=24`, `targetSdkVersion=35` | [AndroidManifest.xml](file:///data/home/ThermalCam/re/jadx/resources/AndroidManifest.xml) |
| Active streaming activity | `com.inreii.temperaturemeasurement.f2Plugin.SqlMainActivity` | [SqlMainActivity.java](file:///data/home/ThermalCam/re/jadx/sources/com/inreii/temperaturemeasurement/f2Plugin/SqlMainActivity.java) |
| UI scaling hack | `me.jessyan.autosize` (`design_width_in_dp=390`, `design_height_in_dp=844`) | [AndroidManifest.xml](file:///data/home/ThermalCam/re/jadx/resources/AndroidManifest.xml) |
| Orientation lock conflict | `SqlMainActivity` is forced `landscape`; settings/album/parameter sub-activities force `portrait` | [AndroidManifest.xml](file:///data/home/ThermalCam/re/jadx/resources/AndroidManifest.xml) |

### Supported Devices & Native Libraries

From [DeviceModel.java](file:///data/home/ThermalCam/re/jadx/sources/com/inreii/common/DeviceModel.java) and [UVCCamera.java](file:///data/home/ThermalCam/re/jadx/sources/com/serenegiant/usbdr/UVCCamera.java):
- Vendor model constants: `NT160="N-T160"`, `NT256="N-T256"`, `RT160="R-T160"`, `RT256="R-T256"`, `ThermPal="Thermal Camera"`, plus legacy paths `F1`, `F2`, `CP13_10`, `WP09_10`.
- Extracted `arm64-v8a` shared libraries analyzed via `readelf`, `strings`, and Ghidra 12.1.4 headless ([re/ghidra/out](file:///data/home/ThermalCam/re/ghidra/out)):
  - `libusb100_dr.so`: libusb fork with `libusb_set_device_fd` (`android_usbfs_backend`) for Android USBManager FD injection.
  - `libuvc_dr.so`: libuvc fork (`394K` decompile; not used for `04b4:000a` packet transport, which bypasses libuvc and uses Java `UsbDeviceConnection.bulkTransfer`).
  - `libUVCCamera_dr.so`: JNI bridge (`0xda` / `218` methods registered to `com/serenegiant/usbdr/UVCCamera`), `ALCall` (active path for `R-T256`), `F1_crop`, and legacy `UVCPreviewIR` / Artosyn `executeCmd`.
  - `libbasicAL.so`: `ALCall` image processing & radiometry engine (`dataCheck`, `kbAdjust`, `callFindBadPix`, `processFindBadK`, `removeStripe`, `temporalFilter` via Halide `tif_optimized`, `BFG` via Halide `BFG_armlinux`, `Compute`, `maptoPalette`, `SetUserPalette`, `SetDivTemp`, `thermometryT4Line`, `distanceFix`, `thermometrySearch`).
  - `libthermometry_dr.so`: standalone radiometric LUT (`thermometryT4Line_XWild`, `thermometrySearch_XWild`, `ComparePN` checking `"312"`/`"DX300"`).
  - `libirOpencl.so`: dynamic OpenCL loader (`dlopen("/system/vendor/lib64/libOpenCL.so")`, explicitly rejects PowerVR) running 2 kernels: `bilateralBlur` and `gaussianBlur` (shr `>> 7`, clamp `[-30, +30]`).
  - `libtnnSdk.so`: Tencent TNN super-resolution wrapper (`HDInitFile`, `HDConvert`).

---

## 2. Live USB Descriptors & Transport Layout (Observed)

Live dump from sysfs (`/sys/bus/usb/devices/1-1`) and `USBDEVFS_CONTROL` in [probe.log](file:///data/home/ThermalCam/re/captures/probe.log):

- **Device Descriptor (`18` bytes):** `12 01 00 02 00 00 00 40 b4 04 0a 00 01 01 01 02 03 01`
  - USB 2.0 High-Speed (`480 Mbps`), `idVendor = 0x04b4` (Cypress/Infineon VID reused), `idProduct = 0x000a`, `bcdDevice = 0x0101`, `bNumConfigurations = 1`.
  - Strings (`lang=0x0409`): `[1]="REVASRI"`, `[2]="Thermal Camera"`, `[3]="C501000-ABI0797"`, `[4]="iAP Interface"`, `[5]="com.white.ThermPalProtocol"`.
  - `BOS` descriptor returns `EPIPE` (`Broken pipe` — standard for pure USB 2.0 device).
- **Configuration Descriptor (`64` bytes, `bMaxPower = 0xfa` = `500 mA`):**
  - **Interface 0 (`com.white.ThermPalProtocol`) — Active Android Thermal Transport:**
    - `AltSetting 0`: Class `0xFF`, Subclass `0xF0`, Protocol `0x01`, `0` endpoints.
    - `AltSetting 1`: Class `0xFF`, Subclass `0xF0`, Protocol `0x01`, `2` endpoints:
      - `EP 0x82`: **Bulk IN**, `wMaxPacketSize = 512` bytes.
      - `EP 0x06`: **Bulk OUT**, `wMaxPacketSize = 512` bytes.
  - **Interface 1 (`iAP Interface`) — Apple MFi iAP Transport:**
    - `AltSetting 0`: Class `0xFF`, Subclass `0xF0`, Protocol `0x00`, `2` endpoints:
      - `EP 0x81`: **Bulk IN**, `wMaxPacketSize = 64` bytes.
      - `EP 0x01`: **Bulk OUT**, `wMaxPacketSize = 64` bytes.

> **Key Architectural Fact:** Despite `UVCCamera` class names, the Revasri R-T256 is **NOT** a UVC (`0x0E`) isochronous video class device. It uses vendor-specific **Bulk transfers** on Interface `0` AltSetting `1`. Neither Android `Camera2` external UVC nor Linux `uvcvideo` binds to it (`USBDEVFS_GETDRIVER` returns `errno=61 ENODATA`).

---

## 3. Packet Framing, K-Table & Command Wire Protocol (Observed)

### 3.1 Bulk IN Video Framing (`EP 0x82`)
Observed from `SqlMainActivity.java` (lines 312–353, 2415–2460), `ALCall::getNUCdata` ([libUVCCamera_dr.so.c](file:///data/home/ThermalCam/re/ghidra/out/libUVCCamera_dr.so.c#L63959-L64146)), and verified against [stream_100.bin](file:///data/home/ThermalCam/re/captures/stream_100.bin):

- Each frame is transmitted as **7 consecutive Bulk IN transfers** of **14,348 bytes**:
  - Total wire frame = `7 * 14,348 = 100,436` bytes.
  - Each packet has a **12-byte header** (`bytes[0..11]`) + **14,336-byte payload** (`28 rows * 256 px * 2 bytes`, little-endian `uint16`).
  - Stripped frame = `7 * 14,336 = 100,352` bytes = **`256 x 196` `uint16_t` LE**:
    - Rows `0..191` (`98,304` bytes = `49,152` pixels): raw 14-bit sensor pixel values (`0..16383`, `< 0x4000`).
    - Rows `192..195` (`2,048` bytes = `4 * 256` `uint16_t`): embedded frame telemetry and radiometric calibration block.

| Byte Offset | Size | Video Packet Value (Observed) | K-Table Packet Value (Observed) | Meaning |
|---|---|---|---|---|
| `0x00` | 1 | `0x0c` (12) | `0x0c` (12) | Header length (`HEADER_SIZE = 12`) |
| `0x01` | 1 | Packets `0..5`: `0x8c` (even) or `0x8d` (odd); Packet `6`: `0x8e` (even) or `0x8f` (odd) | `0x8c..0x8f` framing tags | Frame toggle & end-of-frame marker (`0x8c->0x8e`, `0x8d->0x8f`) |
| `0x02..0x05` | 4 (`u32 LE`) | Camera monotonic millisecond tick (`~+5..6 ms`/pkt, `~+40 ms`/frame -> 25 Hz) | Camera ms tick | Hardware frame/packet timestamp (`0x0019c599 -> 0x0019c5c1` = `+40 ms`) |
| `0x06` | 1 | `0x01` | `0x02` | Packet stream type (`1` = video/telemetry, `2` = K-value row) |
| `0x07` | 1 | `0x00` | `0x01..0xc0` (1..192) | K-table row index (1-based) |
| `0x08..0x0b` | 4 (`u32 LE`) | `1, 29, 57, 85, 113, 141, 169` | `0x00000000` | 1-based starting row index of this 28-row video slice |

### 3.2 Bulk IN K-Table Readout (`0x8081`)
Observed in [k_headers.txt](file:///data/home/ThermalCam/re/captures/k_headers.txt) and [k_table.bin](file:///data/home/ThermalCam/re/captures/k_table.bin):
- Sending `0x8081` causes the camera to inject **192 packets** (`pkt[6] == 2`, `pkt[7] == 0x01..0xc0`) into the `EP 0x82` IN stream (interleaved with up to a few in-flight `pkt[6] == 1` video packets: `non_k=3` observed).
- Each K-packet on USB still transfers **`14,348` bytes** (padding after byte `524` is all `0x00`, `extra_nz=0` verified across all 192 packets).
- Payload `pkt[12..523]` (`512` bytes = `256` `uint16_t` LE) is 1 row of gain coefficients in **Q14 fixed-point** (`0x4000 = 16384 = 1.0x`), totaling `192 * 512 = 98,304` bytes. Pixels with `K[i] == 0` indicate factory-masked dead/bad pixels.

### 3.3 Bulk OUT Commands (`EP 0x06`)
Observed across [SqlMainActivity.java](file:///data/home/ThermalCam/re/jadx/sources/com/inreii/temperaturemeasurement/f2Plugin/SqlMainActivity.java#L2951-L3078) and [SqlMainActivity$mBroadcastReceiver$1.java](file:///data/home/ThermalCam/re/jadx/sources/com/inreii/temperaturemeasurement/f2Plugin/SqlMainActivity$mBroadcastReceiver$1.java#L85-L102):

Every verified host command is a **2-byte big-endian** write on Bulk OUT `0x06`:

| Command (16-bit BE) | Wire Bytes | Decimal in Java | Action & Observed Hardware Behavior |
|---|---|---|---|
| `0x8000` | `80 00` | `32768` | **Execute mechanical shutter / NUC flag.** Paddle closes cleanly by frame 1 (~40 ms), holds closed uniformly across frames `1..22` (~880 ms), reopens at frame `23` (~920 ms). Vendor `Camera+` auto-fires every 90 s. |
| `0x8081` | `80 81` | `32897` | **Read K-table.** Streams 192 packets (`pkt[6] == 2`, 512 B/row @ `+12`, total 98,304 B). |
| `0x8020` | `80 20` | `32800` | **Select high-gain range (`-20°C ~ 120°C`, SDK mode `120`).** Pixel spatial stdev quadruples (~4x sensitivity); settles over multiple seconds. `Camera+` waits `2 s` -> `setDeteMode(120)` and `8 s` -> `0x8000`. |
| `0x8021` | `80 21` | `32801` | **Select low-gain range (`120°C ~ 450°C`, SDK mode `400` / `NNTPReply.SERVICE_DISCONTINUED`).** Blanks pixel stream to `0` for ~53 frames (`~2.1 s`), updates `Row 193` `shutAvg = 2000` & low-gain quadratic constants (`a=0.011245`, `b=5.89534`). `Camera+` waits `2 s` -> `setDeteMode(400)` and `8 s` -> `0x8000`. |

*Unknown:* Whether undocumented `0x80xx` commands exist on `EP 0x06` inside camera MCU firmware (no other `sendCommand` values appear anywhere in `Camera+` APK; `executeCmd` in `libUVCCamera_dr.so` targets unrelated Artosyn hardware over interrupt `0x84`).

---

## 4. Stripped Telemetry Row Byte Map (Rows 192–195, Observed)

Verified byte-for-byte in [analyze_capture.py](file:///data/home/ThermalCam/tools/rt256-probe/analyze_capture.py) against live `stream_100.bin[50]` and `range400_60.bin[59]` (stripped offsets relative to row 192 = frame byte `98,304`):

| Row (Stripped Offset) | Field Offset | Type | Live Observed Value (`stream_100[50]`) | Verified Meaning |
|---|---|---|---|---|
| **Row 192** (`+0`) | `+0x00` (`w[0]`) | `u16 LE` | `6604` (`range400`: `12440`, `0` during blanking) | Live scene mean raw ADU |
| Row 192 | `+0x02` (`w[1]`) | `u16 LE` | `8309` (`28.17°C`) | FPA sensor raw ADC: $T_{\text{FPA}}(^\circ\text{C}) = \frac{\text{raw} - 8617}{-37.682} + 20.0$ |
| Row 192 | `+0x20` (`w[16]`) | `u16 LE` | `15792` (`range400`: `14534`) | Observed telemetry/ADC status word (*exact role Inferred*) |
| **Row 193** (`+512`) | `+0x00` (`w[0]`) | `u16 LE` | `6000` (`range400`: `2000`) | `shutAvg` (NUC pedestal target & `dataCheck` magic `1500`/`2000`/`6000`) |
| Row 193 | `+0x02` (`w[1]`) | `u16 LE` | `404` (`25.25°C`) | Shutter thermistor (`irPlatform=1`): $T_{\text{shut}} = \text{raw} \times 0.0625\,^\circ\text{C}$ (for `raw < 0x801`; negative encoding above `0x800`) |
| Row 193 | `+0x06..+0x19` | `5x float32 LE` | `[0.214807, 20.492048, 1e-5, 0.0077, 0.7087]` (`400`: `[0.011245, 5.89534, 1e-4, 0.0048, 0.66655]`) | Active range calibration coefficients: `a, b, ka, kb, kc` |
| Row 193 | `+0x1a` | `float32 LE` | `36.0` | High-range offset `cal_corr` (`thermometryT4Line` zeros for `width=256, mode=120`) |
| Row 193 | `+0x1e..+0x2b` | `4f + u16` | `25.0, 25.0, 0.45, 0.98, 1` | Factory default `T_refl, T_air, RH, emissivity, dist` |
| Row 193 | `+0x30..+0x3f` | `char[16]` | `"1.10.2025070715\0"` | Camera MCU/ISP firmware version (unstripped frame `+98948`) |
| Row 193 | `+0x40..+0x4f` | `char[16]` | `"C501000-ABI0797\0"` | Camera serial number |
| Row 193 | `+0x50..+0x5f` | `char[16]` | `"R-T256\0"` | Model / PN string (unstripped frame `+98980`) |
| **Row 194** (`+1024`) | `+0x00..+0x1f` | `char[16] x2` | `"C501000-ABI0797"`, `"R-T256"` | Duplicate Serial & PN read by `ComparePN` / `thermometryT4Line` |
| Row 194 | `+0x5f` | `int8` | `6` (`0.6°C`) | `shut_fix` (`fVar61`, overridden to `0.0` when `irPlatform & ~2 == 1`) |
| Row 194 | `+0x60..+0x89` | `float32...` | `0.214807, 20.492048, ...` | Persistent Low-Range (`120`) calibration table |
| Row 194 | `+0x8a..+0x9f` | `float32...` | `0.011245, 5.895340, 1e-4, 0.0048, 0.66655` | Persistent High-Range (`400`) calibration table |
| **Row 195** (`+1536`) | `+0x00..+0x1ff` | zeros | `all 0x00` | Unused padding row |

---

## 5. Processing Pipeline, Thermometry Math & Stock App Bugs (Observed)

### 5.1 NUC, Destripe, BFG-DDE & TNN Super-Res Pipeline (`ALCall` + `libbasicAL.so`)
1. **Shutter B-Table Capture:** After `ALCall::setCaliBvalue()` / `0x8000`, `ALCall::getNUCdata` skips `18` frames (`0..17`), then accumulates frames `18, 19, 20, 21` and shifts right by 2 (`sum >> 2`) to form `B[i]`.
2. **`dataCheck`:** Verifies telemetry `shutAvg ∈ {1500, 2000, 6000}` and checks image pixels `< 0x4000`.
3. **`kbAdjust` (Two-Point NUC):** For each pixel $i < W \times H$ with $\text{raw}_i < 16383$:
   $$\text{NUC}_i = \text{pedestal} + \left\lfloor \frac{(\text{raw}_i - B_i) \cdot K_i}{2^{14}} \right\rfloor, \qquad \text{pedestal} = \begin{cases} 6000 & \text{mode } 120 \\ 2000 & \text{mode } 400 \end{cases}$$
   Clamped to $[0, 16383]$.
4. **Dead-Pixel Healing (`callFindBadPix` / `processFindBadK`):** Any pixel where $K_i = 0$ is replaced by the integer mean of non-bad 8-neighbors (up to 64 bad pixels supported in stock `findBadPix`; our unit has 2 bad pixels at `(14,105)` and `(10,171)`).
5. **Column Destriping (`removeStripe`):** Computes column-to-neighbor horizontal deltas clamped to $|\Delta| \le 32$ and subtracts the column bias.
6. **Temporal Filter (`temporalFilter` -> Halide `tif_optimized`):** IIR blend with previous frame to cut temporal noise (~2x NETD reduction).
7. **Detail Enhancement (`BFG` CPU Halide vs `libirOpencl.so` GPU):**
   - `bilateralBlur`: 5x5 spatial/range bilateral filter on `ushort` NUC -> base layer.
   - `gaussianBlur`: 5x5 Gaussian blur (`sum >> 7`) subtracted from bilateral base -> high-pass detail layer clamped to `[-30, +30]`.
   - `Compute`: Histogram equalization (`CH1`/`CH2`) on base + `detailCoe * detail + 0.5`, clamped `0..255`.
8. **Palette Mapping (`maptoPalette` cases `0..15`):** `0`=WhiteHot (`SqlMainActivity`), `1`=BlackHot, `2`=RedHot (`hotRed`), `3`=Ironbow (`tiehong`), `4`=HighRainbow (`gaocaihong`), `5`/`6`=blackblueRainbow fwd/inv, `7`=hotRed_BB, `9`=Rainbow (`caihong`), `11`=IronGray (`tiehui`), `12`=MoHui (`mohuin`), `14`=IceFire (`coldblue`/`bingleng`), `15`=custom `UserPalette` (768 B via `SetUserPalette`).
9. **Super-Resolution (`libtnnSdk.so`):** `.abc`/`.abd` assets are XOR-obfuscated with ASCII of Java `new BigInteger(weirdIteratedMD5("ajksdfjks&^%$$^Q**")).toString(16)` (`"-6442293ff80ad39ceb37c0479e43aaad"` minus trailing `'d'`). Decoded `.abc` `.tnnproto` specs reveal:
   - `android_1.5_gan.abc`: `1x1x192x256` -> 1.5x `Resize` -> 2-layer 8-ch residual Conv -> `+ Resize(input, 1.5x)` -> `288x384`.
   - `filesx1_256_192_50fps_127_v0.1fta_250414.abc`: `1x1x192x256` -> 4-layer 16-ch Conv -> `DepthToSpace(2)` -> `+ Resize(input, 2x)` -> `384x512`.

### 5.2 Exact Radiometric Lookup Equation (`thermometryT4Line`)
For each 14-bit NUC index $u \in [0, 16383]$:
1. $T_{\text{FPA}} = \frac{\text{row192}[1] - 8617}{-37.682} + 20.0$, and for `irPlatform = 1`, $T_{\text{shut}} = \text{row193}[1] \times 0.0625\,^\circ\text{C}$.
2. `GetFix`: $\text{fix} = 170$ for `(width=256, mode=120)`, else $0$.
3. Effective FPA gain: $k_{\text{tot}} = k_a T_{\text{FPA}}^2 + k_b T_{\text{FPA}} + k_c$.
4. Blackbody irradiance inversion:
   $$R(u) = \frac{b^2}{4a^2} + \frac{a T_{\text{shut}}^2 + b T_{\text{shut}} + (u - (\text{shutAvg} - \text{fix})) \cdot k_{\text{tot}}}{a}$$
   $$T_{\text{bb}}(^\circ\text{C}) = \begin{cases} \sqrt{R(u)} - \frac{b}{2a} & R(u) \ge 0 \\ -273.0 & R(u) < 0 \end{cases}$$
5. Environmental / Emissivity correction (`GetTempEvn`, temperatures in Kelvin $K = C + 273.15$):
   $$T_{\text{obj}}(^\circ\text{C}) = \left( \frac{(T_{\text{bb}} + 273.15)^4 - (1 - \tau)(T_{\text{air}} + 273.15)^4 - \tau(1 - \varepsilon)(T_{\text{refl}} + 273.15)^4}{\tau \cdot \varepsilon} \right)^{0.25} - 273.15 + \text{corr}$$

### 5.3 Root Causes of `Camera+` Jitter, Jank & Scientific Bugs (Observed)
1. **Per-Frame 100 KB Clone & Lock Contention:** `SqlMainActivity` double-buffers `SqltripleBuffer` (`SqlBUFFER_COUNT=2`), clones `100,436` bytes per assembled frame, then runs synchronous CPU NUC/Halide/TNN/`ANativeWindow_lock` under `ALCall` mutex locks while display and `SurfaceView`/`TemperatureView` overlays rotate manually via accelerometer listeners.
2. **Temperature UI Throttled to ~3 Hz:** `libUVCCamera_dr.so` only computes and invokes `onReceiveTemperature` when `(frameCounter & 7) == 0` (every 8th frame = **~3.1 Hz**!), copying `49,162` floats over JNI and formatting strings on a `200 ms` `Timer`.
3. **Orientation Schizophrenia:** `AndroidManifest.xml` forces `SqlMainActivity` to `landscape` (`autosize 390x844dp`), while settings/album/range activities force `portrait`, causing constant tablet screen flips.
4. **Miswired Radiometric Sliders (`SqlMainActivity$mCameraBroadcast$1` lines 881–940):** Changing **Ambient Temperature** writes into the **humidity** parameter (`param_5[3]`) while hardcoding `T_refl=25.0, T_air=25.0`, and reads `SQLAMBTEMP` into integer-cast `(int) distance`. Changing **Emissivity** passes `(int) SQLEMISSIVITY` into `distance`.
5. **Broken Atmospheric Attenuation (`-0.0` Bug):** Both `libbasicAL.so` and `libthermometry_dr.so` multiply the `sqrt(dist * vapor)` exponent inside `expf(...)` by `-0.0`, forcing atmospheric transmittance $\tau = 1.9 - 0.9 = 1.0$, then apply an uncalibrated piecewise-linear `distanceFix` table (`DAT_00114300..`).
