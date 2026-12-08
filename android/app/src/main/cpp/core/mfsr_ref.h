#pragma once

#include "protocol.h"
#include "radiometry.h"
#include <array>
#include <cstdint>
#include <vector>

namespace thermalcore {

constexpr int kHrWidth = kWidth * 2;   // 512
constexpr int kHrHeight = kHeight * 2; // 384
constexpr int kHrPixelCount = kHrWidth * kHrHeight; // 196,608

enum class PaletteId : int {
    Ironbow = 0,
    WhiteHot = 1,
    BlackHot = 2,
    Inferno = 3,
    Magma = 4,
    Plasma = 5,
    RainbowHi = 6,
    Lava = 7,
    Arctic = 8,
    Medical = 9,
    Copper = 10,
    RedHot = 11
};

enum class IsothermMode : int {
    Off = 0,
    Above = 1,
    Below = 2,
    Interval = 3,
    DualBand = 4
};

enum class MsxMode : int {
    Off = 0,
    Edges = 1,
    OverlayBlend = 2,
    PictureInPicture = 3
};

struct RenderSettings {
    PaletteId palette = PaletteId::Ironbow;
    bool autoSpan = true;
    float manualMinC = 15.0f;
    float manualMaxC = 40.0f;
    bool mfsrEnabled = true;
    float ddeStrength = 1.0f;       // 0..2.0
    float srAiBlend = 0.70f;        // 0..1.0 blend with NPU 2x super-res output
    IsothermMode isothermMode = IsothermMode::Off;
    float isothermLowC = 28.0f;
    float isothermHighC = 38.0f;
    MsxMode msxMode = MsxMode::Off;
    float msxStrength = 0.65f;
    float parallaxX = 0.0f;         // -0.25..+0.25 normalized
    float parallaxY = 0.0f;
    float msxZoom = 1.15f;
};

struct AlignmentShift {
    float dx = 0.0f;
    float dy = 0.0f;
    float confidence = 0.0f;
};

class RollingMfsrRef {
public:
    RollingMfsrRef();
    void reset();

    // Estimate 2-DOF sub-pixel shift (dx, dy) between previous reference and current 256x192 temp map
    // using inverse-compositional Lucas-Kanade with gradient gating, then return shift for GPU/CPU splat.
    AlignmentShift estimateShift(const float* temp256x192);

    // CPU reference splat + cored DDE + colormap render (also drives Radiometric JPEG preview & non-Vulkan fallback)
    void splatAndRenderRgba(
        const float* temp256x192,
        const float* npuSr512x384, // optional nullable
        const uint8_t* visibleLuma640x480, // optional nullable
        int visWidth,
        int visHeight,
        const RenderSettings& cfg,
        const RadiometrySnapshot& snap,
        uint32_t* outRgba512x384
    );

private:
    bool hasRef_ = false;
    std::array<float, kPixelCount> refFrame_{};
    std::array<float, kPixelCount> refGx_{};
    std::array<float, kPixelCount> refGy_{};
    float invHxx_ = 0.0f, invHxy_ = 0.0f, invHyy_ = 0.0f;
    std::array<float, kHrPixelCount> accumVal_{};
    std::array<float, kHrPixelCount> accumWeight_{};
    bool hasAccum_ = false;
};

void samplePaletteRgb(PaletteId palette, float t, uint8_t& r, uint8_t& g, uint8_t& b);

// Synthetic 14-bit hardware frame generator so Demo Mode exercises the exact live NUC/Vulkan/NPU pipeline
class DemoFrameGenerator {
public:
    DemoFrameGenerator();
    void setGainMode(GainMode mode);
    void triggerShutter();
    RawFrame nextFrame(uint64_t hostTimestampNs);

private:
    uint64_t tick_ = 0;
    GainMode gainMode_ = GainMode::HighSensitivity120;
    int shutterFramesLeft_ = 0;
    std::array<uint16_t, kPixelCount> syntheticK_{};
    std::array<uint16_t, kPixelCount> syntheticB_{};
};

} // namespace thermalcore
