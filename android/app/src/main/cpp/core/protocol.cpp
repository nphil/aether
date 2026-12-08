#include "protocol.h"
#include <algorithm>
#include <cstring>

namespace thermalcore {

namespace {

inline uint16_t readU16LE(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

inline uint32_t readU32LE(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

inline float readFloatLE(const uint8_t* p) {
    uint32_t u = readU32LE(p);
    float f = 0.0f;
    std::memcpy(&f, &u, sizeof(float));
    return f;
}

inline std::string readAsciiZ(const uint8_t* p, size_t maxLen) {
    size_t len = 0;
    while (len < maxLen && p[len] != '\0') {
        char c = static_cast<char>(p[len]);
        if (c < 0x20 || c > 0x7E) break;
        ++len;
    }
    return std::string(reinterpret_cast<const char*>(p), len);
}

CalibCoefficients parseCalibBlock(const uint8_t* bytes, bool withCorr) {
    CalibCoefficients c;
    c.a = readFloatLE(bytes + 0);
    c.b = readFloatLE(bytes + 4);
    c.ka = readFloatLE(bytes + 8);
    c.kb = readFloatLE(bytes + 12);
    c.kc = readFloatLE(bytes + 16);
    c.calCorr = withCorr ? readFloatLE(bytes + 20) : 0.0f;
    return c;
}

} // namespace

FrameTelemetry parseTelemetryRows(const uint16_t* words512, uint32_t cameraTickMs) {
    FrameTelemetry t;
    t.cameraTickMs = cameraTickMs;
    const uint8_t* raw = reinterpret_cast<const uint8_t*>(words512);
    const uint8_t* r192 = raw + 0;
    const uint8_t* r193 = raw + 512;
    const uint8_t* r194 = raw + 1024;

    t.sceneMeanRaw = readU16LE(r192 + 0x00);
    t.fpaRaw = readU16LE(r192 + 0x02);
    t.statusWord = readU16LE(r192 + 0x20);
    t.fpaTempC = (static_cast<float>(t.fpaRaw) - 8617.0f) / (-37.682f) + 20.0f;

    t.shutAvg = readU16LE(r193 + 0x00);
    t.shutRaw = readU16LE(r193 + 0x02);
    if (t.shutRaw < 0x0801) {
        t.shutTempC = static_cast<float>(t.shutRaw) * 0.0625f;
    } else {
        int16_t signedVal = static_cast<int16_t>(t.shutRaw);
        t.shutTempC = static_cast<float>(signedVal) * 0.0625f;
    }

    t.gainMode = (t.shutAvg == 2000) ? GainMode::WideDynamic400 : GainMode::HighSensitivity120;
    t.activeCalib = parseCalibBlock(r193 + 0x06, true);
    t.lowRangeCalib = parseCalibBlock(r194 + 0x60, false);
    t.highRangeCalib = parseCalibBlock(r194 + 0x8A, false);

    t.defaultReflC = readFloatLE(r193 + 0x1E);
    t.defaultAirC = readFloatLE(r193 + 0x22);
    t.defaultHumidity = readFloatLE(r193 + 0x26);
    t.defaultEmissivity = readFloatLE(r193 + 0x2A);
    t.defaultDistanceM = readU16LE(r193 + 0x2E);

    t.firmwareVersion = readAsciiZ(r193 + 0x30, 16);
    t.serialNumber = readAsciiZ(r193 + 0x40, 16);
    t.modelName = readAsciiZ(r193 + 0x50, 16);
    t.valid = (t.shutAvg == 6000 || t.shutAvg == 2000 || t.shutAvg == 1500);
    return t;
}

PacketAssembler::PacketAssembler() {
    reset();
}

void PacketAssembler::reset() {
    frameBuf_.fill(0);
    packetMask_ = 0;
    activeOddFlag_ = -1;
    lastFrameTickMs_ = 0;
    kBuf_.fill(16384);
    kSeen_.fill(false);
    kCollected_ = 0;
}

void PacketAssembler::feedPacket(
    const uint8_t* data,
    int length,
    uint64_t hostTimestampNs,
    const PacketAssemblerCallbacks& cb
) {
    if (!data || length < kHeaderBytes + kKTableRowBytes) {
        ++packetsDropped_;
        return;
    }

    const uint8_t hdrLen = data[0];
    const uint8_t tag = data[1];
    const uint32_t tickMs = readU32LE(data + 2);
    const uint8_t pktType = data[6];
    const uint8_t kRow1Based = data[7];
    const uint32_t startRow1Based = readU32LE(data + 8);

    if (hdrLen != kHeaderBytes) {
        ++packetsDropped_;
        return;
    }

    if (pktType == 0x02) {
        // K-table gain row packet: row index 1..192, 512 bytes @ +12
        if (kRow1Based >= 1 && kRow1Based <= kKTablePackets) {
            const int rowIdx = static_cast<int>(kRow1Based) - 1;
            const uint8_t* src = data + kHeaderBytes;
            uint16_t* dst = kBuf_.data() + rowIdx * kWidth;
            for (int x = 0; x < kWidth; ++x) {
                dst[x] = readU16LE(src + x * 2);
            }
            if (!kSeen_[rowIdx]) {
                kSeen_[rowIdx] = true;
                ++kCollected_;
            }
            if (kCollected_ == kKTablePackets) {
                if (cb.onKTable) {
                    cb.onKTable(cb.userData, kBuf_);
                }
                kSeen_.fill(false);
                kCollected_ = 0;
            }
        }
        return;
    }

    if (pktType != 0x01 || length < kPacketTotalBytes) {
        ++packetsDropped_;
        return;
    }

    // Video packet slice starting at 1-based row: {1, 29, 57, 85, 113, 141, 169}
    if (startRow1Based < 1 || ((startRow1Based - 1) % 28) != 0) {
        ++packetsDropped_;
        return;
    }
    const int sliceIdx = static_cast<int>((startRow1Based - 1) / 28);
    if (sliceIdx < 0 || sliceIdx >= kPacketsPerFrame) {
        ++packetsDropped_;
        return;
    }

    int oddFlag = -1;
    bool isEnd = false;
    if (tag == 0x8C) { oddFlag = 0; isEnd = false; }
    else if (tag == 0x8E) { oddFlag = 0; isEnd = true; }
    else if (tag == 0x8D) { oddFlag = 1; isEnd = false; }
    else if (tag == 0x8F) { oddFlag = 1; isEnd = true; }
    else {
        ++packetsDropped_;
        return;
    }

    if (activeOddFlag_ != -1 && activeOddFlag_ != oddFlag) {
        // New frame toggle arrived before prior frame completed
        if (packetMask_ != 0 && packetMask_ != 0x7F) {
            ++packetsDropped_;
        }
        packetMask_ = 0;
    }
    activeOddFlag_ = oddFlag;
    lastFrameTickMs_ = tickMs;

    const size_t byteOffset = static_cast<size_t>(sliceIdx) * kPacketPayloadBytes;
    std::memcpy(frameBuf_.data() + byteOffset, data + kHeaderBytes, kPacketPayloadBytes);
    packetMask_ |= static_cast<uint8_t>(1u << sliceIdx);

    if (packetMask_ == 0x7F || (isEnd && sliceIdx == 6 && packetMask_ == 0x7F)) {
        finalizeFrame(tickMs, hostTimestampNs, cb);
        packetMask_ = 0;
        activeOddFlag_ = -1;
    }
}

void PacketAssembler::finalizeFrame(uint32_t tickMs, uint64_t hostTimestampNs, const PacketAssemblerCallbacks& cb) {
    RawFrame out;
    out.hostTimestampNs = hostTimestampNs;
    out.sequenceNumber = ++framesAssembled_;

    const uint8_t* src = frameBuf_.data();
    for (int i = 0; i < kPixelCount; ++i) {
        out.pixels[i] = readU16LE(src + i * 2);
    }
    for (int i = 0; i < kWidth * 4; ++i) {
        out.telemetryRows[i] = readU16LE(src + (kPixelCount + i) * 2);
    }
    out.telemetry = parseTelemetryRows(out.telemetryRows.data(), tickMs);

    if (cb.onFrame) {
        cb.onFrame(cb.userData, out);
    }
}

} // namespace thermalcore
