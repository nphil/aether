#include "radiometric_io.h"
#include <cstring>
#include <zlib.h>

namespace thermalcore {

namespace {

constexpr uint8_t kMagic[8] = {'A', 'E', 'T', 'H', 'E', 'R', 'I', 'R'};
constexpr uint16_t kVersion = 1;

struct PackedHeader {
    uint8_t magic[8];
    uint16_t version;
    uint16_t width;
    uint16_t height;
    uint16_t shutAvg;
    float fpaTempC;
    float shutTempC;
    CalibCoefficients cal;
    EnvironmentParams env;
    uint32_t rawZlibSize;
    uint32_t kZlibSize;
};

} // namespace

bool embedRadiometricApp2IntoJpeg(
    const std::vector<uint8_t>& jpegBytes,
    const RadiometricFilePayload& payload,
    std::vector<uint8_t>& outJpegBytes
) {
    if (jpegBytes.size() < 4 || jpegBytes[0] != 0xFF || jpegBytes[1] != 0xD8) {
        return false;
    }
    if (payload.nuc256x192.size() != kPixelCount) {
        return false;
    }

    // Compress float32 NUC (196,608 B -> ~40-60 KB zlib) and K-table
    uLongf nucBound = compressBound(static_cast<uLong>(payload.nuc256x192.size() * sizeof(float)));
    std::vector<uint8_t> nucComp(nucBound);
    if (compress2(
            nucComp.data(), &nucBound,
            reinterpret_cast<const Bytef*>(payload.nuc256x192.data()),
            static_cast<uLong>(payload.nuc256x192.size() * sizeof(float)),
            6
        ) != Z_OK) {
        return false;
    }
    nucComp.resize(nucBound);

    std::vector<uint8_t> kComp;
    if (payload.kTable256x192.size() == kPixelCount) {
        uLongf kBound = compressBound(static_cast<uLong>(payload.kTable256x192.size() * sizeof(uint16_t)));
        kComp.resize(kBound);
        if (compress2(
                kComp.data(), &kBound,
                reinterpret_cast<const Bytef*>(payload.kTable256x192.data()),
                static_cast<uLong>(payload.kTable256x192.size() * sizeof(uint16_t)),
                6
            ) != Z_OK) {
            return false;
        }
        kComp.resize(kBound);
    }

    PackedHeader hdr{};
    std::memcpy(hdr.magic, kMagic, 8);
    hdr.version = kVersion;
    hdr.width = kWidth;
    hdr.height = kHeight;
    hdr.shutAvg = payload.telemetry.shutAvg;
    hdr.fpaTempC = payload.telemetry.fpaTempC;
    hdr.shutTempC = payload.telemetry.shutTempC;
    hdr.cal = payload.telemetry.activeCalib;
    hdr.env = payload.env;
    hdr.rawZlibSize = static_cast<uint32_t>(nucComp.size());
    hdr.kZlibSize = static_cast<uint32_t>(kComp.size());

    std::vector<uint8_t> blob(sizeof(PackedHeader) + nucComp.size() + kComp.size());
    std::memcpy(blob.data(), &hdr, sizeof(PackedHeader));
    std::memcpy(blob.data() + sizeof(PackedHeader), nucComp.data(), nucComp.size());
    if (!kComp.empty()) {
        std::memcpy(blob.data() + sizeof(PackedHeader) + nucComp.size(), kComp.data(), kComp.size());
    }

    // Split across APP2 markers (max 60,000 bytes per segment so standard JPEG parsers never fail)
    constexpr size_t kChunkMax = 60000;
    const uint16_t totalChunks = static_cast<uint16_t>((blob.size() + kChunkMax - 1) / kChunkMax);

    outJpegBytes.clear();
    outJpegBytes.reserve(jpegBytes.size() + blob.size() + totalChunks * 16);
    // Emit SOI (0xFF 0xD8)
    outJpegBytes.push_back(0xFF);
    outJpegBytes.push_back(0xD8);

    size_t offset = 0;
    for (uint16_t idx = 0; idx < totalChunks; ++idx) {
        const size_t chunkLen = std::min(kChunkMax, blob.size() - offset);
        // Header: 8B 'AETHERIR' + 2B chunkIdx + 2B totalChunks = 12 bytes + chunkLen
        const uint16_t segLen = static_cast<uint16_t>(2 + 12 + chunkLen);
        outJpegBytes.push_back(0xFF);
        outJpegBytes.push_back(0xE2); // APP2
        outJpegBytes.push_back(static_cast<uint8_t>((segLen >> 8) & 0xFF));
        outJpegBytes.push_back(static_cast<uint8_t>(segLen & 0xFF));
        outJpegBytes.insert(outJpegBytes.end(), kMagic, kMagic + 8);
        outJpegBytes.push_back(static_cast<uint8_t>(idx & 0xFF));
        outJpegBytes.push_back(static_cast<uint8_t>((idx >> 8) & 0xFF));
        outJpegBytes.push_back(static_cast<uint8_t>(totalChunks & 0xFF));
        outJpegBytes.push_back(static_cast<uint8_t>((totalChunks >> 8) & 0xFF));
        outJpegBytes.insert(outJpegBytes.end(), blob.begin() + offset, blob.begin() + offset + chunkLen);
        offset += chunkLen;
    }

    // Append original JPEG after SOI
    outJpegBytes.insert(outJpegBytes.end(), jpegBytes.begin() + 2, jpegBytes.end());
    return true;
}

bool extractRadiometricApp2FromJpeg(
    const uint8_t* jpegBytes,
    size_t size,
    RadiometricFilePayload& outPayload
) {
    if (!jpegBytes || size < 16 || jpegBytes[0] != 0xFF || jpegBytes[1] != 0xD8) {
        return false;
    }

    std::vector<std::vector<uint8_t>> chunks;
    size_t pos = 2;
    while (pos + 4 < size) {
        if (jpegBytes[pos] != 0xFF) break;
        const uint8_t marker = jpegBytes[pos + 1];
        if (marker == 0xDA || marker == 0xD9) break; // SOS or EOI
        const uint16_t segLen = (static_cast<uint16_t>(jpegBytes[pos + 2]) << 8) | jpegBytes[pos + 3];
        if (segLen < 2 || pos + 2 + segLen > size) break;

        if (marker == 0xE2 && segLen >= 14) {
            const uint8_t* seg = jpegBytes + pos + 4;
            if (std::memcmp(seg, kMagic, 8) == 0) {
                const uint16_t idx = static_cast<uint16_t>(seg[8]) | (static_cast<uint16_t>(seg[9]) << 8);
                const uint16_t total = static_cast<uint16_t>(seg[10]) | (static_cast<uint16_t>(seg[11]) << 8);
                if (total > 0 && total <= 32 && idx < total) {
                    if (chunks.size() != total) chunks.resize(total);
                    chunks[idx].assign(seg + 12, seg + (segLen - 2));
                }
            }
        }
        pos += 2 + segLen;
    }

    if (chunks.empty()) return false;
    std::vector<uint8_t> blob;
    for (const auto& c : chunks) {
        if (c.empty()) return false;
        blob.insert(blob.end(), c.begin(), c.end());
    }
    if (blob.size() < sizeof(PackedHeader)) return false;

    PackedHeader hdr{};
    std::memcpy(&hdr, blob.data(), sizeof(PackedHeader));
    if (std::memcmp(hdr.magic, kMagic, 8) != 0 || hdr.version != kVersion) return false;
    if (sizeof(PackedHeader) + hdr.rawZlibSize + hdr.kZlibSize > blob.size()) return false;

    outPayload.width = hdr.width;
    outPayload.height = hdr.height;
    outPayload.telemetry.shutAvg = hdr.shutAvg;
    outPayload.telemetry.fpaTempC = hdr.fpaTempC;
    outPayload.telemetry.shutTempC = hdr.shutTempC;
    outPayload.telemetry.gainMode = (hdr.shutAvg == 2000) ? GainMode::WideDynamic400 : GainMode::HighSensitivity120;
    outPayload.telemetry.activeCalib = hdr.cal;
    outPayload.telemetry.valid = true;
    outPayload.env = hdr.env;

    outPayload.nuc256x192.resize(kPixelCount);
    uLongf destLen = kPixelCount * sizeof(float);
    if (uncompress(
            reinterpret_cast<Bytef*>(outPayload.nuc256x192.data()),
            &destLen,
            blob.data() + sizeof(PackedHeader),
            hdr.rawZlibSize
        ) != Z_OK || destLen != kPixelCount * sizeof(float)) {
        return false;
    }

    if (hdr.kZlibSize > 0) {
        outPayload.kTable256x192.resize(kPixelCount);
        uLongf kLen = kPixelCount * sizeof(uint16_t);
        if (uncompress(
                reinterpret_cast<Bytef*>(outPayload.kTable256x192.data()),
                &kLen,
                blob.data() + sizeof(PackedHeader) + hdr.rawZlibSize,
                hdr.kZlibSize
            ) != Z_OK) {
            outPayload.kTable256x192.clear();
        }
    }
    return true;
}

} // namespace thermalcore
