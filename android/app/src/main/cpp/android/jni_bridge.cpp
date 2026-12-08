#include <android/bitmap.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

#include "../core/mfsr_ref.h"
#include "../core/protocol.h"
#include "../core/radiometric_io.h"
#include "../core/radiometry.h"
#include "usb_usbfs.h"
#include "vulkan_renderer.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "ThermalJni", __VA_ARGS__)

namespace {

using namespace thermalcore;

struct EngineState {
    PacketAssembler assembler;
    RadiometryEngine radiometry;
    RollingMfsrRef mfsr;
    DemoFrameGenerator demo;
    UsbBulkReader usb;
    VulkanRenderer renderer;

    std::mutex cfgMutex;
    EnvironmentParams env;
    RenderSettings renderCfg;
    std::vector<RoiDefinition> rois;

    std::mutex dataMutex;
    bool frozen = false;
    bool hasValidFrame = false;
    bool isDemoActive = false;
    uint64_t frameSeq = 0;
    float measuredFps = 0.0f;
    uint64_t lastFrameTsNs = 0;
    FrameTelemetry latestTelemetry{};
    RadiometrySnapshot latestSnap{};
    std::array<float, kPixelCount> latestNuc{};
    std::array<float, kPixelCount> latestTemp{};

    // Optional NPU 2x SR input/output shared buffer
    std::mutex npuMutex;
    std::array<float, kHrPixelCount> npuSrBuf{};
    bool hasNpuSr = false;
    float npuSpanMin = 15.0f;
    float npuSpanMax = 40.0f;

    // Optional CameraX visible frame Y-luma
    std::mutex visMutex;
    std::vector<uint8_t> visLuma;
    int visW = 0;
    int visH = 0;

    std::atomic<bool> demoRunning{false};
    std::thread demoThread;
    std::atomic<bool> resetAccumPending{true};
    std::atomic<bool> rtSchedActive{false};
};

EngineState* gEngine = nullptr;
std::mutex gLifecycleMutex;

EngineState* getEngine() {
    std::lock_guard<std::mutex> lk(gLifecycleMutex);
    if (!gEngine) gEngine = new EngineState();
    return gEngine;
}

void processIncomingRawFrame(EngineState* eng, const RawFrame& frame) {
    EnvironmentParams env;
    RenderSettings cfg;
    std::vector<RoiDefinition> rois;
    {
        std::lock_guard<std::mutex> clk(eng->cfgMutex);
        env = eng->env;
        cfg = eng->renderCfg;
        rois = eng->rois;
    }

    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        if (eng->frozen) return;
    }

    RadiometrySnapshot snap;
    if (!eng->radiometry.processFrame(frame, env, rois, snap)) {
        return;
    }

    const auto& srcTemp = eng->radiometry.tempBuffer();
    std::vector<float> tempCopy(srcTemp.begin(), srcTemp.end());
    AlignmentShift shift = cfg.mfsrEnabled ? eng->mfsr.estimateShift(tempCopy.data()) : AlignmentShift{};

    std::vector<float> npuCopy;
    bool hasNpu = false;
    {
        std::lock_guard<std::mutex> nlk(eng->npuMutex);
        if (eng->hasNpuSr) {
            npuCopy.assign(eng->npuSrBuf.begin(), eng->npuSrBuf.end());
            hasNpu = true;
        }
    }

    std::vector<uint8_t> visCopy;
    int visW = 0, visH = 0;
    {
        std::lock_guard<std::mutex> vlk(eng->visMutex);
        if (!eng->visLuma.empty() && cfg.msxMode != MsxMode::Off) {
            visCopy = eng->visLuma;
            visW = eng->visW;
            visH = eng->visH;
        }
    }

    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        const uint64_t ts = frame.hostTimestampNs;
        if (eng->lastFrameTsNs > 0 && ts > eng->lastFrameTsNs) {
            const float dtSec = static_cast<float>(ts - eng->lastFrameTsNs) * 1e-9f;
            if (dtSec > 0.005f && dtSec < 1.0f) {
                const float instFps = 1.0f / dtSec;
                eng->measuredFps = (eng->measuredFps <= 0.1f) ? instFps : (eng->measuredFps * 0.85f + instFps * 0.15f);
            }
        }
        eng->lastFrameTsNs = ts;
        eng->latestTelemetry = frame.telemetry;
        eng->latestSnap = snap;
        eng->latestNuc = eng->radiometry.nucBuffer();
        eng->latestTemp = srcTemp;
        eng->frameSeq = frame.sequenceNumber;
        eng->hasValidFrame = true;
    }

    const bool resetAcc = eng->resetAccumPending.exchange(false);
    eng->renderer.renderFrame(
        tempCopy.data(),
        hasNpu ? npuCopy.data() : nullptr,
        hasNpu,
        visCopy.empty() ? nullptr : visCopy.data(),
        visW,
        visH,
        shift,
        resetAcc,
        cfg,
        snap,
        eng->mfsr
    );
}

void stopDemoThread(EngineState* eng) {
    eng->demoRunning.store(false);
    if (eng->demoThread.joinable()) {
        eng->demoThread.join();
    }
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeInit(JNIEnv*, jclass) {
    getEngine();
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSetSurface(JNIEnv* env, jclass, jobject surface) {
    EngineState* eng = getEngine();
    ANativeWindow* win = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    eng->renderer.setSurface(win);
    if (win) {
        ANativeWindow_release(win); // VulkanRenderer acquires its own reference
    }
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeOnSurfaceResized(JNIEnv*, jclass, jint w, jint h) {
    getEngine()->renderer.onSurfaceResized(w, h);
}

JNIEXPORT jboolean JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeStartUsbFd(
    JNIEnv*, jclass, jint fd, jboolean claimOwnership, jboolean preferRtPriority
) {
    EngineState* eng = getEngine();
    stopDemoThread(eng);
    eng->usb.stop();
    eng->assembler.reset();
    eng->mfsr.reset();
    eng->resetAccumPending.store(true);
    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        eng->isDemoActive = false;
        eng->measuredFps = 0.0f;
        eng->lastFrameTsNs = 0;
    }

    std::string err;
    bool ok = eng->usb.start(
        fd,
        claimOwnership == JNI_TRUE,
        preferRtPriority == JNI_TRUE,
        [eng](const uint8_t* data, int len, uint64_t tsNs) {
            PacketAssemblerCallbacks cb{};
            cb.userData = eng;
            cb.onKTable = [](void* u, const std::array<uint16_t, kPixelCount>& kTab) {
                static_cast<EngineState*>(u)->radiometry.setKTable(kTab);
            };
            cb.onFrame = [](void* u, const RawFrame& f) {
                processIncomingRawFrame(static_cast<EngineState*>(u), f);
            };
            eng->assembler.feedPacket(data, len, tsNs, cb);
        },
        err
    );
    if (ok) {
        eng->rtSchedActive.store(eng->usb.isRtPriorityActive());
        // Query factory K-table immediately after stream opens
        eng->usb.sendCommand(kCmdReadKTable);
    } else {
        LOGI("nativeStartUsbFd failed: %s", err.c_str());
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeStartDemoMode(JNIEnv*, jclass) {
    EngineState* eng = getEngine();
    eng->usb.stop();
    stopDemoThread(eng);
    eng->assembler.reset();
    eng->mfsr.reset();
    eng->resetAccumPending.store(true);
    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        eng->isDemoActive = true;
        eng->measuredFps = 25.0f;
        eng->lastFrameTsNs = 0;
    }

    // Apply synthetic factory K/B once so Demo Mode hits 100% genuine NUC math immediately
    auto synthK = std::make_unique<std::array<uint16_t, kPixelCount>>();
    synthK->fill(16384);
    (*synthK)[14 * kWidth + 105] = 0;
    (*synthK)[10 * kWidth + 171] = 0;
    eng->radiometry.setKTable(*synthK);
    auto synthB = std::make_unique<std::array<uint16_t, kPixelCount>>();
    synthB->fill(6000);
    eng->radiometry.setBTable(*synthB);

    eng->demoRunning.store(true);
    eng->demoThread = std::thread([eng]() {
        auto rf = std::make_unique<RawFrame>();
        while (eng->demoRunning.load()) {
            const auto t0 = std::chrono::steady_clock::now();
            const uint64_t tsNs = static_cast<uint64_t>(
                std::chrono::duration_cast<std::chrono::nanoseconds>(t0.time_since_epoch()).count()
            );
            *rf = eng->demo.nextFrame(tsNs);
            processIncomingRawFrame(eng, *rf);
            std::this_thread::sleep_until(t0 + std::chrono::milliseconds(40));
        }
    });
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeStopStream(JNIEnv*, jclass) {
    EngineState* eng = getEngine();
    eng->usb.stop();
    stopDemoThread(eng);
}

JNIEXPORT jboolean JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSendCommand(JNIEnv*, jclass, jint cmd) {
    EngineState* eng = getEngine();
    if (static_cast<uint16_t>(cmd) == kCmdShutterNuc) {
        eng->radiometry.triggerShutterCapture();
        if (eng->isDemoActive) eng->demo.triggerShutter();
    } else if (static_cast<uint16_t>(cmd) == kCmdRangeHighGain) {
        if (eng->isDemoActive) eng->demo.setGainMode(GainMode::HighSensitivity120);
    } else if (static_cast<uint16_t>(cmd) == kCmdRangeLowGain) {
        if (eng->isDemoActive) eng->demo.setGainMode(GainMode::WideDynamic400);
    }
    if (eng->usb.isRunning()) {
        return eng->usb.sendCommand(static_cast<uint16_t>(cmd)) ? JNI_TRUE : JNI_FALSE;
    }
    return eng->isDemoActive ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSetFrozen(JNIEnv*, jclass, jboolean freeze) {
    EngineState* eng = getEngine();
    std::lock_guard<std::mutex> dlk(eng->dataMutex);
    eng->frozen = (freeze == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSetRenderSettings(
    JNIEnv*, jclass,
    jint paletteId, jboolean autoSpan, jfloat manualMinC, jfloat manualMaxC,
    jboolean mfsrEnabled, jfloat ddeStrength, jfloat srAiBlend,
    jint isothermMode, jfloat isoLowC, jfloat isoHighC,
    jint msxMode, jfloat msxStrength, jfloat parallaxX, jfloat parallaxY, jfloat msxZoom
) {
    EngineState* eng = getEngine();
    {
        std::lock_guard<std::mutex> lk(eng->cfgMutex);
        eng->renderCfg.palette = static_cast<PaletteId>(paletteId);
        eng->renderCfg.autoSpan = (autoSpan == JNI_TRUE);
        eng->renderCfg.manualMinC = manualMinC;
        eng->renderCfg.manualMaxC = manualMaxC;
        eng->renderCfg.mfsrEnabled = (mfsrEnabled == JNI_TRUE);
        eng->renderCfg.ddeStrength = ddeStrength;
        eng->renderCfg.srAiBlend = srAiBlend;
        eng->renderCfg.isothermMode = static_cast<IsothermMode>(isothermMode);
        eng->renderCfg.isothermLowC = isoLowC;
        eng->renderCfg.isothermHighC = isoHighC;
        eng->renderCfg.msxMode = static_cast<MsxMode>(msxMode);
        eng->renderCfg.msxStrength = msxStrength;
        eng->renderCfg.parallaxX = parallaxX;
        eng->renderCfg.parallaxY = parallaxY;
        eng->renderCfg.msxZoom = msxZoom;
    }

    // Immediate re-render when paused/frozen so palette/span dragging feels 120Hz instant!
    bool isValid = false, isFrozen = false;
    std::vector<float> tempCopy;
    RadiometrySnapshot snapCopy;
    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        isValid = eng->hasValidFrame;
        isFrozen = eng->frozen;
        if (isValid && isFrozen) {
            tempCopy.assign(eng->latestTemp.begin(), eng->latestTemp.end());
            snapCopy = eng->latestSnap;
        }
    }
    if (isValid && isFrozen) {
        RenderSettings cfg;
        {
            std::lock_guard<std::mutex> clk(eng->cfgMutex);
            cfg = eng->renderCfg;
        }
        std::vector<float> npuCopy;
        bool hasNpu = false;
        {
            std::lock_guard<std::mutex> nlk(eng->npuMutex);
            if (eng->hasNpuSr) { npuCopy.assign(eng->npuSrBuf.begin(), eng->npuSrBuf.end()); hasNpu = true; }
        }
        std::vector<uint8_t> visCopy;
        int vw = 0, vh = 0;
        {
            std::lock_guard<std::mutex> vlk(eng->visMutex);
            if (!eng->visLuma.empty()) { visCopy = eng->visLuma; vw = eng->visW; vh = eng->visH; }
        }
        eng->renderer.renderFrame(
            tempCopy.data(), hasNpu ? npuCopy.data() : nullptr, hasNpu,
            visCopy.empty() ? nullptr : visCopy.data(), vw, vh,
            AlignmentShift{}, false, cfg, snapCopy, eng->mfsr
        );
    }
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSetEnvironmentParams(
    JNIEnv*, jclass,
    jfloat emissivity, jfloat reflC, jfloat airC, jfloat humidity, jfloat distanceM,
    jfloat corrC, jboolean useAtm, jfloat temporalAlpha, jboolean destripe
) {
    EngineState* eng = getEngine();
    {
        std::lock_guard<std::mutex> lk(eng->cfgMutex);
        eng->env.emissivity = emissivity;
        eng->env.reflectedTempC = reflC;
        eng->env.airTempC = airC;
        eng->env.humidity = humidity;
        eng->env.distanceM = distanceM;
        eng->env.tempOffsetC = corrC;
        eng->env.useAtmosphericTransmittance = (useAtm == JNI_TRUE);
    }
    eng->radiometry.setTemporalAlpha(temporalAlpha);
    eng->radiometry.setDestripeEnabled(destripe == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSetRois(
    JNIEnv* env, jclass,
    jintArray ids, jintArray types, jfloatArray coords, jfloatArray emissivities
) {
    EngineState* eng = getEngine();
    jsize n = ids ? env->GetArrayLength(ids) : 0;
    std::vector<RoiDefinition> next;
    if (n > 0) {
        jint* idPtr = env->GetIntArrayElements(ids, nullptr);
        jint* typePtr = env->GetIntArrayElements(types, nullptr);
        jfloat* coordPtr = env->GetFloatArrayElements(coords, nullptr);
        jfloat* emPtr = env->GetFloatArrayElements(emissivities, nullptr);
        next.reserve(n);
        for (jsize i = 0; i < n; ++i) {
            RoiDefinition r;
            r.id = idPtr[i];
            r.type = static_cast<RoiType>(typePtr[i]);
            r.x1 = coordPtr[i * 4 + 0];
            r.y1 = coordPtr[i * 4 + 1];
            r.x2 = coordPtr[i * 4 + 2];
            r.y2 = coordPtr[i * 4 + 3];
            r.emissivityOverride = emPtr[i];
            next.push_back(r);
        }
        env->ReleaseIntArrayElements(ids, idPtr, JNI_ABORT);
        env->ReleaseIntArrayElements(types, typePtr, JNI_ABORT);
        env->ReleaseFloatArrayElements(coords, coordPtr, JNI_ABORT);
        env->ReleaseFloatArrayElements(emissivities, emPtr, JNI_ABORT);
    }
    std::lock_guard<std::mutex> lk(eng->cfgMutex);
    eng->rois = std::move(next);
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSubmitVisibleLuma(
    JNIEnv* env, jclass, jbyteArray lumaBytes, jint width, jint height
) {
    if (!lumaBytes || width <= 0 || height <= 0) return;
    jsize len = env->GetArrayLength(lumaBytes);
    if (len < width * height) return;
    EngineState* eng = getEngine();
    std::lock_guard<std::mutex> vlk(eng->visMutex);
    eng->visLuma.resize(static_cast<size_t>(width) * height);
    env->GetByteArrayRegion(lumaBytes, 0, width * height, reinterpret_cast<jbyte*>(eng->visLuma.data()));
    eng->visW = width;
    eng->visH = height;
}

// Copies normalized [0, 1] 192x256 float array for Hexagon NPU ONNX Runtime input
JNIEXPORT jboolean JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeCopyNpuInput(
    JNIEnv* env, jclass, jfloatArray dst192x256
) {
    if (!dst192x256 || env->GetArrayLength(dst192x256) < kPixelCount) return JNI_FALSE;
    EngineState* eng = getEngine();

    std::vector<float> temp;
    RadiometrySnapshot snap{};
    bool ok = false;
    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        if (eng->hasValidFrame) {
            temp.assign(eng->latestTemp.begin(), eng->latestTemp.end());
            snap = eng->latestSnap;
            ok = true;
        }
    }
    if (!ok) return JNI_FALSE;

    RenderSettings cfg;
    {
        std::lock_guard<std::mutex> clk(eng->cfgMutex);
        cfg = eng->renderCfg;
    }
    const float sMin = cfg.autoSpan ? snap.minTempC : cfg.manualMinC;
    const float sMax = cfg.autoSpan
        ? std::max(snap.minTempC + 0.25f, snap.maxTempC)
        : std::max(cfg.manualMinC + 0.25f, cfg.manualMaxC);
    const float invSpan = 1.0f / (sMax - sMin);

    std::vector<float> norm(kPixelCount);
    for (int i = 0; i < kPixelCount; ++i) {
        norm[i] = std::clamp((temp[i] - sMin) * invSpan, 0.0f, 1.0f);
    }
    env->SetFloatArrayRegion(dst192x256, 0, kPixelCount, norm.data());
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeSubmitNpuOutput(
    JNIEnv* env, jclass, jfloatArray src512x384, jboolean active
) {
    EngineState* eng = getEngine();
    std::lock_guard<std::mutex> nlk(eng->npuMutex);
    if (active == JNI_TRUE && src512x384 && env->GetArrayLength(src512x384) >= kHrPixelCount) {
        env->GetFloatArrayRegion(src512x384, 0, kHrPixelCount, eng->npuSrBuf.data());
        eng->hasNpuSr = true;
    } else {
        eng->hasNpuSr = false;
    }
}

// Populates compact telemetry arrays (zero object churn per tick!):
// scalars[0..19]: valid, isDemo, fps, minC, maxC, avgC, centerC, minX, minY, maxX, maxY,
//                 fpaC, shutC, fpaDriftC, smartShutRec, gainMode(120/400),
//                 vulkanActive, renderMs, packetsDropped, usbRunning
JNIEXPORT void JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativePollMetrics(
    JNIEnv* env, jclass, jfloatArray scalarsOut, jfloatArray histOut, jfloatArray roiStatsOut, jfloatArray lineProfileOut
) {
    EngineState* eng = getEngine();
    std::lock_guard<std::mutex> dlk(eng->dataMutex);

    if (scalarsOut && env->GetArrayLength(scalarsOut) >= 20) {
        float s[20]{};
        s[0] = eng->hasValidFrame ? 1.0f : 0.0f;
        s[1] = eng->isDemoActive ? 1.0f : 0.0f;
        s[2] = eng->measuredFps;
        s[3] = eng->latestSnap.minTempC;
        s[4] = eng->latestSnap.maxTempC;
        s[5] = eng->latestSnap.avgTempC;
        s[6] = eng->latestSnap.centerTempC;
        s[7] = eng->latestSnap.minX;
        s[8] = eng->latestSnap.minY;
        s[9] = eng->latestSnap.maxX;
        s[10] = eng->latestSnap.maxY;
        s[11] = eng->latestTelemetry.fpaTempC;
        s[12] = eng->latestTelemetry.shutTempC;
        s[13] = eng->radiometry.fpaDriftFromLastShutterC();
        s[14] = eng->radiometry.smartShutterRecommended() ? 1.0f : 0.0f;
        s[15] = static_cast<float>(eng->latestTelemetry.gainMode);
        s[16] = eng->renderer.isVulkanActive() ? 1.0f : 0.0f;
        s[17] = eng->renderer.lastRenderMs();
        s[18] = static_cast<float>(eng->assembler.packetsDropped());
        s[19] = eng->usb.isRunning() ? 1.0f : 0.0f;
        env->SetFloatArrayRegion(scalarsOut, 0, 20, s);
    }

    if (histOut && env->GetArrayLength(histOut) >= 128) {
        env->SetFloatArrayRegion(histOut, 0, 128, eng->latestSnap.histogram.data());
    }

    if (roiStatsOut) {
        const jsize maxRois = env->GetArrayLength(roiStatsOut) / 8;
        const jsize count = std::min(maxRois, static_cast<jsize>(eng->latestSnap.roiResults.size()));
        std::vector<float> buf(maxRois * 8, 0.0f);
        for (jsize i = 0; i < count; ++i) {
            const auto& r = eng->latestSnap.roiResults[i];
            buf[i * 8 + 0] = static_cast<float>(r.id);
            buf[i * 8 + 1] = r.minTempC;
            buf[i * 8 + 2] = r.maxTempC;
            buf[i * 8 + 3] = r.avgTempC;
            buf[i * 8 + 4] = r.stdDevC;
            buf[i * 8 + 5] = r.minX;
            buf[i * 8 + 6] = r.minY;
            buf[i * 8 + 7] = r.maxX;
        }
        env->SetFloatArrayRegion(roiStatsOut, 0, maxRois * 8, buf.data());
    }

    if (lineProfileOut && env->GetArrayLength(lineProfileOut) >= 48) {
        std::array<float, 48> prof{};
        for (const auto& r : eng->latestSnap.roiResults) {
            if (r.type == RoiType::Line && !r.lineProfile.empty()) {
                const size_t n = std::min(prof.size(), r.lineProfile.size());
                std::memcpy(prof.data(), r.lineProfile.data(), n * sizeof(float));
                break;
            }
        }
        env->SetFloatArrayRegion(lineProfileOut, 0, 48, prof.data());
    }
}

JNIEXPORT jstring JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeGetDeviceSummary(JNIEnv* env, jclass) {
    EngineState* eng = getEngine();
    std::lock_guard<std::mutex> dlk(eng->dataMutex);
    std::string gpu = eng->renderer.gpuName();
    std::string summary =
        eng->latestTelemetry.modelName + "|" +
        eng->latestTelemetry.serialNumber + "|" +
        eng->latestTelemetry.firmwareVersion + "|" +
        gpu;
    return env->NewStringUTF(summary.c_str());
}

JNIEXPORT jbyteArray JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeEmbedRadiometricJpeg(
    JNIEnv* env, jclass, jbyteArray jpegBytes
) {
    EngineState* eng = getEngine();
    jsize len = env->GetArrayLength(jpegBytes);
    std::vector<uint8_t> inVec(len);
    env->GetByteArrayRegion(jpegBytes, 0, len, reinterpret_cast<jbyte*>(inVec.data()));

    RadiometricFilePayload payload;
    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        if (!eng->hasValidFrame) return nullptr;
        payload.telemetry = eng->latestTelemetry;
        payload.nuc256x192.assign(eng->latestNuc.begin(), eng->latestNuc.end());
        payload.kTable256x192.assign(eng->radiometry.kTable().begin(), eng->radiometry.kTable().end());
    }
    {
        std::lock_guard<std::mutex> clk(eng->cfgMutex);
        payload.env = eng->env;
    }

    std::vector<uint8_t> outVec;
    if (!embedRadiometricApp2IntoJpeg(inVec, payload, outVec)) {
        return nullptr;
    }
    jbyteArray out = env->NewByteArray(static_cast<jsize>(outVec.size()));
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(outVec.size()), reinterpret_cast<const jbyte*>(outVec.data()));
    return out;
}

// Renders current frame into an RGBA 512x384 int array for Radiometric JPEG preview & PDF reports
JNIEXPORT jintArray JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeRenderSnapshotRgba(JNIEnv* env, jclass) {
    EngineState* eng = getEngine();
    std::vector<float> tempCopy;
    RadiometrySnapshot snapCopy{};
    {
        std::lock_guard<std::mutex> dlk(eng->dataMutex);
        if (!eng->hasValidFrame) return nullptr;
        tempCopy.assign(eng->latestTemp.begin(), eng->latestTemp.end());
        snapCopy = eng->latestSnap;
    }
    RenderSettings cfg;
    {
        std::lock_guard<std::mutex> clk(eng->cfgMutex);
        cfg = eng->renderCfg;
    }
    std::vector<float> npuCopy;
    bool hasNpu = false;
    {
        std::lock_guard<std::mutex> nlk(eng->npuMutex);
        if (eng->hasNpuSr) { npuCopy.assign(eng->npuSrBuf.begin(), eng->npuSrBuf.end()); hasNpu = true; }
    }
    std::vector<uint8_t> visCopy;
    int vw = 0, vh = 0;
    {
        std::lock_guard<std::mutex> vlk(eng->visMutex);
        if (!eng->visLuma.empty() && cfg.msxMode != MsxMode::Off) {
            visCopy = eng->visLuma; vw = eng->visW; vh = eng->visH;
        }
    }

    auto snapRef = std::make_unique<RollingMfsrRef>();
    std::vector<uint32_t> rgba(kHrPixelCount);
    RenderSettings snapCfg = cfg;
    snapCfg.mfsrEnabled = false;
    snapRef->splatAndRenderRgba(
        tempCopy.data(), hasNpu ? npuCopy.data() : nullptr,
        visCopy.empty() ? nullptr : visCopy.data(), vw, vh,
        snapCfg, snapCopy, rgba.data()
    );

    // Convert little-endian ABGR -> Android ARGB_8888 int
    for (uint32_t& px : rgba) {
        const uint32_t r = px & 0xFFu;
        const uint32_t g = (px >> 8) & 0xFFu;
        const uint32_t b = (px >> 16) & 0xFFu;
        px = (0xFFu << 24) | (r << 16) | (g << 8) | b;
    }

    jintArray out = env->NewIntArray(kHrPixelCount);
    env->SetIntArrayRegion(out, 0, kHrPixelCount, reinterpret_cast<const jint*>(rgba.data()));
    return out;
}

// Gallery post-capture radiometric re-analysis: extracts AETHERIR NUC + re-renders 512x384 ARGB + summary
JNIEXPORT jintArray JNICALL
Java_net_nateshome_thermal_nativebridge_NativeThermalBridge_nativeReanalyzeRadiometricJpeg(
    JNIEnv* env, jclass,
    jbyteArray fileBytes,
    jint paletteId, jboolean autoSpan, jfloat minC, jfloat maxC, jfloat emissivity,
    jfloatArray spotCoords, jfloatArray outStats
) {
    if (!fileBytes) return nullptr;
    jsize len = env->GetArrayLength(fileBytes);
    std::vector<uint8_t> raw(len);
    env->GetByteArrayRegion(fileBytes, 0, len, reinterpret_cast<jbyte*>(raw.data()));

    RadiometricFilePayload payload;
    if (!extractRadiometricApp2FromJpeg(raw.data(), raw.size(), payload)) {
        return nullptr;
    }

    auto engine = std::make_unique<RadiometryEngine>();
    if (!payload.kTable256x192.empty()) {
        auto kArr = std::make_unique<std::array<uint16_t, kPixelCount>>();
        std::memcpy(kArr->data(), payload.kTable256x192.data(), kPixelCount * sizeof(uint16_t));
        engine->setKTable(*kArr);
    }

    EnvironmentParams ep = payload.env;
    if (emissivity > 0.05f) ep.emissivity = emissivity;

    std::vector<RoiDefinition> rois;
    if (spotCoords && env->GetArrayLength(spotCoords) >= 2) {
        jfloat* sc = env->GetFloatArrayElements(spotCoords, nullptr);
        RoiDefinition s;
        s.id = 1;
        s.type = RoiType::Spot;
        s.x1 = sc[0];
        s.y1 = sc[1];
        rois.push_back(s);
        env->ReleaseFloatArrayElements(spotCoords, sc, JNI_ABORT);
    }

    RadiometrySnapshot snap;
    engine->evaluateFromNuc(payload.nuc256x192.data(), payload.telemetry, ep, rois, snap);

    if (outStats && env->GetArrayLength(outStats) >= 6) {
        float st[6] = {
            snap.minTempC,
            snap.maxTempC,
            snap.avgTempC,
            snap.centerTempC,
            snap.roiResults.empty() ? snap.centerTempC : snap.roiResults[0].avgTempC,
            payload.env.emissivity
        };
        env->SetFloatArrayRegion(outStats, 0, 6, st);
    }

    RenderSettings rcfg;
    rcfg.palette = static_cast<PaletteId>(paletteId);
    rcfg.autoSpan = (autoSpan == JNI_TRUE);
    rcfg.manualMinC = minC;
    rcfg.manualMaxC = maxC;
    rcfg.mfsrEnabled = false;
    rcfg.ddeStrength = 0.9f;

    auto ref = std::make_unique<RollingMfsrRef>();
    std::vector<uint32_t> rgba(kHrPixelCount);
    ref->splatAndRenderRgba(engine->tempBuffer().data(), nullptr, nullptr, 0, 0, rcfg, snap, rgba.data());
    for (uint32_t& px : rgba) {
        const uint32_t r = px & 0xFFu;
        const uint32_t g = (px >> 8) & 0xFFu;
        const uint32_t b = (px >> 16) & 0xFFu;
        px = (0xFFu << 24) | (r << 16) | (g << 8) | b;
    }
    jintArray out = env->NewIntArray(kHrPixelCount);
    env->SetIntArrayRegion(out, 0, kHrPixelCount, reinterpret_cast<const jint*>(rgba.data()));
    return out;
}

} // extern "C"
