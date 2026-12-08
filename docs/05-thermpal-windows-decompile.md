# 05 — Windows `ThermPal 1.0.17` (`Directshow.exe`) Reverse Engineering & Firmware Verdict

> **REA Evidence Standard:** Every claim below is tagged `[Observed]` (directly read from the downloaded installer, unpacked binaries/configs, PE headers, `rea-agents` JSON outputs, `Directshow.pdb`, or Ghidra 12.1.4 decompilations), `[Inferred]` (direct technical conclusion from observed artifacts), or `[Unknown]` (not present/unobserved in shipped Windows artifacts). Clean-room policy: this document specifies host/device protocol, data layout, and algorithms only.

---

## 1. Installer Provenance, Package Inventory & Shipping Debug PDB (`[Observed]`)

Downloaded directly from the vendor's Windows portal URL and unpacked without Windows execution using `innoextract 1.9`:

| Artifact / Property | Observed Value | Evidence / Path |
|---|---|---|
| Installer binary | `http://icamera.online/application/downloads/ThermPal_1.0.17.exe` | `curl` -> [ThermPal_1.0.17.exe](file:///data/home/ThermalCam/re/thermpal/ThermPal_1.0.17.exe) |
| Installer size & SHA-256 | `87,076,421` bytes · `dfb56c648b6f2eaca8b5c6d493b5b31767a40ae9e50e3306ecf40506f803b2b2` | `stat` / `sha256sum` |
| Container format | Inno Setup `6.1.0 (unicode)` · Title `ThermPal` · `84` files extracted | `/data/home/ThermalCam/re/thermpal/extracted/` |
| Extension histogram (`84` files) | `.dll` (26), `.qm` (34), `.pdf` (9), `.bin` (3), `.param` (3), `.exe` (2), `.pdb` (1), `.ilk` (1), `.ini` (1), `.xml` (1), `.txt` (1), `.wav` (1), `.jpg` (1) | **Zero** `.fw`, `.hex`, `.img`, `.inf`, or `.sys` files |
| Main executable (`app/Directshow.exe`) | PE32+ x86-64 · `11,863,552` B · `sha256: f331e2596dc84e658dad967bcd1b0b07d8672045cf6d16677f752ade6d46ba8f` · COFF timestamp `2026-05-25T09:10:22Z` (`0x6a1411fe`) | Unsigned (`IMAGE_DIRECTORY_ENTRY_SECURITY` absent: [Directshow.exe.certs.json](file:///data/home/ThermalCam/re/thermpal/rea/Directshow.exe.certs.json)) |
| Algorithm DLL (`app/libbasicAL.dll`) | PE32+ x86-64 · `174,080` B · `sha256: b8958a0fb1ca55e82f3dc9dd26ec1c6a0a96d2caf9e73e3ac34fa1f0a755ad5d` · COFF timestamp `2026-01-09T07:16:51Z` (`0x6960ab63`) | Unsigned ([libbasicAL.dll.certs.json](file:///data/home/ThermalCam/re/thermpal/rea/libbasicAL.dll.certs.json)) |
| **Shipping debug symbols (`Directshow.pdb` / `.ilk`)** | `app/Directshow.pdb` (`15,224,832` B) + incremental linker state `app/Directshow.ilk` (`19,440,564` B) | Exposes `21,551` public symbols ([all_pdb_syms.tsv](file:///data/home/ThermalCam/re/thermpal/all_pdb_syms.tsv)) |
| Bundled runtimes & leftovers | Qt 5.15.2 (`Qt5Core`/`Gui`/`Widgets`/`Network`/`Svg`), `opencv_world453.dll` (`62.06 MB`), **`opencv_world455.dll` (`63.74 MB`)**, OpenVINO **`ngraph.dll` (`3.96 MB`)**, [plugins.xml](file:///data/home/ThermalCam/re/thermpal/extracted/app/plugins.xml), `vc_redist.x64.exe` (`25.25 MB`), [配置文件.ini](file:///data/home/ThermalCam/re/thermpal/extracted/app/配置文件.ini) | `Directshow.exe` imports `opencv_world453.dll` (21 syms) and `libbasicAL.dll` (18 syms); `opencv_world455.dll` & `ngraph.dll` have **0** PE imports ([Directshow.exe.imports.json](file:///data/home/ThermalCam/re/thermpal/rea/Directshow.exe.imports.json)) |

### Original MSVC Build Tree Recovered from `Directshow.pdb` (`[Observed]`)

Revasri/the OEM accidentally shipped an incremental-linked (`MSVC /INCREMENTAL`, `-Od`, `-Zi`) build with `Directshow.pdb` and `Directshow.ilk` intact inside the public installer. Source paths inside [Directshow.pdb](file:///data/home/ThermalCam/re/thermpal/extracted/app/Directshow.pdb) reveal the exact project layout:
- `E:\webProject\2.测温\1.ThermPal\Directshow\` — core Qt UI & logic (`Directshow.cpp/.h`, `QSetClass.cpp/.h`, `Downloader.cpp/.h`, `NcnnThread.cpp/.h`, `protocol.h`, `globaldef.hpp`)
- `E:\webProject\2.测温\1.ThermPal\Directshow\usb_bulk\` — Revasri bulk USB backend (`UsbWorker.cpp/.h`, `UsbImageDisplayer.cpp/.h`, `F1_cropV.cpp/.h`, `FrameProcessor.cpp/.h`, `lctp.cpp/.h`)
- `E:\webProject\2.测温\1.ThermPal\Directshow\TNN\` — legacy TNN wrapper (`TnnThread.cpp/.h`, `utils.cc`)
- `E:\webProject\2.测温\1.ThermPal\CyAPI\` — Cypress FX3/CyUSB3 SDK (`CyAPI\inc\CyAPI.h`, `cyusb30_def.h`, `CyAPI\lib\x64\CyAPI.lib`, `libbasicAL.lib`)

---

## 2. Dual Transport Architecture: Active `CyAPI` Bulk vs. Disconnected Legacy UVC

### 2.1 Active Path (`usb_bulk/UsbWorker.cpp` -> `UsbImageDisplayer.cpp` -> `Directshow::getDate`) (`[Observed]`)

`ThermPal 1.0.17` connects to the `R-T256` using the exact same Cypress bulk USB protocol observed in Android `Camera+` (`04b4:000a`), via `CyAPI.lib` talking to Windows `CyUSB3.sys` instead of `libusb`:

- **Device Discovery ([Directshow.exe.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow.exe.annotated.c#L16014-L16113)):**
  - `UsbWorker::initializeDevice()` constructs `CCyUSBDevice(nullptr, {ae18aa60-7f6a-11d4-97dd-00010229b959}, 1)` (the standard Cypress `CyUSB3` device interface GUID at `0x140acf090`) and loops `i = 0..1` calling `Open(i)`.
  - Once opened, it calls `SetAltIntfc(1)` (Interface `0` AltSetting `1`) and resolves `EndPointOf(0x82)` (Bulk IN) and `EndPointOf(0x06)` (Bulk OUT). Notice **no USB VID/PID string filtering** is performed at this stage (`VID_` does not appear anywhere in `Directshow.exe`; only a single unrelated `USBD_STATUS_PID_CHECK_FAILURE` error string from `CyAPI.lib` exists).
- **Packet Streaming & Frame Assembly ([Directshow.exe.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow.exe.annotated.c#L15397-L15524), [Directshow_extras.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow_extras.annotated.c#L1056-L1155)):**
  - `UsbWorker::workerThread()` allocates overlapped `XferBuffer` rings via `CreateEventA` / `BeginDataXfer` / `WaitForSingleObject(..., 500)` and dispatches incoming data to `UsbImageDisplayer`.
  - `UsbImageDisplayer` validates header framing tags (`0x8c`/`0x8e` and `0x8d`/`0x8f`), waits for **7 pending packets** (`>= 0xd` bytes each), strips the **12-byte** header (`0x0c`), copies into a **`0x18800`-byte (`100,352` B = `256 x 196 x 2`)** assembly vector, then concatenates the 7 raw packet `QByteArray` buffers (`auStack_188`) and emits `completeDataGenerated(auStack_188)` to `Directshow::getDate`.
  - **Dead-Work Bug Found in `UsbImageDisplayer::writeFrameData` (`L15487-L15511`):** Every frame, the function allocates a `QVector<uint16_t>` of capacity `0xc400` (`50,176` words) and shifts every 16-bit pixel left by 2 (`CONCAT11(hi, lo) << 2`) into it — **then destroys that `QVector<uint16_t>` on line `15511` without ever reading it**, emitting the unshifted 7-packet `QByteArray` instead.
- **Model Branching & Telemetry Extraction ([Directshow.exe.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow.exe.annotated.c#L5225-L5315)):**
  - `Directshow::getDate()` copies 16 bytes from raw unstripped payload offset **`0x182a4` (`98,980`)** — Row 193 byte `+0xa4` (`+0x50` stripped) — via `QString::fromLatin1`:
    - Matches `"F2"`, `"N-T256"`, `"R-T256"` -> instantiates **`ALCall(256, 196)`** (`0x100 x 0xc4`), sets `width=256, height=192`, calls **`HDInitFile(0)`**.
    - Matches `"F1"`, `"N-T160"`, `"R-T160"` -> instantiates **`F1_crop()`** (`160x120` center crop out of `256x192`), sets `width=160, height=120`, calls **`HDInitFile(1)`**.
  - On first frame, calls `DataInit()` and sends **`0x80 0x81`** via `UsbWorker::sendCommand` to read the K-table, plus starts the `2500 ms` (`0x9c4`) K-timer (`slottimerK`).

### 2.2 Disconnected Legacy DirectShow UVC Path (`[Observed]`)

Despite the binary being named `Directshow.exe`, whole-binary ILT-aware `.text` + `.rdata` pointer scanning confirms its DirectShow/UVC subsystem is **leftover code from an older InfiRay/Xinfrared UVC client**, mostly disconnected from startup:

- **Targeted Legacy UVC Devices ([Directshow_uvc.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow_uvc.annotated.c#L71-L455)):** `OpenUVC` and `InitUVC` enumerate DirectShow `FriendlyName` strings matching `"T2S+"`, `"T2SPro"`, `"T3"`, `"T2L"`, `"T2L-A4L"`, `"T2_V2"`, and `"T2S+_V2"`.
- **UVC Control Mechanism (`UvcControl`, [Directshow_uvc.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow_uvc.annotated.c#L2-L67)):** Queries COM interface `IKsControl` (`{28f54685-06fd-11d2-b27a-00a0c9223196}`) and issues `KsProperty` `SET` (`flags = 2`) against `PROPSETID_VIDCAP_CAMERACONTROL` (`{c6e13370-30ac-11d0-a18c-00a0c9118956}`), property ID **`3`** (`KSPROPERTY_CAMERACONTROL_ZOOM`), smuggling 16-bit commands (e.g., `0x8000` shutter via `shut()` / `slottimerShut()`) inside the standard UVC Zoom field.
- **Unreachable UVC Init (`0` Callers Verified):** Scanning all `E8`/`E9` targets and RIP-relative / 64-bit pointers across `.text` and all PE sections proves **`DllInit` (`0x140041290`), `DllOpen` (`0x140045510`), `DllStart` (`0x140044480`), `InitUVC` (`0x140044660`), `sendFloatCommand` (`0x14002e990`), and `sendShortCommand` (`0x14002eae0`) have zero external callers**. Only legacy timer/button slots `Directshow::shut` and `Directshow::slottimerShut` still call `DllSet(0x8000)` -> `UvcControl`.

---

## 3. Exhaustive USB Command Comparison: Windows `ThermPal` vs. Android `Camera+` (`[Observed]`)

An exhaustive `.text` scan of every `CALL`/`JMP` (including MSVC `/INCREMENTAL` ILT thunks) to `UsbWorker::sendCommand` (`0x1400cb430` via ILT `0x140005614`) found **exactly 6 call sites in the entire binary** — sending **zero** new opcodes compared to Android `Camera+` ([01-camera-plus-decompile-and-protocol.md](file:///data/home/ThermalCam/docs/01-camera-plus-decompile-and-protocol.md#L85-L98)):

| Wire Bytes (`EP 0x06` OUT) | Windows `ThermPal` Call Sites (All 6 Exhaustive) | Android `Camera+` Equivalent | Function |
|---|---|---|---|
| `80 81` (`0x8081`) | 1) `Directshow::getDate` (`0x1400323f5`, first frame)<br>2) `Directshow::slottimerK` (`0x14003e3bc`) | `sendCommand(32897)` | Trigger 192-packet K-table calibration readout (`pkt[6] == 2`) |
| `80 00` (`0x8000`) | 3) `Directshow::on_tool_shut_clicked` (`0x140033df0`)<br>4) `Directshow::slottimerB` (`0x14003e1b6`) | `sendCommand(32768)` | Trigger mechanical shutter & 4-frame B-table capture |
| `80 20` (`0x8020`) | 5) `Directshow::slotTemptype(false)` (`0x14003dcca`, `"常态"` normal gain) | `sendCommand(32800)` | Select high-sensitivity / low-temp range (`120` mode) |
| `80 21` (`0x8021`) | 6) `Directshow::slotTemptype(true)` (`0x14003dd68`, `"宽动态"` wide dynamic) | `sendCommand(32801)` | Select low-sensitivity / high-temp range (`400` mode) |

> **USB Protocol Completeness Verdict:** `ThermPal 1.0.17` issues **no** vendor EP0 control transfers from application code, **no** `IF1` (`0x81`/`0x01` iAP2) traffic, **no** framerate/50 Hz/overclock command, and **no** raw sensor register read/write command. Notice also that environmental parameters (`correction`, `reflection`, `amb_temp`, `humidity`, `emissivity`, `distance` slots in `Directshow`) are **pure host-side parameters passed into `libbasicAL.dll`**, never transmitted over USB (`sendFloatCommand` and `sendShortCommand` for UVC are uncalled dead code).

---

## 4. Definitive Firmware, Bootloader & Updater Verdict

1. **No Bundled Camera Firmware (`[Observed]`):**
   - None of the `84` files in `ThermPal_1.0.17.exe` are MCU/FX2LP/FX3/ISP firmware images. All 3 `.bin` files in `app/model/` (`nearest_16_2.bin`, `gan_8_5-int8.bin`, `gan_8_5_384_288-int8.bin`) are NCNN neural-network weights for display super-resolution.
2. **`CCyFX3Device` Firmware/SPI-Flash Functions Are Dead SDK Code (`[Observed]`):**
   - `Directshow.pdb` reveals Cypress FX3 bootloader/flash symbols statically linked from `CyAPI.lib`: `CCyFX3Device::DownloadFw`, `DownloadFwToRam`, `DownloadUserIMGtoSPIFLASH`, `DownloadUserIMGtoI2CE2PROM`, `EraseSectorOfSPIFlash`, `WriteToSPIFlash`, `UploadBufferFromDevice`, `DownloadBufferToDevice`, `IsBootLoaderRunning`, `Ep0VendorCommand` ([Directshow_extras.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow_extras.annotated.c#L2-L708)).
   - **External Caller Count = `0`:** Whole-binary `.text` scanning (including all ILT thunks and pointers) confirms **zero** functions anywhere in `Directshow.exe` call or reference any `CCyFX3Device` method. Furthermore, our live hardware probe ([04-firmware-probe-and-superres-pipeline.md](file:///data/home/ThermalCam/docs/04-firmware-probe-and-superres-pipeline.md#L24-L40)) already showed the `R-T256` is USB 2.0 (`BOS -> EPIPE`, no FX3 SuperSpeed descriptors) and stalls EEPROM vendor reads (`0xA2`, `0xA9`).
3. **"Check for Updates" Is PC App Self-Update Only (`[Observed]`):**
   - Clicking update triggers `QSetClass::on_tool_CheckUpdate_clicked` -> `QSetClass::GetUrl` (`0x1400979b0`), which HTTP-GETs **`http://xinfiray.online/windows.php`**.
   - Its reply lambda (`0x14009a410..0x14009ab30`) splits the UTF-8 response, converts the version token via `QString::toInt()`, compares it against hardcoded build integer **`1015`** (`*(int*)(QSetClass + 0x50) = 1015` at `0x14009582a` — note internal build ID `1015` wasn't even bumped to match UI label `"V1.0.17"`!), and if newer displays `"软件是否需要更新到最新版本？"` ("Update software to latest version?"), opens `QFileDialog::getSaveFileName(..., "*.exe")`, downloads the new Windows installer via `QSetClass::downloadFile`, and prompts `"软件下载完成，请关闭软件进行安装！"` ("Please close software to install!").
4. **Does Connecting the `R-T256` to a Windows PC Help Dump Firmware? (`[Observed]` / `[Inferred]`):**
   - **No.** Because `ThermPal` only replaces `libusb`/`UsbDeviceConnection` with `CyUSB3.sys`/`CyAPI` over the exact same `EP 0x82` / `EP 0x06` endpoints and sends the exact same 3 commands (`0x8081`, `0x8000`, `0x8020`/`0x8021`), connecting the camera to a Windows PC running `ThermPal` gives **no additional USB access, no firmware readback, and no hidden ISP controls** beyond what we already probed directly over root `usbfs` on Linux/Android.

---

## 5. `libbasicAL.dll` & Super-Resolution Model Findings

### 5.1 `libbasicAL.dll` Exports & Unused vs. Used Functions (`[Observed]`)

`libbasicAL.dll` is a `174 KB` x86-64 Windows build of the same Halide-accelerated processing library shipped in Android `Camera+` (retaining identical Halide runtime strings `"BFG_armlinux"` and `"tif_optimized"`, plus calibration/thermometry diagnostics).

- **18 Exports Imported by `Directshow.exe`:** `ImageProcessInit`, `InitMidVar`, `DeinitMidVar`, `dataCheck`, `kbAdjust`, `callFindBadPix`, `processFindBadK`, `removeStripe`, `temporalFilter`, `BFG`, `Compute`, `ComputeInWindows`, `maptoPalette`, `SetUserPalette`, `SetDivTemp`, `distanceFix`, `thermometryT4Line`, `thermometrySearch`.
- **16 Unimported Exports in `libbasicAL.dll`:** `autoCalibrate`, `thermometryT4Line_OnlyForProducting`, `fastState`, `getDeteInfo`, `getDevInfo`, `getDletaFpaTmp`, `getImgInfo`, `getMapIndex`, `hotObjectDetect`, `setFFlag`, `SetParameter1`, `SetParameter2`, `thermFix`, `AnyConvRGB`, `?GS_ori@@YAXPEAE0@Z` (plain copy loop, [libbasicAL.dll.c](file:///data/home/ThermalCam/re/thermpal/ghidra/libbasicAL.dll.c#L5971-L6003)), `?DCT_denoise@@YAXPEAE0@Z` (empty 3-byte `return;` stub, [libbasicAL.dll.c](file:///data/home/ThermalCam/re/thermpal/ghidra/libbasicAL.dll.c#L5670-L5679)).
- Factory/diagnostic strings present in `libbasicAL.dll` (not exposed in `ThermPal`'s UI): `"fastState"` (`"_25_a:%f _25_b:%f _25_c:%f"`), `"autoCalibrate"`, `"thermometryT4Line_OnlyForProducting"` (`"tempV %d:%.2f"`), `"Line_tempRange:%d  Hist_tempRange:%d"`, `"shuttemp:%.2f  fpatemp:%.2f"`.
- Notice in `ALCall::processNUCdata` ([Directshow_extras.annotated.c](file:///data/home/ThermalCam/re/thermpal/ghidra/Directshow_extras.annotated.c#L1282-L1374)): `ThermPal` skips `18` shutter frames (`0..17`), averages frames `18..21` (`calBvalue`) into `B`, then runs `dataCheck -> kbAdjust -> callFindBadPix -> processFindBadK -> removeStripe -> temporalFilter` — identical logic to Android `Camera+`.

### 5.2 NCNN vs. TNN Super-Resolution in `ThermPal` (`[Observed]`)

Unlike Android `Camera+` (which uses XOR-obfuscated Tencent `.abc`/`.abd` TNN weights), `ThermPal 1.0.17` switched its active path to plaintext **NCNN** models in `app/model/`, leaving `TnnThread` (`TNN/TnnThread.cpp`) and `ngraph.dll` unreferenced:

| Model File | SHA-256 & Size | Network Architecture (`.param` Observed) | Runtime Wiring in `Directshow.exe` |
|---|---|---|---|
| [gan_8_5-int8.param](file:///data/home/ThermalCam/re/thermpal/extracted/app/model/gan_8_5-int8.param) / `.bin` | `6,972` B · `b08c0044ced5b3c13715f14f9025ee4f79012b04950691b4fc5274efdb936bbd` | INT8 (`Conv` quantized `-23310`): `input.1` -> 5 residual blocks (`8` ch `3x3`) + long skip -> `Conv 4 ch` -> `PixelShuffle(2)` (**2x**) -> `*255` -> `Clip[0,255]` (output blob `78`) | Loaded by `HDInitFile(3)` |
| [gan_8_5_384_288-int8.param](file:///data/home/ThermalCam/re/thermpal/extracted/app/model/gan_8_5_384_288-int8.param) / `.bin` | `6,972` B · **Exact byte-for-byte duplicate** (`b08c0044...`) | Identical 5-resblock 8-ch INT8 `PixelShuffle(2)` graph | **Active path:** `Directshow::getDate` calls `HDInitFile(0)` (`R-T256`) and `HDInitFile(1)` (`R-T160`), both loading `gan_8_5_384_288-int8.*` |
| [nearest_16_2.param](file:///data/home/ThermalCam/re/thermpal/extracted/app/model/nearest_16_2.param) / `.bin` | `28,708` B · `1e5b2542df40b6c3dc5edf6cc99b05db321d16116c5b2e5907ec09d67596f96d` | FP32: `input.1` -> 3 resblocks (`16` ch `3x3`) -> `Interp 2.0x` -> `Conv 16->16->1` + residual `Interp 2.0x` -> `*255` -> `Clip[0,255]` (output blob `53`) | Only referenced inside uncalled `NcnnThread::Ncnninit(0/1/2)`; `NcnnThread::Ncnninit(3)` references a **missing** `/model/gan_8_5_inf_noise6_4000-sim-opt-fp16.{param,bin}` (`NcnnThread::run` hardcodes blobs `"input.1"` and `"78"`, matching `gan_8_5-int8`) |

- **Architectural Takeaway (`[Observed]` / `[Inferred]`):** Both Windows (`gan_8_5-int8`) and Android (`filesx1_256_192_50fps_127...`) run tiny single-frame 8–16 channel 2x CNNs over 8-bit grayscale *before* pseudocolor `maptoPalette` (`NcnnThread::run`), followed by `cv::resize`. They cannot hallucinate lost optical detail from a single compressed 8-bit frame as cleanly as true multi-frame sub-pixel shift-and-add SR (`MFSR`) operating directly on linear 14-bit NUC ADU values ([04-firmware-probe-and-superres-pipeline.md](file:///data/home/ThermalCam/docs/04-firmware-probe-and-superres-pipeline.md#L49-L71)).
