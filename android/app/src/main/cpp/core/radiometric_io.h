#pragma once

#include "protocol.h"
#include "radiometry.h"
#include <cstdint>
#include <string>
#include <vector>

namespace thermalcore {

struct RadiometricFilePayload {
    uint32_t width = kWidth;
    uint32_t height = kHeight;
    FrameTelemetry telemetry{};
    EnvironmentParams env{};
    std::vector<float> nuc256x192;
    std::vector<uint16_t> kTable256x192;
};

// Appends a lossless zlib-compressed `AETHERIR` APP2 block into an existing JPEG byte stream.
bool embedRadiometricApp2IntoJpeg(
    const std::vector<uint8_t>& jpegBytes,
    const RadiometricFilePayload& payload,
    std::vector<uint8_t>& outJpegBytes
);

// Extracts an `AETHERIR` APP2 payload from a saved Radiometric JPEG file.
bool extractRadiometricApp2FromJpeg(
    const uint8_t* jpegBytes,
    size_t size,
    RadiometricFilePayload& outPayload
);

} // namespace thermalcore
