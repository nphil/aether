#include <cassert>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <vector>

#include "../core/mfsr_ref.h"
#include "../core/protocol.h"
#include "../core/radiometric_io.h"
#include "../core/radiometry.h"

using namespace thermalcore;

static void writeU16LE(uint8_t* p, uint16_t v) {
    p[0] = static_cast<uint8_t>(v & 0xFF);
    p[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
}

static void writeU32LE(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>(v & 0xFF);
    p[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
    p[2] = static_cast<uint8_t>((v >> 16) & 0xFF);
    p[3] = static_cast<uint8_t>((v >> 24) & 0xFF);
}

static void testRadiometryGroundTruth() {
    // Ground-truth check matching live R-T256 capture recorded in docs/02:
    // FPA_raw=8309 -> 28.17 C, shut_raw=404 -> 25.25 C, shutAvg=6000, NUC=5623, eps=0.98 -> ~18.67 C
    RadiometryEngine engine;
    FrameTelemetry tel;
    tel.fpaRaw = 8309;
    tel.fpaTempC = (8309.0f - 8617.0f) / (-37.682f) + 20.0f;
    tel.shutAvg = 6000;
    tel.shutRaw = 404;
    tel.shutTempC = 404.0f * 0.0625f;
    tel.gainMode = GainMode::HighSensitivity120;
    tel.activeCalib = {0.214807f, 20.492048f, 1.0e-5f, 0.0077f, 0.7087f, 0.0f};
    tel.valid = true;

    const float tBb = engine.aduToBlackbodyTempC(5623.0f, tel);
    const float tau = RadiometryEngine::computeTransmittance(1.0f, 25.0f, 0.45f);
    const float tObj = RadiometryEngine::applyEnvironmentCorrection(tBb, 0.98f, 25.0f, 25.0f, tau, 0.0f);

    std::printf("[Test] FPA=%.2f C, Shut=%.2f C, BB=%.2f C, tau=%.4f, Obj(1m,e=0.98)=%.2f C\n",
                tel.fpaTempC, tel.shutTempC, tBb, tau, tObj);
    assert(std::abs(tel.fpaTempC - 28.17f) < 0.05f);
    assert(std::abs(tel.shutTempC - 25.25f) < 0.01f);
    assert(tau > 0.96f && tau < 1.00f); // fixes Camera+ -0.0 bug where tau was pinned to 1.0!
    assert(std::abs(tObj - 18.67f) < 0.40f);
}

static void testPacketAssemblerAndRadiometricJpeg() {
    PacketAssembler assembler;
    int frameCount = 0;
    int kCount = 0;
    RawFrame captured{};
    std::array<uint16_t, kPixelCount> capturedK{};

    struct Ctx { int* fc; int* kc; RawFrame* rf; std::array<uint16_t, kPixelCount>* kt; } ctx{
        &frameCount, &kCount, &captured, &capturedK
    };
    PacketAssemblerCallbacks cb{};
    cb.userData = &ctx;
    cb.onFrame = [](void* u, const RawFrame& f) {
        auto* c = static_cast<Ctx*>(u);
        ++(*c->fc);
        *c->rf = f;
    };
    cb.onKTable = [](void* u, const std::array<uint16_t, kPixelCount>& kt) {
        auto* c = static_cast<Ctx*>(u);
        ++(*c->kc);
        *c->kt = kt;
    };

    // Feed 192 K-table packets (pkt[6] = 2)
    for (int row = 1; row <= kKTablePackets; ++row) {
        std::vector<uint8_t> pkt(kPacketTotalBytes, 0);
        pkt[0] = kHeaderBytes;
        pkt[1] = 0x8C;
        writeU32LE(&pkt[2], 1000);
        pkt[6] = 0x02;
        pkt[7] = static_cast<uint8_t>(row);
        writeU16LE(&pkt[kHeaderBytes], static_cast<uint16_t>(16384 + row));
        assembler.feedPacket(pkt.data(), static_cast<int>(pkt.size()), 123456, cb);
    }
    assert(kCount == 1);
    assert(capturedK[0] == 16385);
    assert(capturedK[191 * kWidth] == 16384 + 192);

    // Feed 7 video packets (28 rows each -> 100,352 bytes total)
    for (int s = 0; s < kPacketsPerFrame; ++s) {
        std::vector<uint8_t> pkt(kPacketTotalBytes, 0);
        pkt[0] = kHeaderBytes;
        pkt[1] = (s == 6) ? 0x8E : 0x8C;
        writeU32LE(&pkt[2], 1040);
        pkt[6] = 0x01;
        pkt[7] = 0x00;
        writeU32LE(&pkt[8], static_cast<uint32_t>(1 + s * 28));
        if (s == 0) {
            writeU16LE(&pkt[kHeaderBytes], 6543);
        }
        if (s == 6) {
            // Packet 6 holds rows 168..195 (28 rows); Row 193 is slice row 25 -> byte offset 25 * 512
            const size_t r193Off = kHeaderBytes + (193 - 168) * kWidth * 2;
            writeU16LE(&pkt[r193Off], 6000);
            writeU16LE(&pkt[r193Off + 2], 404);
            std::memcpy(&pkt[r193Off + 0x50], "R-T256", 7);
        }
        assembler.feedPacket(pkt.data(), static_cast<int>(pkt.size()), 200000, cb);
    }
    assert(frameCount == 1);
    assert(captured.pixels[0] == 6543);
    assert(captured.telemetry.valid);
    assert(captured.telemetry.modelName == "R-T256");

    // Verify Radiometric APP2 round-trip into fake JPEG bytes
    DemoFrameGenerator demo;
    RadiometryEngine rad;
    rad.setKTable(capturedK);
    RawFrame df = demo.nextFrame(40000000ull);
    RadiometrySnapshot snap;
    EnvironmentParams env;
    assert(rad.processFrame(df, env, {}, snap));

    std::vector<uint8_t> fakeJpeg = {0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x04, 0x00, 0x00, 0xFF, 0xDA, 0x11, 0x22, 0xFF, 0xD9};
    RadiometricFilePayload payload;
    payload.telemetry = df.telemetry;
    payload.env = env;
    payload.nuc256x192.assign(rad.nucBuffer().begin(), rad.nucBuffer().end());
    payload.kTable256x192.assign(capturedK.begin(), capturedK.end());

    std::vector<uint8_t> outJpeg;
    assert(embedRadiometricApp2IntoJpeg(fakeJpeg, payload, outJpeg));

    RadiometricFilePayload loaded;
    assert(extractRadiometricApp2FromJpeg(outJpeg.data(), outJpeg.size(), loaded));
    assert(loaded.nuc256x192.size() == kPixelCount);
    assert(std::abs(loaded.nuc256x192[1000] - payload.nuc256x192[1000]) < 1e-5f);

    // Verify RollingMfsrRef renders finite RGBA
    RollingMfsrRef mfsr;
    RenderSettings rcfg;
    std::vector<uint32_t> rgba(kHrPixelCount, 0);
    mfsr.splatAndRenderRgba(rad.tempBuffer().data(), nullptr, nullptr, 0, 0, rcfg, snap, rgba.data());
    assert((rgba[kHrWidth * 100 + 200] & 0xFF000000u) == 0xFF000000u);
    std::printf("[Test] PacketAssembler, DemoGen, MFSR, and AETHERIR JPEG round-trip PASSED!\n");
}

int main() {
    testRadiometryGroundTruth();
    testPacketAssemblerAndRadiometricJpeg();
    return 0;
}
