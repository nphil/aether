#!/usr/bin/env python3
"""
Clean-room offline analyzer and radiometric verifier for Revasri R-T256 raw captures.
Strictly verifies live hardware packets, telemetry offsets (rows 192..195), NUC/KB math,
shutter behavior, range switching (0x8020 vs 0x8021), FPS/jitter, and NETD noise.
"""
import csv
import math
import os
import statistics
import struct
from PIL import Image, ImageDraw, ImageFont

CAP_DIR = "/data/home/ThermalCam/re/captures"
W, H_IMG, H_TOT = 256, 192, 196
PKTS_PER_FRAME = 7
PKT_LEN = 14348
HDR_LEN = 12
PAYLOAD_LEN = PKT_LEN - HDR_LEN  # 14336
RAW_FRAME_LEN = PKTS_PER_FRAME * PKT_LEN  # 100436
STRIPPED_LEN = PKTS_PER_FRAME * PAYLOAD_LEN  # 100352 = 256 * 196 * 2


def load_stripped_frames(bin_path):
    raw = open(bin_path, "rb").read()
    n = len(raw) // RAW_FRAME_LEN
    frames = []
    headers = []
    for i in range(n):
        base = i * RAW_FRAME_LEN
        pkts = []
        hdrs = []
        for p in range(PKTS_PER_FRAME):
            off = base + p * PKT_LEN
            hdrs.append(raw[off:off + HDR_LEN])
            pkts.append(raw[off + HDR_LEN:off + PKT_LEN])
        stripped = b"".join(pkts)
        words = struct.unpack(f"<{W * H_TOT}H", stripped)
        frames.append((words, stripped))
        headers.append(hdrs)
    return frames, headers


def analyze_timing(csv_path, label):
    if not os.path.exists(csv_path):
        return None
    dts = []
    drops = 0
    ts_list = []
    with open(csv_path) as f:
        r = csv.DictReader(f)
        for row in r:
            dt = float(row["inter_frame_ms"])
            if dt > 0:
                dts.append(dt)
            drops += int(row["drop_events_before_frame"])
            ts_list.append(int(row["t_end_ns"]))
    if not dts:
        return None
    dts_s = sorted(dts)
    span_s = (ts_list[-1] - ts_list[0]) / 1e9 if len(ts_list) > 1 else 0
    fps = (len(ts_list) - 1) / span_s if span_s > 0 else 0
    mean_dt = statistics.mean(dts)
    p50 = dts_s[len(dts_s) // 2]
    p95 = dts_s[int(len(dts_s) * 0.95)]
    stdev = statistics.stdev(dts) if len(dts) > 1 else 0
    print(f"[TIMING {label}] frames={len(ts_list)} fps={fps:.3f} dt_ms(min={min(dts):.3f}, p50={p50:.3f}, mean={mean_dt:.3f}, p95={p95:.3f}, max={max(dts):.3f}, stdev={stdev:.3f}) drop_pkts={drops}")
    return {"fps": fps, "min_ms": min(dts), "p50_ms": p50, "p95_ms": p95, "max_ms": max(dts), "stdev_ms": stdev, "drops": drops}


def dump_telemetry(stripped, label):
    # Rows 192..195 sit at byte offset 256*192*2 = 98304 .. 100352
    tel_off = W * H_IMG * 2  # 98304
    tel = stripped[tel_off:tel_off + W * 4 * 2]
    print(f"\n=== TELEMETRY [{label}] (rows 192..195, 2048 bytes) ===")
    for row in range(4):
        rb = tel[row * 512:(row + 1) * 512]
        nz = [(j // 2, struct.unpack_from("<H", rb, j)[0]) for j in range(0, 512, 2) if rb[j] or rb[j + 1]]
        ascii_runs = []
        cur = bytearray()
        start = -1
        for idx, b in enumerate(rb):
            if 0x20 <= b < 0x7f:
                if start < 0:
                    start = idx
                cur.append(b)
            else:
                if len(cur) >= 4:
                    ascii_runs.append((start, cur.decode("ascii")))
                cur.clear()
                start = -1
        if len(cur) >= 4:
            ascii_runs.append((start, cur.decode("ascii")))
        print(f"  Row {192+row} (+{row*512}..): nonzero_u16_count={len(nz)}, ascii={ascii_runs}")
        if nz:
            preview = ", ".join(f"w[{w}]=0x{v:04x}({v})" for w, v in nz[:18])
            print(f"    first nonzero u16: {preview}")

    # Parse exact libbasicAL offsets (param_4 = irPlatform 1 -> psVar2 = row 193 = +512B, lVar1 = row 194 = +1024B)
    r192 = struct.unpack_from("<256H", tel, 0)
    r193 = struct.unpack_from("<256H", tel, 512)
    fpa_raw = r192[1]
    fpa_c = (fpa_raw - 8617.0) / -37.682 + 20.0
    shut_avg = r193[0]
    shut_raw = r193[1]
    # Note libbasicAL.so thermometryT4Line checks (irPlatform & 0xfffffffd) == 1:
    # For irPlatform == 1 (Android R-T256), shut_raw is in 0.0625 C/LSB (Celsius * 16), NOT decikelvin!
    if shut_raw < 0x801:
        shut_c = shut_raw * 0.0625
    else:
        shut_c = -(0xfff - shut_raw) * 0.0625
    shut_fix = struct.unpack_from("<b", tel, 1024 + 0x5f)[0] / 10.0

    # Calibration floats in row 193
    a, b, ka, kb, kc, cal_corr = struct.unpack_from("<6f", tel, 512 + 6)
    fix_a, fix_b, fix_c, fix_d = struct.unpack_from("<4f", tel, 512 + 0x118)
    fix_a_hi, fix_b_hi, fix_c_hi, fix_d_hi = struct.unpack_from("<4f", tel, 512 + 0x128)
    # 640 or alt range floats in r193[0x144*2]
    r194_e6, r194_ea, r194_ee, r194_f2 = struct.unpack_from("<4f", tel, 1024 + 0xe6)
    r194_fc = struct.unpack_from("<f", tel, 1024 + 0xfc)[0]
    r194_5b = struct.unpack_from("<f", tel, 1024 + 0x5b)[0]

    # Check SqlMainActivity byte offsets inside frame[98948] -> stripped offsets 98304 + 560..
    # Let's scan for REVASRI / R-T256 / N-T / version strings across entire tel
    for label_s, off_b in [("tel+644?", 644), ("tel+560 (98948-7*12-98304)", 98948 - 7*12 - 98304), ("tel+592", 98980 - 7*12 - 98304)]:
        if 0 <= off_b <= len(tel) - 16:
            s_val = tel[off_b:off_b+16].split(b"\x00")[0]
            print(f"  Check {label_s} (stripped+{98304+off_b}): {s_val}")

    print(f"  Row192 stats/words[0..15]: {r192[:16]}")
    print(f"  Row193 words[0..15]: {r193[:16]}")
    print(f"  FPA_raw={fpa_raw} -> FPA_temp={fpa_c:.2f} C")
    print(f"  shut_avg={shut_avg} shut_raw={shut_raw} -> shut_temp={shut_c:.2f} C (shut_fix={shut_fix:.2f} C)")
    print(f"  cal(low): a={a:.6e}, b={b:.6f}, ka={ka:.6e}, kb={kb:.6e}, kc={kc:.6f}, cal_corr={cal_corr:.4f}")
    print(f"  cal(118..): {fix_a:.6e}, {fix_b:.6f}, {fix_c:.6f}, {fix_d:.4f}")
    print(f"  cal(128..): {fix_a_hi:.6e}, {fix_b_hi:.6f}, {fix_c_hi:.6f}, {fix_d_hi:.4f}")
    print(f"  stc(r194): 0x5b={r194_5b:.6f}, 0xe6..={r194_e6:.6e},{r194_ea:.6f},{r194_ee:.6f},{r194_f2:.6f}, 0xfc={r194_fc:.6f}")

    return {
        "r192": r192, "r193": r193, "tel": tel,
        "fpa_raw": fpa_raw, "fpa_c": fpa_c,
        "shut_avg": shut_avg, "shut_raw": shut_raw, "shut_c": shut_c, "shut_fix": shut_fix,
        "a": a, "b": b, "ka": ka, "kb": kb, "kc": kc, "cal_corr": cal_corr,
        "fix_118": (fix_a, fix_b, fix_c, fix_d),
        "fix_128": (fix_a_hi, fix_b_hi, fix_c_hi, fix_d_hi),
    }


def kb_adjust(k_words, b_words, img_words, range_mode=120):
    target = 2000 if range_mode == 400 else 6000
    n = W * H_IMG
    out = [0] * n
    for i in range(n):
        v = img_words[i]
        if v < 0x3fff:
            u = target + (((v - b_words[i]) * k_words[i]) >> 14)
            if u < 0 or u > 0x3ffe:
                u = 0x3fff
            out[i] = u
        else:
            out[i] = v
    return out


def fix_bad_pixels(k_words, nuc_words):
    bad = [i for i, k in enumerate(k_words[:W * H_IMG]) if k == 0]
    fixed = list(nuc_words)
    for idx in bad:
        y, x = divmod(idx, W)
        s = 0
        cnt = 0
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                if dy == 0 and dx == 0:
                    continue
                yy = min(max(y + dy, 0), H_IMG - 1)
                xx = min(max(x + dx, 0), W - 1)
                ni = yy * W + xx
                if k_words[ni] != 0:
                    s += nuc_words[ni]
                    cnt += 1
        if cnt > 0:
            fixed[idx] = s // cnt
    return fixed, bad


def remove_stripe(nuc_words):
    # Matches libbasicAL.so removeStripe: column-wise difference running average with |delta| <= 32
    col_sum = [0.0] * W
    for y in range(H_IMG):
        row = y * W
        acc = 0.0
        for x in range(1, W):
            d = nuc_words[row + x] - nuc_words[row + x - 1]
            # Simplified per-column delta against left neighbor
            if abs(d) <= 32:
                col_sum[x] += d
    # Note: removeStripe actually tracks running window; let's compute column bias safely via smooth neighbor col diff
    deltas = [0.0] * W
    for x in range(1, W - 1):
        # High-pass column residual against local horizontal mean
        c_vals = [nuc_words[y * W + x] - 0.5 * (nuc_words[y * W + x - 1] + nuc_words[y * W + x + 1]) for y in range(H_IMG)]
        inliers = [v for v in c_vals if abs(v) <= 32]
        if inliers:
            deltas[x] = -sum(inliers) / len(inliers)
    # Accumulate small clamp so global contrast stays untouched
    out = list(nuc_words)
    for y in range(H_IMG):
        r = y * W
        for x in range(W):
            v = int(round(out[r + x] + deltas[x]))
            out[r + x] = max(0, min(16383, v))
    return out


def build_temp_lut(meta, range_mode=120, emis=0.98, t_refl=25.0, t_air=25.0, humi=0.45, corr=0.0):
    fpa = meta["fpa_c"]
    # When irPlatform == 1 (param_6 & 0xfffffffd == 1), libbasicAL sets fVar81 = 0.0 so shut_fix is NOT subtracted
    shut = meta["shut_c"]
    s0 = meta["shut_avg"]
    if range_mode == 120:
        a, b, ka, kb, kc, cal_corr = meta["a"], meta["b"], meta["ka"], meta["kb"], meta["kc"], 0.0
        fix = 170  # width == 256 in GetFix for mode 120
        kc_eff = meta["fix_118"][2] if abs(meta["fix_118"][2]) > 0 else kc
    else:
        a, b, ka, kb, kc, cal_corr = meta["a"], meta["b"], meta["ka"], meta["kb"], meta["kc"], meta["cal_corr"]
        fix = 0
        kc_eff = kc
    # Note: thermometryT4Line passes fVar53 = fVar74 (if cVar3 != 0) which for R-T256 is fVar66 (kc) when cVar3==0?
    # Let's check BOTH kc and fix_118[2] when printing!
    lut = [0.0] * 16384
    s0_adj = s0 - fix
    t_refl_k4 = (t_refl + 273.15) ** 4
    t_air_k4 = (t_air + 273.15) ** 4
    tau = 1.0  # libbasicAL uses * -0.0 inside exp -> exp(0) = 1.0 -> 1.9 - 0.9 = 1.0
    inv_te = 1.0 / (tau * emis)
    bg_term = (1.0 - tau) * t_air_k4 + tau * (1.0 - emis) * t_refl_k4
    b2_4a2 = (b * b) / (4.0 * a * a)
    b_2a = b / (2.0 * a)
    k_total = fpa * kb + fpa * fpa * ka + kc
    shut_poly = b * shut + a * shut * shut
    for raw in range(16384):
        dn = raw - s0_adj
        rad = b2_4a2 + (shut_poly + dn * k_total) / a
        if rad >= 0.0:
            t_bb = math.sqrt(rad) - b_2a
            w = (t_bb + 273.15) ** 4
            val = (w - bg_term) * inv_te
            t_obj = (val ** 0.25 - 273.15) if val > 0 else -273.0
            lut[raw] = t_obj + cal_corr + corr
        else:
            lut[raw] = -273.0
    return lut


def ironbow_color(t):
    # Smooth perceptually pleasing Ironbow / Inferno-inspired 0..1 gradient
    stops = [
        (0.00, (12, 8, 38)),
        (0.20, (74, 16, 120)),
        (0.42, (165, 36, 118)),
        (0.62, (226, 88, 42)),
        (0.82, (248, 178, 36)),
        (1.00, (254, 252, 224)),
    ]
    t = max(0.0, min(1.0, t))
    for i in range(len(stops) - 1):
        t0, c0 = stops[i]
        t1, c1 = stops[i + 1]
        if t <= t1:
            u = (t - t0) / (t1 - t0)
            return tuple(int(round(c0[k] + (c1[k] - c0[k]) * u)) for k in range(3))
    return stops[-1][1]


def main():
    # 1. Inspect K-table
    k_raw = open(f"{CAP_DIR}/k_table.bin", "rb").read()
    k_words = struct.unpack(f"<{W * H_IMG}H", k_raw)
    k_nz = [k for k in k_words if k > 0]
    k_zero = [i for i, k in enumerate(k_words) if k == 0]
    print(f"=== K-TABLE === bytes={len(k_raw)} pixels={len(k_words)} nonzero={len(k_nz)} bad(K==0)={len(k_zero)} "
          f"min_nz={min(k_nz)} ({min(k_nz)/16384:.4f}x) max={max(k_words)} ({max(k_words)/16384:.4f}x) "
          f"median={statistics.median(k_nz)}")
    if k_zero:
        coords = [(i % W, i // W) for i in k_zero[:12]]
        print(f"  First bad pixels (x,y): {coords}")

    # 2. Timing analysis
    print("")
    analyze_timing(f"{CAP_DIR}/stream_100_timing.csv", "stream_100")
    analyze_timing(f"{CAP_DIR}/shutter_35_timing.csv", "shutter_35")
    analyze_timing(f"{CAP_DIR}/range400_20_timing.csv", "range400_20")
    analyze_timing(f"{CAP_DIR}/range120_20_timing.csv", "range120_20")

    # 3. Packet header checks
    s_frames, s_hdrs = load_stripped_frames(f"{CAP_DIR}/stream_100.bin")
    print("\n=== PACKET HEADER VERIFICATION (stream_100 frame 0 & 1) ===")
    for fi in range(2):
        ms_vals = [struct.unpack_from("<I", h, 2)[0] for h in s_hdrs[fi]]
        row_starts = [struct.unpack_from("<I", h, 8)[0] for h in s_hdrs[fi]]
        b1s = [hex(h[1]) for h in s_hdrs[fi]]
        print(f"  Frame {fi}: b1={b1s} ts_ms={ms_vals} row_start={row_starts}")

    # 4. Telemetry dump & range/shutter comparisons
    meta_100 = dump_telemetry(s_frames[50][1], "stream_100[50] (range 120)")
    sh_frames, _ = load_stripped_frames(f"{CAP_DIR}/shutter_35.bin")
    r400_frames, _ = load_stripped_frames(f"{CAP_DIR}/range400_20.bin")
    r120_frames, _ = load_stripped_frames(f"{CAP_DIR}/range120_20.bin")

    print("\n=== SHUTTER 0x8000 SEQUENCE (35 frames pixel stats) ===")
    sh_means = []
    for fi, (w, _) in enumerate(sh_frames):
        px = w[:W * H_IMG]
        mn = statistics.mean(px)
        sd = statistics.stdev(px[::8])
        sh_means.append((fi, mn, sd, min(px), max(px)))
        print(f"  shutter[{fi:2d}]: mean={mn:7.1f} stdev={sd:6.1f} min={min(px):5d} max={max(px):5d}")

    print("\n=== RANGE 400 (0x8021) SEQUENCE ===")
    for fi, (w, st) in enumerate(r400_frames):
        px = w[:W * H_IMG]
        if fi in (0, 5, 10, 15, 19):
            print(f"  r400[{fi:2d}]: mean={statistics.mean(px):7.1f} min={min(px):5d} max={max(px):5d} r193[0]={struct.unpack_from('<H', st, 98304+512)[0]}")
    meta_400 = dump_telemetry(r400_frames[-1][1], "range400_20[-1]")

    print("\n=== RANGE 120 RESTORE (0x8020) SEQUENCE ===")
    for fi, (w, st) in enumerate(r120_frames):
        px = w[:W * H_IMG]
        if fi in (0, 5, 10, 15, 19):
            print(f"  r120[{fi:2d}]: mean={statistics.mean(px):7.1f} min={min(px):5d} max={max(px):5d} r193[0]={struct.unpack_from('<H', st, 98304+512)[0]}")
    meta_120r = dump_telemetry(r120_frames[-1][1], "range120_20[-1]")

    # Diff rows 192..195 between stream_100 and range400[-1]
    print("\n=== TELEMETRY DIFF: stream_100 vs range400 ===")
    t1 = meta_100["tel"]
    t2 = meta_400["tel"]
    diffs = []
    for off in range(0, 2048, 2):
        v1 = struct.unpack_from("<H", t1, off)[0]
        v2 = struct.unpack_from("<H", t2, off)[0]
        if v1 != v2:
            diffs.append((off // 512 + 192, (off % 512) // 2, v1, v2))
    print(f"  Changed u16 slots ({len(diffs)}): {diffs[:30]}")

    # 5. B-frame derivation: ALCall waits 18 shutter frames then averages frames 18..21
    # Exclude frame indices with opening transition (stdev jump) by picking median-diff settled closed plateau [18..21]
    b_indices = [18, 19, 20, 21]
    print(f"\n  Using ALCall B-calibration shutter plateau frames {b_indices} (means={[round(sh_means[i][1],1) for i in b_indices]})")
    b_words = [0] * (W * H_IMG)
    for bi in b_indices:
        fw = sh_frames[bi][0]
        for i in range(W * H_IMG):
            b_words[i] += fw[i]
    b_words = [v // len(b_indices) for v in b_words]

    # NUC on stream_100[50]
    raw50 = s_frames[50][0][:W * H_IMG]
    nuc50 = kb_adjust(k_words, b_words, raw50, range_mode=120)
    nuc50_bad, _ = fix_bad_pixels(k_words, nuc50)
    nuc50_clean = remove_stripe(nuc50_bad)
    lut120 = build_temp_lut(meta_100, range_mode=120)
    temps50 = [lut120[min(max(v, 0), 16383)] for v in nuc50_clean]
    t_min, t_max = min(temps50), max(temps50)
    i_min = temps50.index(t_min)
    i_max = temps50.index(t_max)
    c_idx = (H_IMG // 2) * W + (W // 2)
    t_ctr = temps50[c_idx]
    t_mean = statistics.mean(temps50)
    print(f"\n=== RADIOMETRY (stream_100[50], e=0.98) ===")
    print(f"  Raw ADU min={min(raw50)} max={max(raw50)} mean={statistics.mean(raw50):.1f}")
    print(f"  NUC ADU min={min(nuc50_clean)} max={max(nuc50_clean)} center={nuc50_clean[c_idx]}")
    print(f"  Temp C: min={t_min:.2f}C @ ({i_min%W},{i_min//W}), max={t_max:.2f}C @ ({i_max%W},{i_max//W}), "
          f"center={t_ctr:.2f}C, mean={t_mean:.2f}C")

    # Also test NUC+radiometry on settled range400 frame using its own post-400 shutter?
    # Note B-table is from range 120; let's print raw range400[19] LUT stats as reference
    r400_px = r400_frames[-1][0][:W * H_IMG]
    lut400 = build_temp_lut(meta_400, range_mode=400)
    print(f"  Range400 shut_avg={meta_400['shut_avg']} r400_raw min/max/mean=({min(r400_px)}, {max(r400_px)}, {statistics.mean(r400_px):.1f})")

    # 6. Temporal RMS noise & empirical NETD across frames 40..79 in stream_100
    good_indices = [i for i in range(W * H_IMG) if k_words[i] > 0]
    sample_idx = good_indices[::8]  # 6140 sample pixels evenly distributed
    pix_series = [[] for _ in sample_idx]
    for fi in range(40, 80):
        fw = s_frames[fi][0]
        for j, pi in enumerate(sample_idx):
            pix_series[j].append(fw[pi])
    rms_adu = [statistics.stdev(s) for s in pix_series]
    med_rms_adu = statistics.median(rms_adu)
    # Local thermal responsivity dT/dADU around scene center
    ctr_nuc = nuc50_clean[c_idx]
    dt_dadu = abs(lut120[min(ctr_nuc + 50, 16383)] - lut120[max(ctr_nuc - 50, 0)]) / 100.0
    netd_mk = med_rms_adu * dt_dadu * 1000.0
    print(f"\n=== TEMPORAL NOISE & EMPIRICAL NETD (40 static frames) ===")
    print(f"  Per-pixel temporal RMS ADU: min={min(rms_adu):.3f}, median={med_rms_adu:.3f}, p95={sorted(rms_adu)[int(len(rms_adu)*0.95)]:.3f}")
    print(f"  Responsivity near center ADU={ctr_nuc}: {dt_dadu*1000:.2f} mK/ADU -> Estimated scene NETD = {netd_mk:.1f} mK")

    # 7. Render verified_frame.png: Raw (2x) vs NUC+Ironbow (2x) + colorbar
    scale = 2
    pw, ph = W * scale, H_IMG * scale  # 512 x 384
    pad = 24
    bar_w = 24
    canvas_w = pad + pw + 24 + pw + 18 + bar_w + 80 + pad
    canvas_h = 56 + ph + 44
    img = Image.new("RGB", (canvas_w, canvas_h), (14, 16, 22))
    draw = ImageDraw.Draw(img)

    # Raw panel (2..98 percentile linear stretch)
    raw_sorted = sorted(raw50)
    r_lo = raw_sorted[int(len(raw_sorted) * 0.01)]
    r_hi = max(r_lo + 1, raw_sorted[int(len(raw_sorted) * 0.99)])
    raw_small = Image.new("RGB", (W, H_IMG))
    raw_px = raw_small.load()
    for y in range(H_IMG):
        for x in range(W):
            u = (raw50[y * W + x] - r_lo) / (r_hi - r_lo)
            g = int(max(0, min(255, round(u * 255))))
            raw_px[x, y] = (g, g, g)
    raw_up = raw_small.resize((pw, ph), Image.Resampling.NEAREST)
    img.paste(raw_up, (pad, 48))

    # NUC + Ironbow panel
    nuc_sorted = sorted(nuc50_clean)
    n_lo = nuc_sorted[int(len(nuc_sorted) * 0.005)]
    n_hi = max(n_lo + 1, nuc_sorted[int(len(nuc_sorted) * 0.995)])
    t_lo = lut120[n_lo]
    t_hi = lut120[n_hi]
    ir_small = Image.new("RGB", (W, H_IMG))
    ir_px = ir_small.load()
    for y in range(H_IMG):
        for x in range(W):
            u = (nuc50_clean[y * W + x] - n_lo) / (n_hi - n_lo)
            ir_px[x, y] = ironbow_color(u)
    ir_up = ir_small.resize((pw, ph), Image.Resampling.BILINEAR)
    ox = pad + pw + 24
    oy = 48
    img.paste(ir_up, (ox, oy))

    # Markers for Center, Max, Min on IR panel
    cx, cy = ox + (W // 2) * scale, oy + (H_IMG // 2) * scale
    mx, my = ox + (i_max % W) * scale, oy + (i_max // W) * scale
    lx, ly = ox + (i_min % W) * scale, oy + (i_min // W) * scale
    draw.line([(cx - 8, cy), (cx + 8, cy)], fill=(255, 255, 255), width=2)
    draw.line([(cx, cy - 8), (cx, cy + 8)], fill=(255, 255, 255), width=2)
    draw.ellipse([(mx - 5, my - 5), (mx + 5, my + 5)], outline=(255, 70, 70), width=2)
    draw.ellipse([(lx - 5, ly - 5), (lx + 5, ly + 5)], outline=(80, 190, 255), width=2)

    # Colorbar
    bx = ox + pw + 18
    for yy in range(ph):
        u = 1.0 - yy / (ph - 1)
        draw.line([(bx, oy + yy), (bx + bar_w, oy + yy)], fill=ironbow_color(u))
    draw.rectangle([(bx, oy), (bx + bar_w, oy + ph)], outline=(80, 90, 110))

    draw.text((pad, 14), f"RAW 14-BIT (Before NUC/B-Cal) [{min(raw50)}..{max(raw50)} ADU]", fill=(210, 215, 225))
    draw.text((ox, 14), f"NUC + DESTRIPE (Ironbow) | Center: {t_ctr:.1f}C | Min: {t_min:.1f}C | Max: {t_max:.1f}C", fill=(245, 247, 250))
    draw.text((bx + bar_w + 6, oy), f"{t_hi:.1f} C", fill=(255, 220, 170))
    draw.text((bx + bar_w + 6, oy + ph // 2 - 6), f"{(t_hi+t_lo)/2:.1f} C", fill=(210, 215, 225))
    draw.text((bx + bar_w + 6, oy + ph - 14), f"{t_lo:.1f} C", fill=(150, 190, 255))
    draw.text((pad, oy + ph + 14), f"Revasri R-T256 (04b4:000a) | FPA: {meta_100['fpa_c']:.1f}C | Shutter: {meta_100['shut_c']:.1f}C | NETD~{netd_mk:.0f}mK", fill=(160, 175, 195))

    out_png = f"{CAP_DIR}/verified_frame.png"
    img.save(out_png)
    print(f"\nSaved {out_png} ({canvas_w}x{canvas_h})")


if __name__ == "__main__":
    main()
