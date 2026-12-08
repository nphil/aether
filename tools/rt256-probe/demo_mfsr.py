#!/usr/bin/env python3
"""Clean-room 16-frame Multi-Frame Sub-Pixel Super-Resolution (MFSR) + DDE prototype.

Operates on real Revasri R-T256 USB-C captures (256x192 14-bit raw thermal frames),
upsampling to 512x384 using inverse-compositional Lucas-Kanade sub-pixel alignment,
Huber outlier rejection, normalized sub-pixel Gaussian splatting, and edge-preserving
Digital Detail Enhancement (DDE). Zero external numeric deps required (stdlib + PIL).
"""

import math
import os
import statistics
import struct
from array import array
from PIL import Image, ImageDraw, ImageFont

W = 256
H = 192
H_TOT = 196
N_PIX = W * H  # 49152
PKT_LEN = 14348
HDR_LEN = 12
PAYLOAD_PER_PKT = PKT_LEN - HDR_LEN  # 14336
PKTS_PER_FRAME = 7
RAW_FRAME_LEN = PKTS_PER_FRAME * PKT_LEN  # 100436

CAP_DIR = "/data/home/ThermalCam/re/captures"
MK_PER_ADU = 88.1 / 2.637  # ~33.41 mK/ADU from Phase 1 empirical NETD measurement


def ironbow_lut():
    """Generate 256-entry RGB Ironbow palette."""
    stops = [
        (0.00, (0, 0, 16)),
        (0.16, (44, 0, 118)),
        (0.35, (140, 12, 165)),
        (0.55, (220, 60, 45)),
        (0.75, (250, 145, 10)),
        (0.90, (255, 225, 95)),
        (1.00, (255, 255, 255)),
    ]
    lut = []
    for i in range(256):
        t = i / 255.0
        for j in range(len(stops) - 1):
            t0, c0 = stops[j]
            t1, c1 = stops[j + 1]
            if t0 <= t <= t1:
                u = (t - t0) / (t1 - t0) if t1 > t0 else 0.0
                r = int(round(c0[0] + u * (c1[0] - c0[0])))
                g = int(round(c0[1] + u * (c1[1] - c0[1])))
                b = int(round(c0[2] + u * (c1[2] - c0[2])))
                lut.append((r, g, b))
                break
    return lut


def load_frame_range(bin_path, start_idx, end_idx_incl):
    """Unpack stripped 196x256 uint16 LE frames from raw packet stream."""
    raw = open(bin_path, "rb").read()
    total_frames = len(raw) // RAW_FRAME_LEN
    if end_idx_incl >= total_frames:
        raise ValueError(f"{bin_path} has {total_frames} frames, requested {end_idx_incl}")
    frames = []
    for f_idx in range(start_idx, end_idx_incl + 1):
        base = f_idx * RAW_FRAME_LEN
        chunks = []
        for p in range(PKTS_PER_FRAME):
            off = base + p * PKT_LEN + HDR_LEN
            chunks.append(raw[off : off + PAYLOAD_PER_PKT])
        payload = b"".join(chunks)
        words = struct.unpack(f"<{W * H_TOT}H", payload)
        img = words[:N_PIX]
        r192 = words[192 * W : 193 * W]
        r193 = words[193 * W : 194 * W]
        frames.append((f_idx, img, r192, r193))
    return frames


def build_b_table(shutter_path):
    """Compute reference closed-paddle B table from shutter_35.bin frames 18..21."""
    sh_frames = load_frame_range(shutter_path, 18, 21)
    b = [0.0] * N_PIX
    for _, img, _, _ in sh_frames:
        for i in range(N_PIX):
            b[i] += img[i]
    inv = 1.0 / len(sh_frames)
    for i in range(N_PIX):
        b[i] *= inv
    return b


def load_k_table(k_path):
    """Load 256x192 Q14 factory K gain table."""
    data = open(k_path, "rb").read()
    return struct.unpack(f"<{N_PIX}H", data)


def heal_bad_pixels(buf, bad_indices):
    """Replace dead pixels (K==0) with valid 8-neighbor average."""
    bad_set = set(bad_indices)
    for idx in bad_indices:
        y, x = divmod(idx, W)
        acc = 0.0
        cnt = 0
        for dy in (-1, 0, 1):
            ny = y + dy
            if 0 <= ny < H:
                for dx in (-1, 0, 1):
                    if dx == 0 and dy == 0:
                        continue
                    nx = x + dx
                    if 0 <= nx < W:
                        nidx = ny * W + nx
                        if nidx not in bad_set:
                            acc += buf[nidx]
                            cnt += 1
        if cnt > 0:
            buf[idx] = acc / cnt


def destripe_columns(buf):
    """High-pass column FPN destriping preserving genuine horizontal scene gradients."""
    # Step 1: Robust adjacent-column step estimation (|delta| <= 32 ADU)
    step = [0.0] * W
    for x in range(1, W):
        acc = 0.0
        cnt = 0
        for y in range(H):
            d = buf[y * W + x] - buf[y * W + (x - 1)]
            if -32.0 <= d <= 32.0:
                acc += d
                cnt += 1
        step[x] = (acc / cnt) if cnt > 16 else 0.0

    # Integrate drift across x
    drift = [0.0] * W
    for x in range(1, W):
        drift[x] = drift[x - 1] + step[x]

    # High-pass isolate column FPN by subtracting symmetric box smooth (radius=8 cols)
    hp = [0.0] * W
    for x in range(W):
        x0 = max(0, x - 8)
        x1 = min(W, x + 9)
        smooth = sum(drift[x0:x1]) / (x1 - x0)
        hp[x] = drift[x] - smooth
    mean_hp = sum(hp) / W
    for x in range(W):
        hp[x] -= mean_hp

    for y in range(H):
        row_off = y * W
        for x in range(W):
            v = buf[row_off + x] - hp[x]
            buf[row_off + x] = 0.0 if v < 0.0 else (16383.0 if v > 16383.0 else v)


def nuc_frame(raw_words, k_table, b_table, bad_indices):
    """Apply clean-room two-point K-B NUC (Range 120), dead-pixel heal, and column destriping."""
    out = [0.0] * N_PIX
    for i in range(N_PIX):
        r = raw_words[i]
        if r >= 0x3FFF:
            out[i] = 16383.0
        else:
            v = 6000.0 + ((r - b_table[i]) * k_table[i]) / 16384.0
            out[i] = 0.0 if v < 0.0 else (16383.0 if v > 16383.0 else v)
    heal_bad_pixels(out, bad_indices)
    destripe_columns(out)
    return out


def bilinear_sample_into(img, dx, dy, coords):
    """Sample img at (x + dx, y + dy) for precomputed active (x, y) coords."""
    samples = [0.0] * len(coords)
    for k, (x, y) in enumerate(coords):
        sx = x + dx
        sy = y + dy
        if sx < 0.0:
            sx = 0.0
        elif sx > W - 1.001:
            sx = W - 1.001
        if sy < 0.0:
            sy = 0.0
        elif sy > H - 1.001:
            sy = H - 1.001
        ix = int(sx)
        iy = int(sy)
        fx = sx - ix
        fy = sy - iy
        idx00 = iy * W + ix
        v00 = img[idx00]
        v10 = img[idx00 + 1]
        v01 = img[idx00 + W]
        v11 = img[idx00 + W + 1]
        samples[k] = (v00 * (1.0 - fx) + v10 * fx) * (1.0 - fy) + (v01 * (1.0 - fx) + v11 * fx) * fy
    return samples


def register_frames_lk(nuc_frames):
    """Inverse-compositional Lucas-Kanade translation alignment with Huber IRLS."""
    ref = nuc_frames[0]
    ref_mean = sum(ref) / N_PIX

    # Precompute spatial gradients and informative active pixels (interior [4..W-5, 4..H-5])
    coords = []
    r_vals = []
    gxs = []
    gys = []
    for y in range(4, H - 4):
        row = y * W
        for x in range(4, W - 4):
            idx = row + x
            gx = 0.5 * (ref[idx + 1] - ref[idx - 1])
            gy = 0.5 * (ref[idx + W] - ref[idx - W])
            if gx * gx + gy * gy >= 4.0:
                coords.append((x, y))
                r_vals.append(ref[idx])
                gxs.append(gx)
                gys.append(gy)

    n_act = len(coords)
    if n_act < 100:
        raise RuntimeError(f"Insufficient active gradient pixels ({n_act}) for LK registration")

    shifts = [(0.0, 0.0)]
    pre_rmses = [0.0]
    post_rmses = [0.0]
    huber_delta = 10.0

    for f_i in range(1, len(nuc_frames)):
        cur = nuc_frames[f_i]
        cur_mean = sum(cur) / N_PIX
        bias = cur_mean - ref_mean

        # Zero-shift baseline RMSE
        s0 = bilinear_sample_into(cur, 0.0, 0.0, coords)
        mse0 = sum((s0[j] - bias - r_vals[j]) ** 2 for j in range(n_act)) / n_act
        pre_rmses.append(math.sqrt(mse0))

        dx = 0.0
        dy = 0.0
        for _it in range(12):
            samp = bilinear_sample_into(cur, dx, dy, coords)
            h_xx = 0.0
            h_xy = 0.0
            h_yy = 0.0
            b_x = 0.0
            b_y = 0.0
            for j in range(n_act):
                err = (samp[j] - bias) - r_vals[j]
                ae = abs(err)
                w = 1.0 if ae <= huber_delta else (huber_delta / ae)
                gx = gxs[j]
                gy = gys[j]
                h_xx += w * gx * gx
                h_xy += w * gx * gy
                h_yy += w * gy * gy
                b_x += w * gx * err
                b_y += w * gy * err

            det = h_xx * h_yy - h_xy * h_xy
            if abs(det) < 1e-6:
                break
            ddx = -(h_yy * b_x - h_xy * b_y) / det
            ddy = -(h_xx * b_y - h_xy * b_x) / det
            dx += ddx
            dy += ddy
            if abs(ddx) < 1e-4 and abs(ddy) < 1e-4:
                break

        s_fin = bilinear_sample_into(cur, dx, dy, coords)
        mse_fin = sum((s_fin[j] - bias - r_vals[j]) ** 2 for j in range(n_act)) / n_act
        rmse_fin = math.sqrt(mse_fin)

        # Sanity fallback if alignment diverges or shifts unreasonably far
        if abs(dx) > 8.0 or abs(dy) > 8.0 or rmse_fin > pre_rmses[-1] * 1.005:
            dx, dy = 0.0, 0.0
            rmse_fin = pre_rmses[-1]

        shifts.append((dx, dy))
        post_rmses.append(rmse_fin)

    return shifts, pre_rmses, post_rmses, n_act


def upsample_2x_bilinear(img):
    """Standard 2x bilinear interpolation of single 256x192 frame -> 512x384."""
    w2, h2 = W * 2, H * 2
    out = [0.0] * (w2 * h2)
    for y2 in range(h2):
        # Grid-aligned 2x coordinate mapping matching (X = 2*x) MFSR grid
        sy = max(0.0, min(H - 1.0001, y2 * 0.5))
        iy = int(sy)
        fy = sy - iy
        row0 = iy * W
        row1 = row0 + W
        out_row = y2 * w2
        for x2 in range(w2):
            sx = min(W - 1.0001, x2 * 0.5)
            ix = int(sx)
            fx = sx - ix
            v00 = img[row0 + ix]
            v10 = img[row0 + ix + 1]
            v01 = img[row1 + ix]
            v11 = img[row1 + ix + 1]
            out[out_row + x2] = (v00 * (1.0 - fx) + v10 * fx) * (1.0 - fy) + (
                v01 * (1.0 - fx) + v11 * fx
            ) * fy
    return out


def splat_mfsr_2x(nuc_frames, shifts, sigma_hr=0.50):
    """Normalized sub-pixel Gaussian splatting onto 512x384 HR grid."""
    w2, h2 = W * 2, H * 2
    n2 = w2 * h2
    accum = array("d", [0.0]) * n2
    wsum = array("d", [0.0]) * n2
    inv_2s2 = 1.0 / (2.0 * sigma_hr * sigma_hr)

    # Align global frame mean slightly before fusion to avoid inter-frame FPA offset smear
    ref_mean = sum(nuc_frames[0]) / N_PIX

    for img, (dx, dy) in zip(nuc_frames, shifts):
        f_mean = sum(img) / N_PIX
        bias = f_mean - ref_mean

        # Pixel u, v in frame k maps to reference HR coordinate (2*(u - dx), 2*(v - dy))
        off_x = -2.0 * dx
        off_y = -2.0 * dy
        ix0 = math.floor(off_x)
        iy0 = math.floor(off_y)
        rx = off_x - ix0
        ry = off_y - iy0

        offs = (-1, 0, 1, 2)
        wy = [math.exp(-((dy_t - ry) ** 2) * inv_2s2) for dy_t in offs]
        wx = [math.exp(-((dx_t - rx) ** 2) * inv_2s2) for dx_t in offs]

        for v in range(H):
            src_row = v * W
            base_y = 2 * v + iy0
            y_targets = []
            for ky, oy in enumerate(offs):
                yt = base_y + oy
                if 0 <= yt < h2:
                    y_targets.append((yt * w2, wy[ky]))

            for u in range(W):
                val = img[src_row + u] - bias
                base_x = 2 * u + ix0
                for kx, ox in enumerate(offs):
                    xt = base_x + ox
                    if 0 <= xt < w2:
                        wkx = wx[kx]
                        for row2, wky in y_targets:
                            wt = wkx * wky
                            p = row2 + xt
                            accum[p] += val * wt
                            wsum[p] += wt

    out = [0.0] * n2
    for i in range(n2):
        out[i] = (accum[i] / wsum[i]) if wsum[i] > 1e-12 else 6000.0
    return out


def dde_bilateral_unsharp(img_hr, gain=2.5, coring_tau=2.5):
    """Apply 5x5 bilateral smoothing + noise-cored high-pass DDE boost on 512x384 image."""
    w2, h2 = W * 2, H * 2
    lo = min(img_hr)
    hi = max(img_hr)
    span = max(20.0, hi - lo)
    sigma_r = max(14.0, 0.085 * span)
    inv_2sr2 = 1.0 / (2.0 * sigma_r * sigma_r)
    inv_2ss2 = 1.0 / (2.0 * 1.35 * 1.35)

    # Precompute spatial weights on 5x5 window
    sp_offsets = []
    for dy in range(-2, 3):
        for dx in range(-2, 3):
            sp_offsets.append((dx, dy, math.exp(-(dx * dx + dy * dy) * inv_2ss2)))

    base = [0.0] * (w2 * h2)
    for y in range(h2):
        y0 = max(0, y - 2)
        y1 = min(h2 - 1, y + 2)
        row_off = y * w2
        for x in range(w2):
            center = img_hr[row_off + x]
            acc = 0.0
            w_acc = 0.0
            for dx, dy, ws in sp_offsets:
                ny = y + dy
                if ny < y0 or ny > y1:
                    continue
                nx = x + dx
                if 0 <= nx < w2:
                    nv = img_hr[ny * w2 + nx]
                    diff = nv - center
                    w = ws * math.exp(-(diff * diff) * inv_2sr2)
                    acc += nv * w
                    w_acc += w
            base[row_off + x] = acc / w_acc

    out = [0.0] * (w2 * h2)
    tau2 = coring_tau * coring_tau
    for i in range(w2 * h2):
        detail = img_hr[i] - base[i]
        # Noise-coring curve: attenuate small flat-tile FPN while boosting real thermal edges
        d2 = detail * detail
        edge_w = d2 / (d2 + tau2)
        eff_gain = 0.65 + (gain - 0.65) * edge_w
        v = base[i] + eff_gain * detail
        out[i] = 0.0 if v < 0.0 else (16383.0 if v > 16383.0 else v)
    return out


def measure_flat_roi_noise(img_a, img_b, nuc_frames, shifts):
    """Measure flat-ROI spatial & temporal RMS noise cleanly.

    1) Consecutive aligned single-frame pair noise (frame 40 vs 41) -> sigma_single / sqrt(2)
    2) Even (40,42..54) vs Odd (41,43..55) split 8-frame MFSR noise -> sigma_mfsr_8 / sqrt(2)
       plus flat-region spatial std inside the quietest 32x32 sub-block across 512x384.
    """
    # Compare single frames 40 and 41 on native grid shifted by shifts[1]
    coords = [(x, y) for y in range(10, H - 10) for x in range(10, W - 10)]
    r0 = nuc_frames[0]
    r1 = nuc_frames[1]
    dx1, dy1 = shifts[1]
    s1 = bilinear_sample_into(r1, dx1, dy1, coords)
    b_diff = (sum(r1) - sum(r0)) / N_PIX
    diffs_1 = []
    for j, (x, y) in enumerate(coords):
        diffs_1.append((s1[j] - b_diff) - r0[y * W + x])
    single_temporal_rms = math.sqrt(sum(d * d for d in diffs_1) / len(diffs_1)) / math.sqrt(2.0)

    # Split 16 frames into Even (0,2,...,14) vs Odd (1,3,...,15) 8-frame MFSR reconstructions
    even_hr = splat_mfsr_2x(nuc_frames[0::2], shifts[0::2])
    odd_hr = splat_mfsr_2x(nuc_frames[1::2], shifts[1::2])
    w2, h2 = W * 2, H * 2
    diffs_hr = []
    m_bias = (sum(odd_hr) - sum(even_hr)) / (w2 * h2)
    for y in range(20, h2 - 20):
        row = y * w2
        for x in range(20, w2 - 20):
            p = row + x
            diffs_hr.append((odd_hr[p] - m_bias) - even_hr[p])
    mfsr8_temporal_rms = math.sqrt(sum(d * d for d in diffs_hr) / len(diffs_hr)) / math.sqrt(2.0)
    mfsr16_est_rms = mfsr8_temporal_rms / math.sqrt(2.0)

    # Find quietest 32x32 HR tile in bilinear frame (background flat zone) & measure std on all stages
    best_tile = (20, 20)
    best_var = 1e18
    for ty in range(24, h2 - 56, 16):
        for tx in range(24, w2 - 56, 16):
            vals = [img_a[(ty + yy) * w2 + (tx + xx)] for yy in range(32) for xx in range(32)]
            mu = sum(vals) / len(vals)
            var = sum((v - mu) ** 2 for v in vals) / len(vals)
            if var < best_var:
                best_var = var
                best_tile = (tx, ty)

    def tile_std(im):
        tx, ty = best_tile
        vals = [im[(ty + yy) * w2 + (tx + xx)] for yy in range(32) for xx in range(32)]
        mu = sum(vals) / len(vals)
        return math.sqrt(sum((v - mu) ** 2 for v in vals) / len(vals))

    return {
        "single_temporal_rms_adu": single_temporal_rms,
        "single_netd_mk": single_temporal_rms * MK_PER_ADU,
        "mfsr8_temporal_rms_adu": mfsr8_temporal_rms,
        "mfsr16_est_temporal_rms_adu": mfsr16_est_rms,
        "mfsr16_est_netd_mk": mfsr16_est_rms * MK_PER_ADU,
        "quiet_tile": best_tile,
        "bilinear_tile_std": tile_std(img_a),
        "mfsr16_tile_std": tile_std(img_b),
    }


def measure_sharpness(img_hr):
    """Compute Mean & Top-5% Edge Sobel Gradient Magnitude and Mean Abs Laplacian on 512x384."""
    w2, h2 = W * 2, H * 2
    sobels = []
    lap_acc = 0.0
    for y in range(8, h2 - 8):
        r0 = (y - 1) * w2
        r1 = y * w2
        r2 = (y + 1) * w2
        for x in range(8, w2 - 8):
            gx = (
                -img_hr[r0 + x - 1]
                + img_hr[r0 + x + 1]
                - 2.0 * img_hr[r1 + x - 1]
                + 2.0 * img_hr[r1 + x + 1]
                - img_hr[r2 + x - 1]
                + img_hr[r2 + x + 1]
            ) * 0.125
            gy = (
                -img_hr[r0 + x - 1]
                - 2.0 * img_hr[r0 + x]
                - img_hr[r0 + x + 1]
                + img_hr[r2 + x - 1]
                + 2.0 * img_hr[r2 + x]
                + img_hr[r2 + x + 1]
            ) * 0.125
            lap = (
                img_hr[r0 + x]
                + img_hr[r2 + x]
                + img_hr[r1 + x - 1]
                + img_hr[r1 + x + 1]
                - 4.0 * img_hr[r1 + x]
            )
            sobels.append(math.hypot(gx, gy))
            lap_acc += abs(lap)
    n = len(sobels)
    sobels.sort()
    top5 = sobels[int(0.95 * n) :]
    return sum(sobels) / n, sum(top5) / len(top5), lap_acc / n


def colorize_panel(img_hr, vmin, vmax, lut):
    """Render 512x384 float array to RGB PIL Image using shared Ironbow scale."""
    w2, h2 = W * 2, H * 2
    scale = 255.0 / max(1.0, vmax - vmin)
    rgb = bytearray(w2 * h2 * 3)
    for i, val in enumerate(img_hr):
        c = int((val - vmin) * scale)
        if c < 0:
            c = 0
        elif c > 255:
            c = 255
        r, g, b = lut[c]
        p = i * 3
        rgb[p] = r
        rgb[p + 1] = g
        rgb[p + 2] = b
    return Image.frombytes("RGB", (w2, h2), bytes(rgb))


def render_comparison(panels, metrics, out_path, lut):
    """Build 3-panel side-by-side 512x384 comparison canvas with Ironbow bar and metrics."""
    w2, h2 = W * 2, H * 2
    pad = 24
    hdr_h = 56
    ftr_h = 84
    cbar_w = 24
    cbar_pad = 36

    canvas_w = pad * 4 + w2 * 3 + cbar_w + cbar_pad + 36
    canvas_h = hdr_h + h2 + ftr_h
    canvas = Image.new("RGB", (canvas_w, canvas_h), (18, 20, 26))
    draw = ImageDraw.Draw(canvas)

    try:
        font_lg = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 18)
        font_sm = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 14)
    except OSError:
        font_lg = ImageFont.load_default()
        font_sm = ImageFont.load_default()

    titles = [
        "1. Single-Frame 2x Bilinear (Frame 40)",
        "2. 16-Frame MFSR (512x384 Gaussian Splat)",
        "3. 16-Frame MFSR + DDE Sharpening",
    ]
    subtitles = [
        f"NETD: {metrics['single_netd_mk']:.1f} mK | Tile SD: {metrics['bilinear_tile_std']:.2f} | Top5 Edge: {metrics['top5_bilin']:.2f}",
        f"NETD: {metrics['mfsr16_est_netd_mk']:.1f} mK ({metrics['noise_gain']:.2f}x) | Tile SD: {metrics['mfsr16_tile_std']:.2f} | Top5: {metrics['top5_mfsr']:.2f}",
        f"Tile SD: {metrics['dde_tile_std']:.2f} ADU | Top5 Edge: {metrics['top5_dde']:.2f} ({metrics['top5_pct']:+.1f}%)",
    ]

    for idx, (im, title, sub) in enumerate(zip(panels, titles, subtitles)):
        x0 = pad + idx * (w2 + pad)
        y0 = hdr_h
        draw.text((x0, 10), title, fill=(240, 244, 252), font=font_lg)
        draw.text((x0, 33), sub, fill=(168, 204, 245), font=font_sm)
        canvas.paste(im, (x0, y0))
        draw.rectangle([x0 - 1, y0 - 1, x0 + w2, y0 + h2], outline=(70, 78, 95), width=1)

    # Vertical Ironbow colorbar on far right
    cx0 = pad + 3 * (w2 + pad) + 6
    cy0 = hdr_h
    for y in range(h2):
        lut_idx = int(round(255 * (1.0 - y / (h2 - 1))))
        draw.line([(cx0, cy0 + y), (cx0 + cbar_w, cy0 + y)], fill=lut[lut_idx])
    draw.rectangle([cx0 - 1, cy0 - 1, cx0 + cbar_w, cy0 + h2], outline=(110, 120, 140), width=1)
    draw.text((cx0 + cbar_w + 6, cy0), f"{metrics['vmax']:.0f}", fill=(230, 234, 240), font=font_sm)
    draw.text((cx0 + cbar_w + 6, cy0 + h2 - 16), f"{metrics['vmin']:.0f}", fill=(230, 234, 240), font=font_sm)
    draw.text((cx0 + cbar_w + 6, cy0 + h2 // 2 - 8), "ADU", fill=(170, 178, 194), font=font_sm)

    # Footer metrics strip
    fy = hdr_h + h2 + 14
    footer1 = (
        f"Source: stream_100.bin frames [40..55] (16 frames, R-T256 256x192 14-bit NUC Range 120)   |   "
        f"LK Sub-Pixel Jitter Range: dx=[{metrics['dx_min']:+.3f}, {metrics['dx_max']:+.3f}] px, "
        f"dy=[{metrics['dy_min']:+.3f}, {metrics['dy_max']:+.3f}] px"
    )
    footer2 = (
        f"Noise Reduction (Single vs 16f MFSR): {metrics['single_temporal_rms_adu']:.3f} -> "
        f"{metrics['mfsr16_est_temporal_rms_adu']:.3f} ADU ({metrics['noise_gain']:.2f}x SNR)   |   "
        f"Alignment Active Pixels: {metrics['n_act']}   |   "
        f"Avg Align RMSE: {metrics['rmse_pre']:.2f} -> {metrics['rmse_post']:.2f} ADU"
    )
    draw.text((pad, fy), footer1, fill=(215, 222, 236), font=font_sm)
    draw.text((pad, fy + 26), footer2, fill=(170, 225, 188), font=font_sm)

    canvas.save(out_path)


def main():
    k_table = load_k_table(os.path.join(CAP_DIR, "k_table.bin"))
    bad_indices = [i for i, k in enumerate(k_table) if k == 0]
    b_table = build_b_table(os.path.join(CAP_DIR, "shutter_35.bin"))
    raw_frames = load_frame_range(os.path.join(CAP_DIR, "stream_100.bin"), 40, 55)

    nuc_frames = []
    for f_idx, raw_words, r192, r193 in raw_frames:
        nuc_frames.append(nuc_frame(raw_words, k_table, b_table, bad_indices))
        if f_idx in (40, 55):
            print(
                f"Frame {f_idx}: r192[0]={r192[0]} r192[1]={r192[1]} "
                f"r193[0]={r193[0]} r193[1]={r193[1]}"
            )

    shifts, pre_rmses, post_rmses, n_act = register_frames_lk(nuc_frames)
    print(f"\nLK Sub-Pixel Alignment ({n_act} active gradient pixels, relative to Frame 40):")
    for k, (dx, dy) in enumerate(shifts):
        print(
            f"  Frame {40 + k}: dx={dx:+.4f} px, dy={dy:+.4f} px | "
            f"RMSE {pre_rmses[k]:.3f} -> {post_rmses[k]:.3f} ADU"
        )

    img_bilin = upsample_2x_bilinear(nuc_frames[0])
    img_mfsr = splat_mfsr_2x(nuc_frames, shifts, sigma_hr=0.42)
    img_dde = dde_bilateral_unsharp(img_mfsr, gain=2.8, coring_tau=1.1)

    n_metrics = measure_flat_roi_noise(img_bilin, img_mfsr, nuc_frames, shifts)
    sob_bilin, top5_bilin, lap_bilin = measure_sharpness(img_bilin)
    sob_mfsr, top5_mfsr, lap_mfsr = measure_sharpness(img_mfsr)
    sob_dde, top5_dde, lap_dde = measure_sharpness(img_dde)

    # Flat tile std for DDE stage as well
    tx, ty = n_metrics["quiet_tile"]
    w2 = W * 2
    dde_tile_vals = [img_dde[(ty + yy) * w2 + (tx + xx)] for yy in range(32) for xx in range(32)]
    dde_mu = sum(dde_tile_vals) / len(dde_tile_vals)
    dde_tile_std = math.sqrt(sum((v - dde_mu) ** 2 for v in dde_tile_vals) / len(dde_tile_vals))

    # Shared contrast scale across 0.2%..99.8% of MFSR frame
    sorted_m = sorted(img_mfsr)
    vmin = sorted_m[int(0.002 * len(sorted_m))]
    vmax = sorted_m[int(0.998 * len(sorted_m))]

    lut = ironbow_lut()
    panels = [
        colorize_panel(img_bilin, vmin, vmax, lut),
        colorize_panel(img_mfsr, vmin, vmax, lut),
        colorize_panel(img_dde, vmin, vmax, lut),
    ]

    dxs = [s[0] for s in shifts]
    dys = [s[1] for s in shifts]
    noise_gain = n_metrics["single_temporal_rms_adu"] / max(
        1e-6, n_metrics["mfsr16_est_temporal_rms_adu"]
    )
    sob_pct = ((sob_dde - sob_bilin) / max(1e-6, sob_bilin)) * 100.0
    top5_pct = ((top5_dde - top5_bilin) / max(1e-6, top5_bilin)) * 100.0
    lap_pct = ((lap_dde - lap_bilin) / max(1e-6, lap_bilin)) * 100.0

    summary = {
        **n_metrics,
        "dde_tile_std": dde_tile_std,
        "sob_bilin": sob_bilin,
        "sob_mfsr": sob_mfsr,
        "sob_dde": sob_dde,
        "top5_bilin": top5_bilin,
        "top5_mfsr": top5_mfsr,
        "top5_dde": top5_dde,
        "lap_bilin": lap_bilin,
        "lap_mfsr": lap_mfsr,
        "lap_dde": lap_dde,
        "sob_pct": sob_pct,
        "top5_pct": top5_pct,
        "lap_pct": lap_pct,
        "noise_gain": noise_gain,
        "vmin": vmin,
        "vmax": vmax,
        "dx_min": min(dxs),
        "dx_max": max(dxs),
        "dy_min": min(dys),
        "dy_max": max(dys),
        "n_act": n_act,
        "rmse_pre": statistics.mean(pre_rmses[1:]),
        "rmse_post": statistics.mean(post_rmses[1:]),
    }

    out_png = os.path.join(CAP_DIR, "mfsr_comparison.png")
    render_comparison(panels, summary, out_png, lut)

    print("\n=== Quantitative MFSR Evaluation ===")
    print(
        f"Temporal Single-Frame RMS:     {n_metrics['single_temporal_rms_adu']:.3f} ADU "
        f"(~{n_metrics['single_netd_mk']:.1f} mK NETD)"
    )
    print(
        f"Temporal 8-Frame Split RMS:    {n_metrics['mfsr8_temporal_rms_adu']:.3f} ADU "
        f"(Even vs Odd 8f MFSR)"
    )
    print(
        f"Temporal 16-Frame MFSR Est:    {n_metrics['mfsr16_est_temporal_rms_adu']:.3f} ADU "
        f"(~{n_metrics['mfsr16_est_netd_mk']:.1f} mK NETD, {noise_gain:.2f}x SNR improvement)"
    )
    print(
        f"Quiet 32x32 Tile Spatial Std:  Bilinear={n_metrics['bilinear_tile_std']:.3f} -> "
        f"MFSR16={n_metrics['mfsr16_tile_std']:.3f} -> DDE={dde_tile_std:.3f} ADU"
    )
    print(
        f"Mean Sobel Edge Gradient:      Bilinear={sob_bilin:.3f} -> MFSR16={sob_mfsr:.3f} -> "
        f"DDE={sob_dde:.3f} ({sob_pct:+.1f}% vs Bilinear)"
    )
    print(
        f"Top-5% Edge Sobel Gradient:    Bilinear={top5_bilin:.3f} -> MFSR16={top5_mfsr:.3f} -> "
        f"DDE={top5_dde:.3f} ({top5_pct:+.1f}% vs Bilinear)"
    )
    print(
        f"Mean Abs Laplacian Energy:     Bilinear={lap_bilin:.3f} -> MFSR16={lap_mfsr:.3f} -> "
        f"DDE={lap_dde:.3f} ({lap_pct:+.1f}% vs Bilinear)"
    )
    print(f"Shared Display Range (0.2%-99.8%): [{vmin:.1f}, {vmax:.1f}] ADU")
    print(f"Saved visual comparison -> {out_png}")


if __name__ == "__main__":
    main()
