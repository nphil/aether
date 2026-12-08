#pragma once

#include "protocol.h"
#include <array>
#include <cstdint>
#include <vector>

namespace thermalcore {

struct EnvironmentParams {
    float emissivity = 0.98f;
    float reflectedTempC = 25.0f;
    float airTempC = 25.0f;
    float humidity = 0.45f; // 0.01..1.0
    float distanceM = 1.0f;
    float tempOffsetC = 0.0f;
    bool useAtmosphericTransmittance = true;
};

enum class RoiType : int {
    Spot = 0,
    Line = 1,
    Rect = 2,
    Circle = 3
};

struct RoiDefinition {
    int id = 0;
    RoiType type = RoiType::Spot;
    float x1 = 0.5f; // normalized [0..1]
    float y1 = 0.5f;
    float x2 = 0.5f;
    float y2 = 0.5f;
    float emissivityOverride = -1.0f; // < 0 uses global EnvironmentParams.emissivity
};

struct RoiMeasurement {
    int id = 0;
    RoiType type = RoiType::Spot;
    float minTempC = 0.0f;
    float maxTempC = 0.0f;
    float avgTempC = 0.0f;
    float stdDevC = 0.0f;
    float minX = 0.5f;
    float minY = 0.5f;
    float maxX = 0.5f;
    float maxY = 0.5f;
    std::vector<float> lineProfile; // populated for RoiType::Line (up to 64 samples)
};

struct RadiometrySnapshot {
    float minTempC = 0.0f;
    float maxTempC = 0.0f;
    float avgTempC = 0.0f;
    float centerTempC = 0.0f;
    float minX = 0.5f;
    float minY = 0.5f;
    float maxX = 0.5f;
    float maxY = 0.5f;
    float histMinC = 0.0f;
    float histMaxC = 40.0f;
    std::array<float, 128> histogram{};
    std::vector<RoiMeasurement> roiResults;
};

class RadiometryEngine {
public:
    RadiometryEngine();

    void setKTable(const std::array<uint16_t, kPixelCount>& kTable);
    void setBTable(const std::array<uint16_t, kPixelCount>& bTable);
    void captureBFromCurrentFrame(const std::array<uint16_t, kPixelCount>& pixels);
    void triggerShutterCapture();
    bool hasValidKTable() const { return hasK_; }
    bool hasValidBTable() const { return hasB_; }
    bool isShutterBusy() const { return shutterState_ != ShutterState::Idle; }

    const std::array<uint16_t, kPixelCount>& kTable() const { return kTable_; }
    const std::array<uint16_t, kPixelCount>& bTable() const { return bTable_; }
    const std::array<float, kPixelCount>& nucBuffer() const { return nucBuf_; }
    const std::array<float, kPixelCount>& tempBuffer() const { return tempBuf_; }

    void setTemporalAlpha(float alpha);
    void setDestripeEnabled(bool enabled) { destripeEnabled_ = enabled; }
    void setBadPixelHealEnabled(bool enabled) { badPixelHeal_ = enabled; }

    // Processes raw 256x192 pixels -> clean linear float NUC & full 256x192 float tempC map.
    // Returns true if frame is valid live data (false during range400 blanking or closed shutter).
    bool processFrame(
        const RawFrame& frame,
        const EnvironmentParams& env,
        const std::vector<RoiDefinition>& rois,
        RadiometrySnapshot& outSnapshot,
        bool allowShutterAutoTrigger = true
    );

    // Re-evaluate temperatures & ROIs directly from an existing 256x192 float NUC buffer (Gallery re-analysis!)
    void evaluateFromNuc(
        const float* nuc256x192,
        const FrameTelemetry& telemetry,
        const EnvironmentParams& env,
        const std::vector<RoiDefinition>& rois,
        RadiometrySnapshot& outSnapshot
    );

    float aduToBlackbodyTempC(float nucAdu, const FrameTelemetry& tel) const;
    static float computeTransmittance(float distanceM, float airTempC, float humidity);
    static float applyEnvironmentCorrection(
        float tBlackbodyC,
        float emissivity,
        float reflectedTempC,
        float airTempC,
        float transmittance,
        float corrC
    );

    float fpaDriftFromLastShutterC() const { return lastFpaDriftC_; }
    bool smartShutterRecommended() const { return smartShutterRecommended_; }

private:
    enum class ShutterState {
        Idle,
        SkipBlanking,
        Accumulating
    };

    std::array<uint16_t, kPixelCount> kTable_{};
    std::array<uint16_t, kPixelCount> bTable_{};
    std::array<bool, kPixelCount> badMask_{};
    bool hasK_ = false;
    bool hasB_ = false;

    std::array<float, kPixelCount> nucBuf_{};
    std::array<float, kPixelCount> temporalBuf_{};
    std::array<float, kPixelCount> tempBuf_{};
    bool hasTemporal_ = false;
    float temporalAlpha_ = 0.55f;
    bool destripeEnabled_ = true;
    bool badPixelHeal_ = true;

    ShutterState shutterState_ = ShutterState::Idle;
    int shutterFrameCounter_ = 0;
    std::array<uint32_t, kPixelCount> bAccum_{};
    float lastShutterFpaC_ = -999.0f;
    float lastFpaDriftC_ = 0.0f;
    bool smartShutterRecommended_ = false;
    GainMode lastGainMode_ = GainMode::HighSensitivity120;
};

} // namespace thermalcore
