#pragma once

#include <array>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace thermalcore {

constexpr uint16_t kVendorId = 0x04B4;
constexpr uint16_t kProductId = 0x000A;
constexpr uint8_t kEpBulkIn = 0x82;
constexpr uint8_t kEpBulkOut = 0x06;
constexpr int kWidth = 256;
constexpr int kHeight = 192;
constexpr int kTotalRows = 196;
constexpr int kPixelCount = kWidth * kHeight;          // 49,152
constexpr int kFrameWordCount = kWidth * kTotalRows;   // 50,176
constexpr int kHeaderBytes = 12;
constexpr int kPacketPayloadBytes = 28 * kWidth * 2;   // 14,336 (28 rows)
constexpr int kPacketTotalBytes = kHeaderBytes + kPacketPayloadBytes; // 14,348
constexpr int kPacketsPerFrame = 7;
constexpr int kStrippedFrameBytes = kFrameWordCount * 2; // 100,352
constexpr int kWireFrameBytes = kPacketsPerFrame * kPacketTotalBytes; // 100,436
constexpr int kKTablePackets = 192;
constexpr int kKTableRowBytes = kWidth * 2;            // 512

// Confirmed Host -> Device EP 0x06 2-byte big-endian opcodes
constexpr uint16_t kCmdShutterNuc = 0x8000;
constexpr uint16_t kCmdRangeHighGain = 0x8020; // -20..120 C (mode 120)
constexpr uint16_t kCmdRangeLowGain = 0x8021;  // 120..450 C (mode 400)
constexpr uint16_t kCmdReadKTable = 0x8081;    // streams 192 K-table rows

enum class GainMode : int {
    HighSensitivity120 = 120,
    WideDynamic400 = 400
};

struct CalibCoefficients {
    float a = 0.214807f;
    float b = 20.492048f;
    float ka = 1.0e-5f;
    float kb = 0.0077f;
    float kc = 0.7087f;
    float calCorr = 0.0f;
};

struct FrameTelemetry {
    uint32_t cameraTickMs = 0;
    uint16_t sceneMeanRaw = 0;
    uint16_t fpaRaw = 0;
    uint16_t statusWord = 0;
    uint16_t shutAvg = 6000;
    uint16_t shutRaw = 0;
    float fpaTempC = 25.0f;
    float shutTempC = 25.0f;
    GainMode gainMode = GainMode::HighSensitivity120;
    CalibCoefficients activeCalib;
    CalibCoefficients lowRangeCalib;
    CalibCoefficients highRangeCalib;
    float defaultReflC = 25.0f;
    float defaultAirC = 25.0f;
    float defaultHumidity = 0.45f;
    float defaultEmissivity = 0.98f;
    uint16_t defaultDistanceM = 1;
    std::string firmwareVersion;
    std::string serialNumber;
    std::string modelName;
    bool valid = false;
};

struct RawFrame {
    std::array<uint16_t, kPixelCount> pixels{};
    std::array<uint16_t, kWidth * 4> telemetryRows{};
    FrameTelemetry telemetry{};
    uint64_t hostTimestampNs = 0;
    uint64_t sequenceNumber = 0;
};

struct PacketAssemblerCallbacks {
    void* userData = nullptr;
    void (*onFrame)(void* userData, const RawFrame& frame) = nullptr;
    void (*onKTable)(void* userData, const std::array<uint16_t, kPixelCount>& kTable) = nullptr;
};

class PacketAssembler {
public:
    PacketAssembler();
    void reset();
    void feedPacket(const uint8_t* data, int length, uint64_t hostTimestampNs, const PacketAssemblerCallbacks& cb);
    uint64_t framesAssembled() const { return framesAssembled_; }
    uint64_t packetsDropped() const { return packetsDropped_; }

private:
    std::array<uint8_t, kStrippedFrameBytes> frameBuf_{};
    uint8_t packetMask_ = 0;
    int activeOddFlag_ = -1; // 0 = 0x8c/0x8e, 1 = 0x8d/0x8f
    uint32_t lastFrameTickMs_ = 0;

    std::array<uint16_t, kPixelCount> kBuf_{};
    std::array<bool, kKTablePackets> kSeen_{};
    int kCollected_ = 0;

    uint64_t framesAssembled_ = 0;
    uint64_t packetsDropped_ = 0;

    void finalizeFrame(uint32_t tickMs, uint64_t hostTimestampNs, const PacketAssemblerCallbacks& cb);
};

FrameTelemetry parseTelemetryRows(const uint16_t* row192, uint32_t cameraTickMs);

} // namespace thermalcore
