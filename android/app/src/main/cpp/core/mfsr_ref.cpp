#include "mfsr_ref.h"
#include <algorithm>
#include <cmath>
#include <cstring>

namespace thermalcore {

namespace {

inline void lerpStop(const float (*stops)[4], int count, float t, uint8_t& r, uint8_t& g, uint8_t& b) {
    t = std::clamp(t, 0.0f, 1.0f);
    for (int i = 0; i < count - 1; ++i) {
        if (t <= stops[i + 1][0] || i == count - 2) {
            const float span = std::max(1e-5f, stops[i + 1][0] - stops[i][0]);
            const float u = std::clamp((t - stops[i][0]) / span, 0.0f, 1.0f);
            r = static_cast<uint8_t>(std::clamp((stops[i][1] + (stops[i + 1][1] - stops[i][1]) * u) * 255.0f, 0.0f, 255.0f));
            g = static_cast<uint8_t>(std::clamp((stops[i][2] + (stops[i + 1][2] - stops[i][2]) * u) * 255.0f, 0.0f, 255.0f));
            b = static_cast<uint8_t>(std::clamp((stops[i][3] + (stops[i + 1][3] - stops[i][3]) * u) * 255.0f, 0.0f, 255.0f));
            return;
        }
    }
}

inline float bilinearSample(const float* img, int w, int h, float fx, float fy) {
    fx = std::clamp(fx, 0.0f, static_cast<float>(w - 1));
    fy = std::clamp(fy, 0.0f, static_cast<float>(h - 1));
    const int x0 = static_cast<int>(fx);
    const int y0 = static_cast<int>(fy);
    const int x1 = std::min(w - 1, x0 + 1);
    const int y1 = std::min(h - 1, y0 + 1);
    const float tx = fx - x0;
    const float ty = fy - y0;
    const float v00 = img[y0 * w + x0];
    const float v10 = img[y0 * w + x1];
    const float v01 = img[y1 * w + x0];
    const float v11 = img[y1 * w + x1];
    return (v00 * (1.0f - tx) + v10 * tx) * (1.0f - ty) +
           (v01 * (1.0f - tx) + v11 * tx) * ty;
}

} // namespace

void samplePaletteRgb(PaletteId palette, float t, uint8_t& r, uint8_t& g, uint8_t& b) {
    t = std::clamp(t, 0.0f, 1.0f);
    switch (palette) {
        case PaletteId::WhiteHot: {
            const uint8_t v = static_cast<uint8_t>(t * 255.0f);
            r = g = b = v;
            break;
        }
        case PaletteId::BlackHot: {
            const uint8_t v = static_cast<uint8_t>((1.0f - t) * 255.0f);
            r = g = b = v;
            break;
        }
        case PaletteId::Ironbow: {
            static constexpr float stops[][4] = {
                {0.00f, 0.02f, 0.01f, 0.08f},
                {0.20f, 0.28f, 0.04f, 0.44f},
                {0.45f, 0.68f, 0.12f, 0.42f},
                {0.70f, 0.96f, 0.48f, 0.06f},
                {0.90f, 0.99f, 0.88f, 0.35f},
                {1.00f, 1.00f, 1.00f, 0.98f}
            };
            lerpStop(stops, 6, t, r, g, b);
            break;
        }
        case PaletteId::Inferno: {
            static constexpr float stops[][4] = {
                {0.00f, 0.00f, 0.00f, 0.02f},
                {0.25f, 0.34f, 0.06f, 0.43f},
                {0.50f, 0.73f, 0.22f, 0.33f},
                {0.75f, 0.98f, 0.56f, 0.04f},
                {1.00f, 0.99f, 1.00f, 0.64f}
            };
            lerpStop(stops, 5, t, r, g, b);
            break;
        }
        case PaletteId::Magma: {
            static constexpr float stops[][4] = {
                {0.00f, 0.00f, 0.00f, 0.02f},
                {0.25f, 0.25f, 0.06f, 0.45f},
                {0.50f, 0.71f, 0.21f, 0.48f},
                {0.75f, 0.99f, 0.56f, 0.39f},
                {1.00f, 0.99f, 0.99f, 0.75f}
            };
            lerpStop(stops, 5, t, r, g, b);
            break;
        }
        case PaletteId::Plasma: {
            static constexpr float stops[][4] = {
                {0.00f, 0.05f, 0.03f, 0.53f},
                {0.25f, 0.49f, 0.01f, 0.66f},
                {0.50f, 0.80f, 0.28f, 0.47f},
                {0.75f, 0.97f, 0.58f, 0.25f},
                {1.00f, 0.94f, 0.98f, 0.13f}
            };
            lerpStop(stops, 5, t, r, g, b);
            break;
        }
        case PaletteId::RainbowHi: {
            static constexpr float stops[][4] = {
                {0.00f, 0.04f, 0.04f, 0.20f},
                {0.20f, 0.05f, 0.35f, 0.92f},
                {0.42f, 0.06f, 0.82f, 0.72f},
                {0.62f, 0.35f, 0.92f, 0.15f},
                {0.82f, 0.98f, 0.50f, 0.06f},
                {1.00f, 1.00f, 0.98f, 0.94f}
            };
            lerpStop(stops, 6, t, r, g, b);
            break;
        }
        case PaletteId::Lava: {
            static constexpr float stops[][4] = {
                {0.00f, 0.02f, 0.02f, 0.05f},
                {0.35f, 0.35f, 0.05f, 0.12f},
                {0.65f, 0.85f, 0.18f, 0.05f},
                {0.88f, 1.00f, 0.68f, 0.10f},
                {1.00f, 1.00f, 0.99f, 0.92f}
            };
            lerpStop(stops, 5, t, r, g, b);
            break;
        }
        case PaletteId::Arctic: {
            static constexpr float stops[][4] = {
                {0.00f, 0.02f, 0.05f, 0.18f},
                {0.30f, 0.06f, 0.38f, 0.72f},
                {0.58f, 0.42f, 0.78f, 0.94f},
                {0.80f, 0.97f, 0.64f, 0.32f},
                {1.00f, 1.00f, 0.97f, 0.90f}
            };
            lerpStop(stops, 5, t, r, g, b);
            break;
        }
        case PaletteId::Medical: {
            static constexpr float stops[][4] = {
                {0.00f, 0.04f, 0.06f, 0.14f},
                {0.25f, 0.12f, 0.56f, 0.48f},
                {0.50f, 0.84f, 0.90f, 0.32f},
                {0.75f, 0.96f, 0.42f, 0.16f},
                {1.00f, 0.98f, 0.18f, 0.42f}
            };
            lerpStop(stops, 5, t, r, g, b);
            break;
        }
        case PaletteId::Copper: {
            static constexpr float stops[][4] = {
                {0.00f, 0.04f, 0.02f, 0.02f},
                {0.40f, 0.48f, 0.22f, 0.12f},
                {0.75f, 0.88f, 0.55f, 0.32f},
                {1.00f, 1.00f, 0.88f, 0.66f}
            };
            lerpStop(stops, 4, t, r, g, b);
            break;
        }
        case PaletteId::RedHot: {
            static constexpr float stops[][4] = {
                {0.00f, 0.03f, 0.03f, 0.04f},
                {0.68f, 0.52f, 0.52f, 0.54f},
                {0.82f, 0.95f, 0.25f, 0.14f},
                {1.00f, 1.00f, 0.90f, 0.35f}
            };
            lerpStop(stops, 4, t, r, g, b);
            break;
        }
    }
}

RollingMfsrRef::RollingMfsrRef() {
    reset();
}

void RollingMfsrRef::reset() {
    hasRef_ = false;
    hasAccum_ = false;
    accumVal_.fill(0.0f);
    accumWeight_.fill(0.0f);
}

AlignmentShift RollingMfsrRef::estimateShift(const float* temp256x192) {
    AlignmentShift out;
    if (!hasRef_) {
        std::memcpy(refFrame_.data(), temp256x192, sizeof(float) * kPixelCount);
        double hxx = 0.0, hxy = 0.0, hyy = 0.0;
        refGx_.fill(0.0f);
        refGy_.fill(0.0f);
        for (int y = 4; y < kHeight - 4; ++y) {
            for (int x = 4; x < kWidth - 4; ++x) {
                const int idx = y * kWidth + x;
                const float gx = 0.5f * (refFrame_[idx + 1] - refFrame_[idx - 1]);
                const float gy = 0.5f * (refFrame_[idx + kWidth] - refFrame_[idx - kWidth]);
                refGx_[idx] = gx;
                refGy_[idx] = gy;
                if (gx * gx + gy * gy >= 0.015f) {
                    hxx += gx * gx;
                    hxy += gx * gy;
                    hyy += gy * gy;
                }
            }
        }
        const double det = hxx * hyy - hxy * hxy;
        if (det > 1e-4) {
            invHxx_ = static_cast<float>(hyy / det);
            invHxy_ = static_cast<float>(-hxy / det);
            invHyy_ = static_cast<float>(hxx / det);
            out.confidence = 1.0f;
        }
        hasRef_ = true;
        return out;
    }

    if (invHxx_ == 0.0f && invHyy_ == 0.0f) {
        return out;
    }

    float dx = 0.0f, dy = 0.0f;
    for (int iter = 0; iter < 6; ++iter) {
        double bx = 0.0, by = 0.0;
        for (int y = 4; y < kHeight - 4; y += 2) {
            for (int x = 4; x < kWidth - 4; x += 2) {
                const int idx = y * kWidth + x;
                const float gx = refGx_[idx];
                const float gy = refGy_[idx];
                if (gx * gx + gy * gy < 0.015f) continue;
                const float wVal = bilinearSample(temp256x192, kWidth, kHeight, x + dx, y + dy);
                const float err = wVal - refFrame_[idx];
                // Huber clipping on large outliers (fast object movement / noise spikes)
                const float huber = (std::abs(err) > 0.6f) ? (0.6f / std::abs(err)) : 1.0f;
                bx += huber * err * gx;
                by += huber * err * gy;
            }
        }
        // Account for 2x2 sub-sampling stride factor (~4x)
        const float stepX = 4.0f * (invHxx_ * static_cast<float>(bx) + invHxy_ * static_cast<float>(by));
        const float stepY = 4.0f * (invHxy_ * static_cast<float>(bx) + invHyy_ * static_cast<float>(by));
        dx = std::clamp(dx - stepX, -2.5f, 2.5f);
        dy = std::clamp(dy - stepY, -2.5f, 2.5f);
        if (stepX * stepX + stepY * stepY < 1e-5f) break;
    }

    out.dx = dx;
    out.dy = dy;
    out.confidence = (std::abs(dx) < 2.4f && std::abs(dy) < 2.4f) ? 1.0f : 0.25f;

    // Refresh reference periodically when motion exceeds 1.25 native pixels
    if (dx * dx + dy * dy > 1.56f) {
        hasRef_ = false;
    }
    return out;
}

void RollingMfsrRef::splatAndRenderRgba(
    const float* temp256x192,
    const float* npuSr512x384,
    const uint8_t* visibleLuma640x480,
    int visWidth,
    int visHeight,
    const RenderSettings& cfg,
    const RadiometrySnapshot& snap,
    uint32_t* outRgba512x384
) {
    if (!outRgba512x384 || !temp256x192) return;

    std::vector<float> baseHr(kHrPixelCount, 0.0f);
    if (cfg.mfsrEnabled) {
        const AlignmentShift shift = estimateShift(temp256x192);
        if (!hasAccum_) {
            for (int hy = 0; hy < kHrHeight; ++hy) {
                for (int hx = 0; hx < kHrWidth; ++hx) {
                    const float v = bilinearSample(temp256x192, kWidth, kHeight, hx * 0.5f, hy * 0.5f);
                    accumVal_[hy * kHrWidth + hx] = v;
                    accumWeight_[hy * kHrWidth + hx] = 1.0f;
                }
            }
            hasAccum_ = true;
        } else {
            // Decay accumulator and splat normalized current frame at shifted sub-pixel grid
            for (int i = 0; i < kHrPixelCount; ++i) {
                accumWeight_[i] *= 0.72f;
                accumVal_[i] *= 0.72f;
            }
            for (int sy = 0; sy < kHeight; ++sy) {
                const float hyCenter = 2.0f * (static_cast<float>(sy) - shift.dy);
                const int hyMin = std::max(0, static_cast<int>(std::floor(hyCenter - 1.2f)));
                const int hyMax = std::min(kHrHeight - 1, static_cast<int>(std::ceil(hyCenter + 1.2f)));
                for (int sx = 0; sx < kWidth; ++sx) {
                    const float val = temp256x192[sy * kWidth + sx];
                    const float hxCenter = 2.0f * (static_cast<float>(sx) - shift.dx);
                    const int hxMin = std::max(0, static_cast<int>(std::floor(hxCenter - 1.2f)));
                    const int hxMax = std::min(kHrWidth - 1, static_cast<int>(std::ceil(hxCenter + 1.2f)));
                    for (int hy = hyMin; hy <= hyMax; ++hy) {
                        const float dy = hy - hyCenter;
                        for (int hx = hxMin; hx <= hxMax; ++hx) {
                            const float dx = hx - hxCenter;
                            const float w = std::exp(-2.8f * (dx * dx + dy * dy)) * 0.28f;
                            const int idx = hy * kHrWidth + hx;
                            accumVal_[idx] += w * val;
                            accumWeight_[idx] += w;
                        }
                    }
                }
            }
        }
        for (int i = 0; i < kHrPixelCount; ++i) {
            baseHr[i] = (accumWeight_[i] > 1e-4f) ? (accumVal_[i] / accumWeight_[i]) : 25.0f;
        }
    } else {
        for (int hy = 0; hy < kHrHeight; ++hy) {
            for (int hx = 0; hx < kHrWidth; ++hx) {
                baseHr[hy * kHrWidth + hx] = bilinearSample(temp256x192, kWidth, kHeight, hx * 0.5f, hy * 0.5f);
            }
        }
    }

    const float sMin = cfg.autoSpan ? snap.minTempC : cfg.manualMinC;
    const float sMax = cfg.autoSpan
        ? std::max(snap.minTempC + 0.25f, snap.maxTempC)
        : std::max(cfg.manualMinC + 0.25f, cfg.manualMaxC);
    const float invSpan = 1.0f / (sMax - sMin);

    for (int y = 0; y < kHrHeight; ++y) {
        for (int x = 0; x < kHrWidth; ++x) {
            const int idx = y * kHrWidth + x;
            const float tempVal = baseHr[idx];
            float norm = (tempVal - sMin) * invSpan;

            // Optional NPU 2x SR refinement blend
            if (npuSr512x384 && cfg.srAiBlend > 0.01f) {
                norm = norm * (1.0f - cfg.srAiBlend) + npuSr512x384[idx] * cfg.srAiBlend;
            }

            // Noise-cored 3x3 DDE sharpening
            if (cfg.ddeStrength > 0.01f && x > 0 && x < kHrWidth - 1 && y > 0 && y < kHrHeight - 1) {
                const float blur = 0.25f * (
                    baseHr[idx - 1] + baseHr[idx + 1] + baseHr[idx - kHrWidth] + baseHr[idx + kHrWidth]
                );
                const float detail = (tempVal - blur) * invSpan;
                const float coring = (detail * detail) / (detail * detail + 0.0006f);
                norm += cfg.ddeStrength * 1.4f * detail * coring;
            }

            uint8_t r = 0, g = 0, b = 0;
            bool isothermHit = false;
            if (cfg.isothermMode != IsothermMode::Off) {
                if (cfg.isothermMode == IsothermMode::Above && tempVal >= cfg.isothermHighC) {
                    r = 255; g = 55; b = 45; isothermHit = true;
                } else if (cfg.isothermMode == IsothermMode::Below && tempVal <= cfg.isothermLowC) {
                    r = 60; g = 185; b = 255; isothermHit = true;
                } else if (cfg.isothermMode == IsothermMode::Interval &&
                           tempVal >= cfg.isothermLowC && tempVal <= cfg.isothermHighC) {
                    r = 65; g = 245; b = 155; isothermHit = true;
                } else if (cfg.isothermMode == IsothermMode::DualBand) {
                    if (tempVal >= cfg.isothermHighC) { r = 255; g = 60; b = 45; isothermHit = true; }
                    else if (tempVal <= cfg.isothermLowC) { r = 60; g = 185; b = 255; isothermHit = true; }
                }
            }
            if (!isothermHit) {
                samplePaletteRgb(cfg.palette, norm, r, g, b);
            }

            // Optional rear-camera MSX visible edge fusion / PiP
            if (visibleLuma640x480 && visWidth > 4 && visHeight > 4 && cfg.msxMode != MsxMode::Off) {
                const float u = (static_cast<float>(x) / kHrWidth - 0.5f) / std::max(0.5f, cfg.msxZoom) + 0.5f + cfg.parallaxX;
                const float v = (static_cast<float>(y) / kHrHeight - 0.5f) / std::max(0.5f, cfg.msxZoom) + 0.5f + cfg.parallaxY;
                if (u >= 0.0f && u <= 1.0f && v >= 0.0f && v <= 1.0f) {
                    const int vx = std::clamp(static_cast<int>(u * (visWidth - 1)), 1, visWidth - 2);
                    const int vy = std::clamp(static_cast<int>(v * (visHeight - 1)), 1, visHeight - 2);
                    const int vIdx = vy * visWidth + vx;
                    if (cfg.msxMode == MsxMode::Edges) {
                        const float gx = static_cast<float>(visibleLuma640x480[vIdx + 1]) - visibleLuma640x480[vIdx - 1];
                        const float gy = static_cast<float>(visibleLuma640x480[vIdx + visWidth]) - visibleLuma640x480[vIdx - visWidth];
                        const float edge = std::clamp((std::sqrt(gx * gx + gy * gy) - 18.0f) / 140.0f, 0.0f, 1.0f);
                        const float k = edge * cfg.msxStrength * 255.0f;
                        const int lum = visibleLuma640x480[vIdx];
                        const float sign = (lum > 110) ? 1.0f : -0.6f;
                        r = static_cast<uint8_t>(std::clamp(r + sign * k, 0.0f, 255.0f));
                        g = static_cast<uint8_t>(std::clamp(g + sign * k, 0.0f, 255.0f));
                        b = static_cast<uint8_t>(std::clamp(b + sign * k, 0.0f, 255.0f));
                    } else if (cfg.msxMode == MsxMode::OverlayBlend) {
                        const float lum = static_cast<float>(visibleLuma640x480[vIdx]);
                        const float a = std::clamp(cfg.msxStrength * 0.65f, 0.0f, 0.8f);
                        r = static_cast<uint8_t>(r * (1.0f - a) + lum * a);
                        g = static_cast<uint8_t>(g * (1.0f - a) + lum * a);
                        b = static_cast<uint8_t>(b * (1.0f - a) + lum * a);
                    } else if (cfg.msxMode == MsxMode::PictureInPicture) {
                        if (x >= kHrWidth - 150 && x < kHrWidth - 16 && y >= 16 && y < 116) {
                            const int px = static_cast<int>(((x - (kHrWidth - 150)) / 134.0f) * (visWidth - 1));
                            const int py = static_cast<int>(((y - 16) / 100.0f) * (visHeight - 1));
                            const uint8_t vPix = visibleLuma640x480[py * visWidth + px];
                            r = g = b = vPix;
                        }
                    }
                }
            }

            // Little-endian ABGR for ANativeWindow_Buffer RGBA_8888
            outRgba512x384[idx] =
                (0xFFu << 24) |
                (static_cast<uint32_t>(b) << 16) |
                (static_cast<uint32_t>(g) << 8) |
                static_cast<uint32_t>(r);
        }
    }
}

DemoFrameGenerator::DemoFrameGenerator() {
    syntheticK_.fill(16384);
    // Inject 2 bad pixels just like real R-T256 hardware (14,105) & (10,171)
    syntheticK_[14 * kWidth + 105] = 0;
    syntheticK_[10 * kWidth + 171] = 0;
    syntheticB_.fill(6000);
}

void DemoFrameGenerator::setGainMode(GainMode mode) {
    gainMode_ = mode;
}

void DemoFrameGenerator::triggerShutter() {
    shutterFramesLeft_ = 22;
}

RawFrame DemoFrameGenerator::nextFrame(uint64_t hostTimestampNs) {
    ++tick_;
    RawFrame f;
    f.hostTimestampNs = hostTimestampNs;
    f.sequenceNumber = tick_;

    const float phase = static_cast<float>(tick_) * 0.045f;
    // Slight natural hand drift for genuine sub-pixel MFSR testing (~0.35 px amplitude)
    const float jx = 0.35f * std::sin(phase * 1.3f);
    const float jy = 0.28f * std::cos(phase * 0.9f);

    if (shutterFramesLeft_ > 0) {
        --shutterFramesLeft_;
        f.pixels = syntheticB_;
    } else {
        double sum = 0.0;
        for (int y = 0; y < kHeight; ++y) {
            for (int x = 0; x < kWidth; ++x) {
                const float fx = static_cast<float>(x) + jx;
                const float fy = static_cast<float>(y) + jy;

                // Simulated electronics PCB: warm SoC package, VRM inductors, diagonal copper trace, cold heatsink
                const float socDx = (fx - 118.0f) / 22.0f;
                const float socDy = (fy - 92.0f) / 20.0f;
                const float soc = 860.0f * std::exp(-(socDx * socDx + socDy * socDy));

                const float vrm1 = 520.0f * std::exp(-((fx - 66.0f) * (fx - 66.0f) + (fy - 68.0f) * (fy - 68.0f)) / 90.0f);
                const float vrm2 = 490.0f * std::exp(-((fx - 66.0f) * (fx - 66.0f) + (fy - 116.0f) * (fy - 116.0f)) / 90.0f);
                const float vrm3 = 440.0f * std::exp(-((fx - 178.0f) * (fx - 178.0f) + (fy - 70.0f) * (fy - 70.0f)) / 130.0f);

                // Cold anodized heatsink fins on right side
                float sink = 0.0f;
                if (fx >= 165.0f && fx <= 228.0f && fy >= 36.0f && fy <= 156.0f) {
                    const float finWave = 0.5f + 0.5f * std::sin((fy - 36.0f) * 0.65f);
                    sink = -130.0f - 45.0f * finWave;
                }

                // Crisp rectilinear copper PCB trace L-bend
                float trace = 0.0f;
                if ((std::abs(fy - 142.0f) < 3.0f && fx > 74.0f && fx < 160.0f) ||
                    (std::abs(fx - 158.0f) < 3.0f && fy > 96.0f && fy < 144.0f)) {
                    trace = 290.0f;
                }

                // Subtle deterministic sensor column offset + shot noise
                const uint32_t seed = static_cast<uint32_t>(tick_ * 73856093u ^ x * 19349663u ^ y * 83492791u);
                const float shotNoise = (static_cast<int>(seed & 0xF) - 7.5f) * 0.35f;
                const float base = (gainMode_ == GainMode::WideDynamic400) ? 2060.0f : 6015.0f;
                const float scale = (gainMode_ == GainMode::WideDynamic400) ? 0.35f : 1.0f;
                const float val = std::clamp(base + scale * (soc + vrm1 + vrm2 + vrm3 + sink + trace) + shotNoise, 0.0f, 16383.0f);
                const uint16_t u = static_cast<uint16_t>(val);
                f.pixels[y * kWidth + x] = u;
                sum += u;
            }
        }
        f.telemetry.sceneMeanRaw = static_cast<uint16_t>(sum / kPixelCount);
    }

    f.telemetry.cameraTickMs = static_cast<uint32_t>(tick_ * 40);
    f.telemetry.fpaRaw = 8309;
    f.telemetry.fpaTempC = 28.17f + 0.02f * std::sin(phase * 0.2f);
    f.telemetry.shutAvg = (gainMode_ == GainMode::WideDynamic400) ? 2000 : 6000;
    f.telemetry.shutRaw = 404;
    f.telemetry.shutTempC = 25.25f;
    f.telemetry.gainMode = gainMode_;
    if (gainMode_ == GainMode::WideDynamic400) {
        f.telemetry.activeCalib = {0.011245f, 5.89534f, 1.0e-4f, 0.0048f, 0.66655f, 0.0f};
    } else {
        f.telemetry.activeCalib = {0.214807f, 20.492048f, 1.0e-5f, 0.0077f, 0.7087f, 0.0f};
    }
    f.telemetry.firmwareVersion = "1.10.2025070715";
    f.telemetry.serialNumber = "DEMO-RT256-SIM";
    f.telemetry.modelName = "R-T256";
    f.telemetry.valid = true;
    return f;
}

} // namespace thermalcore
