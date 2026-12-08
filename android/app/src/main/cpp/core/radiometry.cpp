#include "radiometry.h"
#include <algorithm>
#include <cmath>
#include <numeric>

namespace thermalcore {

namespace {

constexpr float kKelvinOffset = 273.15f;

inline float pow4(float x) {
    float x2 = x * x;
    return x2 * x2;
}

} // namespace

RadiometryEngine::RadiometryEngine() {
    kTable_.fill(16384);
    bTable_.fill(6000);
    badMask_.fill(false);
    nucBuf_.fill(6000.0f);
    temporalBuf_.fill(6000.0f);
    tempBuf_.fill(25.0f);
}

void RadiometryEngine::setKTable(const std::array<uint16_t, kPixelCount>& kTable) {
    kTable_ = kTable;
    for (int i = 0; i < kPixelCount; ++i) {
        badMask_[i] = (kTable_[i] == 0);
    }
    hasK_ = true;
}

void RadiometryEngine::setBTable(const std::array<uint16_t, kPixelCount>& bTable) {
    bTable_ = bTable;
    hasB_ = true;
}

void RadiometryEngine::captureBFromCurrentFrame(const std::array<uint16_t, kPixelCount>& pixels) {
    bTable_ = pixels;
    hasB_ = true;
    hasTemporal_ = false;
}

void RadiometryEngine::triggerShutterCapture() {
    shutterState_ = ShutterState::SkipBlanking;
    shutterFrameCounter_ = 0;
    bAccum_.fill(0);
    hasTemporal_ = false;
}

void RadiometryEngine::setTemporalAlpha(float alpha) {
    temporalAlpha_ = std::clamp(alpha, 0.10f, 1.0f);
}

float RadiometryEngine::computeTransmittance(float distanceM, float airTempC, float humidity) {
    if (distanceM <= 0.05f) return 1.0f;
    // Standard LWIR atmospheric attenuation approximation (MM5 / Passman-Larmore empirical form)
    const float h = std::clamp(humidity, 0.01f, 1.0f);
    const float t = airTempC;
    const float vaporPressure = h * std::exp(
        1.5587f + 0.06939f * t - 0.00027816f * t * t + 0.00000068455f * t * t * t
    );
    const float sqrtDistVapor = std::sqrt(std::max(0.0f, distanceM) * std::max(0.0f, vaporPressure));
    constexpr float a1 = 0.0066f;
    constexpr float b1 = -0.002276f;
    constexpr float a2 = 0.0126f;
    constexpr float b2 = -0.00667f;
    constexpr float x = 1.9f;
    const float tau = x * std::exp(-sqrtDistVapor * (a1 + b1 * std::sqrt(vaporPressure)))
                    + (1.0f - x) * std::exp(-sqrtDistVapor * (a2 + b2 * std::sqrt(vaporPressure)));
    return std::clamp(tau, 0.15f, 1.0f);
}

float RadiometryEngine::aduToBlackbodyTempC(float nucAdu, const FrameTelemetry& tel) const {
    const float tFpa = tel.fpaTempC;
    const float tShut = tel.shutTempC;
    const CalibCoefficients& cal = tel.activeCalib;

    const float a = std::abs(cal.a) > 1e-9f ? cal.a : 0.214807f;
    const float b = cal.b;
    const float kTot = cal.ka * tFpa * tFpa + cal.kb * tFpa + cal.kc;
    const float fix = (tel.gainMode == GainMode::HighSensitivity120) ? 170.0f : 0.0f;
    const float shutRef = static_cast<float>(tel.shutAvg) - fix;

    const float num = a * tShut * tShut + b * tShut + (nucAdu - shutRef) * kTot;
    const float rad = (b * b) / (4.0f * a * a) + num / a;
    if (rad < 0.0f) return -273.0f;
    return std::sqrt(rad) - b / (2.0f * a);
}

float RadiometryEngine::applyEnvironmentCorrection(
    float tBlackbodyC,
    float emissivity,
    float reflectedTempC,
    float airTempC,
    float transmittance,
    float corrC
) {
    const float eps = std::clamp(emissivity, 0.05f, 1.0f);
    const float tau = std::clamp(transmittance, 0.15f, 1.0f);
    const float bb4 = pow4(std::max(1.0f, tBlackbodyC + kKelvinOffset));
    const float air4 = pow4(std::max(1.0f, airTempC + kKelvinOffset));
    const float refl4 = pow4(std::max(1.0f, reflectedTempC + kKelvinOffset));

    const float obj4 = (bb4 - (1.0f - tau) * air4 - tau * (1.0f - eps) * refl4) / (tau * eps);
    if (obj4 <= 0.0f) return -273.0f;
    return std::pow(obj4, 0.25f) - kKelvinOffset + corrC;
}

bool RadiometryEngine::processFrame(
    const RawFrame& frame,
    const EnvironmentParams& env,
    const std::vector<RoiDefinition>& rois,
    RadiometrySnapshot& outSnapshot,
    bool allowShutterAutoTrigger
) {
    if (!frame.telemetry.valid) {
        return false;
    }

    // Blanked frame sequence right after gain switch (e.g. 0x8021)
    if (frame.telemetry.sceneMeanRaw == 0) {
        bool allZero = true;
        for (int i = 0; i < 64; ++i) {
            if (frame.pixels[i * 700] != 0) {
                allZero = false;
                break;
            }
        }
        if (allZero) {
            hasTemporal_ = false;
            return false;
        }
    }

    if (frame.telemetry.gainMode != lastGainMode_) {
        lastGainMode_ = frame.telemetry.gainMode;
        if (allowShutterAutoTrigger) {
            // Reset temporal filter when gain changes
            hasTemporal_ = false;
        }
    }

    // Shutter state machine matching empirical R-T256 paddle curve (skip frames 0..17, avg 18..21)
    if (shutterState_ == ShutterState::SkipBlanking) {
        if (shutterFrameCounter_ >= 17) {
            shutterState_ = ShutterState::Accumulating;
        }
        ++shutterFrameCounter_;
        return false;
    } else if (shutterState_ == ShutterState::Accumulating) {
        for (int i = 0; i < kPixelCount; ++i) {
            bAccum_[i] += frame.pixels[i];
        }
        ++shutterFrameCounter_;
        if (shutterFrameCounter_ >= 22) {
            for (int i = 0; i < kPixelCount; ++i) {
                bTable_[i] = static_cast<uint16_t>(bAccum_[i] >> 2);
            }
            hasB_ = true;
            lastShutterFpaC_ = frame.telemetry.fpaTempC;
            lastFpaDriftC_ = 0.0f;
            smartShutterRecommended_ = false;
            shutterState_ = ShutterState::Idle;
        }
        return false;
    }

    // Initialize B table lazily on first valid frame if shutter hasn't run yet
    if (!hasB_) {
        bTable_ = frame.pixels;
        hasB_ = true;
        lastShutterFpaC_ = frame.telemetry.fpaTempC;
    }

    lastFpaDriftC_ = (lastShutterFpaC_ > -200.0f)
        ? std::abs(frame.telemetry.fpaTempC - lastShutterFpaC_)
        : 0.0f;
    smartShutterRecommended_ = (lastFpaDriftC_ >= 0.35f);

    const float pedestal = static_cast<float>(frame.telemetry.shutAvg);

    // Stage 1: Clean linear two-point NUC in float (avoiding integer rounding loss)
    for (int i = 0; i < kPixelCount; ++i) {
        if (badMask_[i]) {
            nucBuf_[i] = pedestal;
        } else {
            const float diff = static_cast<float>(frame.pixels[i]) - static_cast<float>(bTable_[i]);
            const float gain = static_cast<float>(kTable_[i]) * (1.0f / 16384.0f);
            nucBuf_[i] = std::clamp(pedestal + diff * gain, 0.0f, 16383.0f);
        }
    }

    // Stage 2: 8-neighbor dead-pixel healing
    if (badPixelHeal_) {
        for (int y = 0; y < kHeight; ++y) {
            for (int x = 0; x < kWidth; ++x) {
                const int idx = y * kWidth + x;
                if (!badMask_[idx]) continue;
                float sum = 0.0f;
                int count = 0;
                for (int dy = -1; dy <= 1; ++dy) {
                    const int ny = y + dy;
                    if (ny < 0 || ny >= kHeight) continue;
                    for (int dx = -1; dx <= 1; ++dx) {
                        const int nx = x + dx;
                        if (nx < 0 || nx >= kWidth || (dx == 0 && dy == 0)) continue;
                        const int nidx = ny * kWidth + nx;
                        if (!badMask_[nidx]) {
                            sum += nucBuf_[nidx];
                            ++count;
                        }
                    }
                }
                if (count > 0) nucBuf_[idx] = sum / static_cast<float>(count);
            }
        }
    }

    // Stage 3: High-pass column FPN destriping (preserves genuine horizontal thermal gradients)
    if (destripeEnabled_) {
        std::array<float, kWidth> steps{};
        std::array<float, kWidth> cumBias{};
        for (int x = 1; x < kWidth; ++x) {
            float sum = 0.0f;
            int cnt = 0;
            for (int y = 0; y < kHeight; ++y) {
                const float d = nucBuf_[y * kWidth + x] - nucBuf_[y * kWidth + x - 1];
                if (std::abs(d) <= 32.0f) {
                    sum += d;
                    ++cnt;
                }
            }
            steps[x] = (cnt > 16) ? (sum / static_cast<float>(cnt)) : 0.0f;
            cumBias[x] = cumBias[x - 1] + steps[x];
        }
        std::array<float, kWidth> hpBias{};
        for (int x = 0; x < kWidth; ++x) {
            const int lo = std::max(0, x - 8);
            const int hi = std::min(kWidth - 1, x + 8);
            float mean = 0.0f;
            for (int k = lo; k <= hi; ++k) mean += cumBias[k];
            mean /= static_cast<float>(hi - lo + 1);
            hpBias[x] = std::clamp(cumBias[x] - mean, -40.0f, 40.0f);
        }
        for (int y = 0; y < kHeight; ++y) {
            for (int x = 0; x < kWidth; ++x) {
                nucBuf_[y * kWidth + x] -= hpBias[x];
            }
        }
    }

    // Stage 4: Motion-adaptive temporal IIR denoising on pristine linear counts
    if (!hasTemporal_ || temporalAlpha_ >= 0.99f) {
        temporalBuf_ = nucBuf_;
        hasTemporal_ = true;
    } else {
        const float baseAlpha = temporalAlpha_;
        for (int i = 0; i < kPixelCount; ++i) {
            const float diff = std::abs(nucBuf_[i] - temporalBuf_[i]);
            // Relax smoothing quickly on genuine thermal motion (>10 ADU ~ 0.33 C)
            const float motionBoost = std::clamp((diff - 6.0f) / 24.0f, 0.0f, 1.0f);
            const float a = baseAlpha + (1.0f - baseAlpha) * motionBoost;
            temporalBuf_[i] = temporalBuf_[i] + a * (nucBuf_[i] - temporalBuf_[i]);
        }
        nucBuf_ = temporalBuf_;
    }

    evaluateFromNuc(nucBuf_.data(), frame.telemetry, env, rois, outSnapshot);
    return true;
}

void RadiometryEngine::evaluateFromNuc(
    const float* nuc256x192,
    const FrameTelemetry& telemetry,
    const EnvironmentParams& env,
    const std::vector<RoiDefinition>& rois,
    RadiometrySnapshot& outSnapshot
) {
    const float tau = env.useAtmosphericTransmittance
        ? computeTransmittance(env.distanceM, env.airTempC, env.humidity)
        : 1.0f;

    float minT = 1e9f;
    float maxT = -1e9f;
    double sumT = 0.0;
    int minIdx = 0;
    int maxIdx = 0;

    for (int i = 0; i < kPixelCount; ++i) {
        const float tBb = aduToBlackbodyTempC(nuc256x192[i], telemetry);
        const float tObj = applyEnvironmentCorrection(
            tBb, env.emissivity, env.reflectedTempC, env.airTempC, tau, env.tempOffsetC
        );
        tempBuf_[i] = tObj;
        sumT += tObj;
        if (tObj < minT) { minT = tObj; minIdx = i; }
        if (tObj > maxT) { maxT = tObj; maxIdx = i; }
    }

    outSnapshot.minTempC = minT;
    outSnapshot.maxTempC = maxT;
    outSnapshot.avgTempC = static_cast<float>(sumT / static_cast<double>(kPixelCount));
    outSnapshot.centerTempC = tempBuf_[(kHeight / 2) * kWidth + (kWidth / 2)];
    outSnapshot.minX = static_cast<float>(minIdx % kWidth) / static_cast<float>(kWidth - 1);
    outSnapshot.minY = static_cast<float>(minIdx / kWidth) / static_cast<float>(kHeight - 1);
    outSnapshot.maxX = static_cast<float>(maxIdx % kWidth) / static_cast<float>(kWidth - 1);
    outSnapshot.maxY = static_cast<float>(maxIdx / kWidth) / static_cast<float>(kHeight - 1);

    // 128-bin temperature histogram
    const float hMin = minT;
    const float hMax = (maxT > minT + 0.1f) ? maxT : (minT + 0.1f);
    outSnapshot.histMinC = hMin;
    outSnapshot.histMaxC = hMax;
    outSnapshot.histogram.fill(0.0f);
    const float invSpan = 127.0f / (hMax - hMin);
    float peakCount = 1.0f;
    for (int i = 0; i < kPixelCount; ++i) {
        const int bin = std::clamp(static_cast<int>((tempBuf_[i] - hMin) * invSpan), 0, 127);
        outSnapshot.histogram[bin] += 1.0f;
        if (outSnapshot.histogram[bin] > peakCount) peakCount = outSnapshot.histogram[bin];
    }
    for (float& binVal : outSnapshot.histogram) {
        binVal /= peakCount;
    }

    // Per-ROI evaluation strictly from native 256x192 NUC data (with optional per-ROI emissivity!)
    outSnapshot.roiResults.clear();
    outSnapshot.roiResults.reserve(rois.size());

    auto sampleTempAt = [&](int px, int py, float roiEmissivity) -> float {
        const int cx = std::clamp(px, 0, kWidth - 1);
        const int cy = std::clamp(py, 0, kHeight - 1);
        const int idx = cy * kWidth + cx;
        if (roiEmissivity <= 0.0f || std::abs(roiEmissivity - env.emissivity) < 1e-4f) {
            return tempBuf_[idx];
        }
        const float tBb = aduToBlackbodyTempC(nuc256x192[idx], telemetry);
        return applyEnvironmentCorrection(
            tBb, roiEmissivity, env.reflectedTempC, env.airTempC, tau, env.tempOffsetC
        );
    };

    for (const auto& roi : rois) {
        RoiMeasurement m;
        m.id = roi.id;
        m.type = roi.type;

        if (roi.type == RoiType::Spot) {
            const int px = static_cast<int>(std::round(std::clamp(roi.x1, 0.0f, 1.0f) * (kWidth - 1)));
            const int py = static_cast<int>(std::round(std::clamp(roi.y1, 0.0f, 1.0f) * (kHeight - 1)));
            const float val = sampleTempAt(px, py, roi.emissivityOverride);
            m.minTempC = val;
            m.maxTempC = val;
            m.avgTempC = val;
            m.minX = roi.x1; m.minY = roi.y1;
            m.maxX = roi.x1; m.maxY = roi.y1;
        } else if (roi.type == RoiType::Line) {
            constexpr int kSamples = 48;
            m.lineProfile.reserve(kSamples);
            double sum = 0.0, sumSq = 0.0;
            m.minTempC = 1e9f; m.maxTempC = -1e9f;
            for (int s = 0; s < kSamples; ++s) {
                const float t = static_cast<float>(s) / static_cast<float>(kSamples - 1);
                const float fx = roi.x1 + (roi.x2 - roi.x1) * t;
                const float fy = roi.y1 + (roi.y2 - roi.y1) * t;
                const int px = static_cast<int>(std::round(std::clamp(fx, 0.0f, 1.0f) * (kWidth - 1)));
                const int py = static_cast<int>(std::round(std::clamp(fy, 0.0f, 1.0f) * (kHeight - 1)));
                const float val = sampleTempAt(px, py, roi.emissivityOverride);
                m.lineProfile.push_back(val);
                sum += val;
                sumSq += static_cast<double>(val) * val;
                if (val < m.minTempC) { m.minTempC = val; m.minX = fx; m.minY = fy; }
                if (val > m.maxTempC) { m.maxTempC = val; m.maxX = fx; m.maxY = fy; }
            }
            m.avgTempC = static_cast<float>(sum / kSamples);
            const double var = std::max(0.0, sumSq / kSamples - static_cast<double>(m.avgTempC) * m.avgTempC);
            m.stdDevC = static_cast<float>(std::sqrt(var));
        } else {
            const int xA = std::clamp(static_cast<int>(std::round(std::min(roi.x1, roi.x2) * (kWidth - 1))), 0, kWidth - 1);
            const int xB = std::clamp(static_cast<int>(std::round(std::max(roi.x1, roi.x2) * (kWidth - 1))), 0, kWidth - 1);
            const int yA = std::clamp(static_cast<int>(std::round(std::min(roi.y1, roi.y2) * (kHeight - 1))), 0, kHeight - 1);
            const int yB = std::clamp(static_cast<int>(std::round(std::max(roi.y1, roi.y2) * (kHeight - 1))), 0, kHeight - 1);
            const float cx = 0.5f * (roi.x1 + roi.x2) * (kWidth - 1);
            const float cy = 0.5f * (roi.y1 + roi.y2) * (kHeight - 1);
            const float rx = std::max(1.0f, 0.5f * std::abs(roi.x2 - roi.x1) * (kWidth - 1));
            const float ry = std::max(1.0f, 0.5f * std::abs(roi.y2 - roi.y1) * (kHeight - 1));

            double sum = 0.0, sumSq = 0.0;
            int cnt = 0;
            m.minTempC = 1e9f; m.maxTempC = -1e9f;
            for (int y = yA; y <= yB; ++y) {
                for (int x = xA; x <= xB; ++x) {
                    if (roi.type == RoiType::Circle) {
                        const float nx = (x - cx) / rx;
                        const float ny = (y - cy) / ry;
                        if (nx * nx + ny * ny > 1.0f) continue;
                    }
                    const float val = sampleTempAt(x, y, roi.emissivityOverride);
                    sum += val;
                    sumSq += static_cast<double>(val) * val;
                    ++cnt;
                    if (val < m.minTempC) {
                        m.minTempC = val;
                        m.minX = static_cast<float>(x) / (kWidth - 1);
                        m.minY = static_cast<float>(y) / (kHeight - 1);
                    }
                    if (val > m.maxTempC) {
                        m.maxTempC = val;
                        m.maxX = static_cast<float>(x) / (kWidth - 1);
                        m.maxY = static_cast<float>(y) / (kHeight - 1);
                    }
                }
            }
            if (cnt > 0) {
                m.avgTempC = static_cast<float>(sum / cnt);
                const double var = std::max(0.0, sumSq / cnt - static_cast<double>(m.avgTempC) * m.avgTempC);
                m.stdDevC = static_cast<float>(std::sqrt(var));
            }
        }

        outSnapshot.roiResults.push_back(std::move(m));
    }
}

} // namespace thermalcore
