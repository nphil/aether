// SPDX-License-Identifier: Apache-2.0
// Strictly READ-ONLY (IN, bit 7 = 1) USB firmware & descriptor probe for Revasri R-T256 (04b4:000a).
// NEVER sends OUT (0x40/0x41/0x21) control requests, EP 0x06 writes, or EP 0x01 writes.

#define _GNU_SOURCE
#include <assert.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/usbdevice_fs.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

#define TARGET_VID "04b4"
#define TARGET_PID "000a"

#define PKT_BUF_SIZE 16384
#define VIDEO_PKT_LEN 14348
#define VIDEO_HDR_LEN 12
#define PKTS_PER_FRAME 7
#define FRAME_PAYLOAD_BYTES (PKTS_PER_FRAME * (VIDEO_PKT_LEN - VIDEO_HDR_LEN)) // 100352

static FILE *g_log = NULL;
static char g_out_dir[256] = "/data/local/tmp/rt256_fw";

static void log_msg(const char *fmt, ...) {
    va_list ap1, ap2;
    va_start(ap1, fmt);
    va_copy(ap2, ap1);
    vprintf(fmt, ap1);
    fflush(stdout);
    if (g_log) {
        vfprintf(g_log, fmt, ap2);
        fflush(g_log);
    }
    va_end(ap2);
    va_end(ap1);
}

static void log_hex_ascii(const char *prefix, const uint8_t *buf, int len) {
    for (int off = 0; off < len; off += 16) {
        char line[128];
        int pos = snprintf(line, sizeof(line), "%s%04x: ", prefix, off);
        int n = (len - off > 16) ? 16 : (len - off);
        for (int i = 0; i < 16; i++) {
            if (i < n) {
                pos += snprintf(line + pos, sizeof(line) - (size_t)pos, "%02x ", buf[off + i]);
            } else {
                pos += snprintf(line + pos, sizeof(line) - (size_t)pos, "   ");
            }
        }
        pos += snprintf(line + pos, sizeof(line) - (size_t)pos, " |");
        for (int i = 0; i < n; i++) {
            uint8_t c = buf[off + i];
            line[pos++] = (c >= 0x20 && c < 0x7f) ? (char)c : '.';
        }
        line[pos++] = '|';
        line[pos] = '\0';
        log_msg("%s\n", line);
    }
}

static int read_sysfs_str(const char *dir, const char *file, char *out, size_t cap) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", dir, file);
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    ssize_t r = read(fd, out, cap - 1);
    close(fd);
    if (r <= 0) return -1;
    out[r] = '\0';
    while (r > 0 && (out[r - 1] == '\n' || out[r - 1] == '\r' || out[r - 1] == ' ')) {
        out[--r] = '\0';
    }
    return 0;
}

static int find_target_device(int *out_bus, int *out_dev, char *sys_path, size_t sys_cap) {
    DIR *d = opendir("/sys/bus/usb/devices");
    if (!d) return -1;
    struct dirent *de;
    while ((de = readdir(d)) != NULL) {
        if (de->d_name[0] == '.' || strchr(de->d_name, ':') != NULL) continue;
        char dir[512], vid[32], pid[32], bus_s[32], dev_s[32];
        snprintf(dir, sizeof(dir), "/sys/bus/usb/devices/%s", de->d_name);
        if (read_sysfs_str(dir, "idVendor", vid, sizeof(vid)) != 0) continue;
        if (read_sysfs_str(dir, "idProduct", pid, sizeof(pid)) != 0) continue;
        if (strcasecmp(vid, TARGET_VID) == 0 && strcasecmp(pid, TARGET_PID) == 0) {
            if (read_sysfs_str(dir, "busnum", bus_s, sizeof(bus_s)) != 0) continue;
            if (read_sysfs_str(dir, "devnum", dev_s, sizeof(dev_s)) != 0) continue;
            *out_bus = atoi(bus_s);
            *out_dev = atoi(dev_s);
            snprintf(sys_path, sys_cap, "%s", dir);
            closedir(d);
            return 0;
        }
    }
    closedir(d);
    return -1;
}

static int ctrl_in(int fd, uint8_t bRequestType, uint8_t bRequest,
                   uint16_t wValue, uint16_t wIndex,
                   uint8_t *buf, uint16_t wLength, int *out_errno) {
    // Hard safety guard: strictly IN (device-to-host) control transfers only.
    assert((bRequestType & 0x80) == 0x80);
    struct usbdevfs_ctrltransfer ctrl = {
        .bRequestType = bRequestType,
        .bRequest = bRequest,
        .wValue = wValue,
        .wIndex = wIndex,
        .wLength = wLength,
        .timeout = 500,
        .data = buf,
    };
    int rc = ioctl(fd, USBDEVFS_CONTROL, &ctrl);
    if (rc < 0) {
        *out_errno = errno;
        return -1;
    }
    *out_errno = 0;
    return rc;
}

static int is_disconnect_err(int err) {
    return (err == ENODEV || err == ESHUTDOWN || err == EPROTO);
}

static void save_bin(const char *filename, const uint8_t *data, size_t len) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", g_out_dir, filename);
    FILE *f = fopen(path, "wb");
    if (!f) {
        log_msg("  [warn] failed to open %s for write: %s\n", path, strerror(errno));
        return;
    }
    size_t w = fwrite(data, 1, len, f);
    fclose(f);
    log_msg("  -> saved %zu bytes to %s\n", w, path);
}

static void decode_utf16le_desc(const uint8_t *buf, int len, char *out, size_t cap) {
    size_t j = 0;
    for (int i = 2; i + 1 < len && j + 1 < cap; i += 2) {
        uint16_t ch = (uint16_t)buf[i] | ((uint16_t)buf[i + 1] << 8);
        out[j++] = (ch >= 0x20 && ch < 0x7f) ? (char)ch : '?';
    }
    out[j] = '\0';
}

static void detach_and_claim(int fd, int iface, int *was_claimed) {
    struct usbdevfs_getdriver gd = {.interface = iface};
    if (ioctl(fd, USBDEVFS_GETDRIVER, &gd) == 0) {
        log_msg("[usb] IF%d has kernel driver '%s', disconnecting...\n", iface, gd.driver);
        struct usbdevfs_ioctl cmd = {.ifno = iface, .ioctl_code = USBDEVFS_DISCONNECT, .data = NULL};
        if (ioctl(fd, USBDEVFS_IOCTL, &cmd) < 0) {
            log_msg("[usb] IF%d disconnect err=%d (%s)\n", iface, errno, strerror(errno));
        }
    }
    if (ioctl(fd, USBDEVFS_CLAIMINTERFACE, &iface) == 0) {
        *was_claimed = 1;
        log_msg("[usb] Claimed IF%d\n", iface);
    } else {
        *was_claimed = 0;
        log_msg("[usb] Could not claim IF%d: errno=%d (%s)\n", iface, errno, strerror(errno));
    }
}

static void probe_a_descriptors_and_status(int fd, int *aborted) {
    log_msg("\n=== Probe A: Extended Descriptors & GET_STATUS ===\n");
    uint8_t buf[256];
    int err = 0, n = 0;

    // 1. Device, Config, DevQual, OtherSpeed, BOS
    const struct {
        const char *name;
        uint8_t desc_type;
        uint8_t idx;
        uint16_t wlen;
    } std_descs[] = {
        {"DEVICE", 0x01, 0, 18},
        {"CONFIG", 0x02, 0, 255},
        {"DEV_QUALIFIER", 0x06, 0, 10},
        {"OTHER_SPEED_CFG", 0x07, 0, 255},
        {"BOS", 0x0F, 0, 255},
    };
    for (size_t i = 0; i < sizeof(std_descs) / sizeof(std_descs[0]); i++) {
        memset(buf, 0, sizeof(buf));
        n = ctrl_in(fd, 0x80, 0x06,
                    (uint16_t)((std_descs[i].desc_type << 8) | std_descs[i].idx),
                    0x0000, buf, std_descs[i].wlen, &err);
        if (n >= 0) {
            log_msg("GET_DESCRIPTOR(%s): rc=%d bytes\n", std_descs[i].name, n);
            log_hex_ascii("  ", buf, n);
            if (strcmp(std_descs[i].name, "CONFIG") == 0) {
                save_bin("desc_config.bin", buf, (size_t)n);
            }
        } else {
            log_msg("GET_DESCRIPTOR(%s): ERR errno=%d (%s)\n",
                    std_descs[i].name, err, strerror(err));
            if (is_disconnect_err(err)) { *aborted = 1; return; }
        }
    }

    // 2. String descriptors 0..16 + 0xEE
    uint16_t langid = 0x0409;
    memset(buf, 0, sizeof(buf));
    n = ctrl_in(fd, 0x80, 0x06, 0x0300, 0x0000, buf, 255, &err);
    if (n >= 4) {
        langid = (uint16_t)buf[2] | ((uint16_t)buf[3] << 8);
        log_msg("STRING[0] (LANGIDs): rc=%d langid=0x%04x\n", n, langid);
        log_hex_ascii("  ", buf, n);
    } else {
        log_msg("STRING[0]: rc=%d errno=%d (%s)\n", n, err, strerror(err));
        if (n < 0 && is_disconnect_err(err)) { *aborted = 1; return; }
    }

    for (int idx = 1; idx <= 16; idx++) {
        memset(buf, 0, sizeof(buf));
        n = ctrl_in(fd, 0x80, 0x06, (uint16_t)(0x0300 | idx), langid, buf, 255, &err);
        if (n >= 0) {
            char decoded[256];
            decode_utf16le_desc(buf, n, decoded, sizeof(decoded));
            log_msg("STRING[%d]: rc=%d \"%s\"\n", idx, n, decoded);
            log_hex_ascii("  ", buf, n);
        } else {
            log_msg("STRING[%d]: ERR errno=%d (%s)\n", idx, err, strerror(err));
            if (is_disconnect_err(err)) { *aborted = 1; return; }
        }
    }

    memset(buf, 0, sizeof(buf));
    n = ctrl_in(fd, 0x80, 0x06, 0x03EE, 0x0000, buf, 255, &err);
    if (n >= 0) {
        char decoded[256];
        decode_utf16le_desc(buf, n, decoded, sizeof(decoded));
        log_msg("STRING[0xEE] (MS OS): rc=%d \"%s\"\n", n, decoded);
        log_hex_ascii("  ", buf, n);
    } else {
        log_msg("STRING[0xEE] (MS OS): ERR errno=%d (%s)\n", err, strerror(err));
        if (is_disconnect_err(err)) { *aborted = 1; return; }
    }

    // 3. DFU functional descriptor (0x21) via 0x80 and 0x81 on IF0/IF1
    for (uint16_t iface = 0; iface <= 1; iface++) {
        const uint8_t rtypes[2] = {0x80, 0x81};
        for (int r = 0; r < 2; r++) {
            memset(buf, 0, sizeof(buf));
            n = ctrl_in(fd, rtypes[r], 0x06, 0x2100, iface, buf, 64, &err);
            if (n >= 0) {
                log_msg("DFU_FUNC_DESC(rt=0x%02x, if=%u): rc=%d\n", rtypes[r], iface, n);
                log_hex_ascii("  ", buf, n);
            } else {
                log_msg("DFU_FUNC_DESC(rt=0x%02x, if=%u): ERR errno=%d (%s)\n",
                        rtypes[r], iface, err, strerror(err));
                if (is_disconnect_err(err)) { *aborted = 1; return; }
            }
        }
    }

    // 4. GET_STATUS on Device, IF0, IF1, EPs
    const struct {
        const char *label;
        uint8_t rt;
        uint16_t idx;
    } status_targets[] = {
        {"DEVICE", 0x80, 0x0000},
        {"IF0", 0x81, 0x0000},
        {"IF1", 0x81, 0x0001},
        {"EP_0x82", 0x82, 0x0082},
        {"EP_0x06", 0x82, 0x0006},
        {"EP_0x81", 0x82, 0x0081},
        {"EP_0x01", 0x82, 0x0001},
    };
    for (size_t i = 0; i < sizeof(status_targets) / sizeof(status_targets[0]); i++) {
        memset(buf, 0, 2);
        n = ctrl_in(fd, status_targets[i].rt, 0x00, 0x0000, status_targets[i].idx, buf, 2, &err);
        if (n >= 0) {
            uint16_t st = (n >= 2) ? (uint16_t)(buf[0] | (buf[1] << 8)) : buf[0];
            log_msg("GET_STATUS(%s): rc=%d val=0x%04x\n", status_targets[i].label, n, st);
        } else {
            log_msg("GET_STATUS(%s): ERR errno=%d (%s)\n",
                    status_targets[i].label, err, strerror(err));
            if (is_disconnect_err(err)) { *aborted = 1; return; }
        }
    }
}

static void probe_b_dfu_readonly(int fd, int *aborted) {
    log_msg("\n=== Probe B: DFU Read-Only Class Requests (0xA1) ===\n");
    uint8_t buf[64];
    int err = 0;
    const struct {
        const char *name;
        uint8_t req;
        uint16_t len;
    } reqs[] = {
        {"DFU_GETSTATUS", 0x03, 6},
        {"DFU_GETSTATE", 0x05, 1},
    };
    for (uint16_t iface = 0; iface <= 1; iface++) {
        for (size_t i = 0; i < sizeof(reqs) / sizeof(reqs[0]); i++) {
            memset(buf, 0, sizeof(buf));
            int n = ctrl_in(fd, 0xA1, reqs[i].req, 0x0000, iface, buf, reqs[i].len, &err);
            if (n >= 0) {
                log_msg("IF%u %s (0x%02x): rc=%d\n", iface, reqs[i].name, reqs[i].req, n);
                log_hex_ascii("  ", buf, n);
            } else {
                log_msg("IF%u %s (0x%02x): ERR errno=%d (%s)\n",
                        iface, reqs[i].name, reqs[i].req, err, strerror(err));
                if (is_disconnect_err(err)) { *aborted = 1; return; }
            }
        }
    }
}

static void try_sequential_vendor_dump(int fd, uint8_t rt, uint8_t req, uint16_t wIndex,
                                       uint32_t max_bytes, const uint8_t *first_block,
                                       int first_len, int *aborted) {
    if (first_len <= 0) return;
    size_t cap = max_bytes;
    uint8_t *dump = calloc(1, cap);
    if (!dump) return;

    size_t total = (size_t)first_len;
    if (total > cap) total = cap;
    memcpy(dump, first_block, total);

    uint8_t prev_blk[64];
    int prev_len = (first_len > 64) ? 64 : first_len;
    memcpy(prev_blk, first_block, (size_t)prev_len);
    int repeat_count = 0;
    const char *stop_reason = "reached_max";

    uint32_t chunk = (uint32_t)first_len;
    for (uint32_t addr = chunk; addr < max_bytes; addr += chunk) {
        uint8_t tmp[64];
        int err = 0;
        uint16_t req_len = (uint16_t)((max_bytes - addr < chunk) ? (max_bytes - addr) : chunk);
        int n = ctrl_in(fd, rt, req, (uint16_t)addr, wIndex, tmp, req_len, &err);
        if (n < 0) {
            stop_reason = strerror(err);
            log_msg("  [seq dump rt=0x%02x req=0x%02x] stopped at 0x%04x: errno=%d (%s)\n",
                    rt, req, addr, err, stop_reason);
            if (is_disconnect_err(err)) *aborted = 1;
            break;
        }
        if (n == 0) {
            stop_reason = "zero_len";
            break;
        }
        if (total + (size_t)n > cap) break;
        memcpy(dump + total, tmp, (size_t)n);
        total += (size_t)n;

        if (n == prev_len && memcmp(tmp, prev_blk, (size_t)n) == 0) {
            repeat_count++;
            if (repeat_count >= 16) {
                stop_reason = "16x_identical_block_repeat";
                log_msg("  [seq dump rt=0x%02x req=0x%02x] stopped at 0x%04x (%s)\n",
                        rt, req, addr, stop_reason);
                break;
            }
        } else {
            repeat_count = 0;
            prev_len = (n > 64) ? 64 : n;
            memcpy(prev_blk, tmp, (size_t)prev_len);
        }
    }

    char fname[64];
    snprintf(fname, sizeof(fname), "dump_rt%02x_req_%02x.bin", rt, req);
    log_msg("  [seq dump rt=0x%02x req=0x%02x] total=%zu bytes stop=%s\n",
            rt, req, total, stop_reason);
    save_bin(fname, dump, total);
    free(dump);
}

static void scan_vendor_range(int fd, uint8_t rt, uint16_t wIndex,
                              uint8_t start_req, uint8_t end_req, int *aborted) {
    uint8_t buf[64];
    int err = 0;
    for (int r = start_req; r <= end_req; r++) {
        uint8_t req = (uint8_t)r;
        memset(buf, 0, sizeof(buf));
        int n = ctrl_in(fd, rt, req, 0x0000, wIndex, buf, 64, &err);
        if (n >= 0) {
            log_msg("HIT rt=0x%02x bRequest=0x%02x wValue=0x0000 wIndex=0x%04x -> rc=%d bytes\n",
                    rt, req, wIndex, n);
            log_hex_ascii("  ", buf, n);
            if (rt == 0xC0 && (req == 0xA0 || req == 0xA2 || req == 0xA3 || req == 0xA9)) {
                uint32_t max_len = (req == 0xA0) ? 16384u : 65536u;
                try_sequential_vendor_dump(fd, rt, req, wIndex, max_len, buf, n, aborted);
                if (*aborted) return;
            }
        } else {
            log_msg("MISS rt=0x%02x bRequest=0x%02x wIndex=0x%04x -> errno=%d (%s)\n",
                    rt, req, wIndex, err, strerror(err));
            if (is_disconnect_err(err)) {
                log_msg("[ABORT] Disconnect error on rt=0x%02x req=0x%02x\n", rt, req);
                *aborted = 1;
                return;
            }
        }
    }
}

static void probe_c_vendor_reads(int fd, int *aborted) {
    log_msg("\n=== Probe C: Vendor IN Control Reads (0xC0 / 0xC1) ===\n");
    const uint8_t c0_ranges[][2] = {
        {0xA0, 0xAF},
        {0x00, 0x10},
        {0x80, 0x8F},
        {0xB0, 0xBF},
        {0xE0, 0xEF},
        {0xF0, 0xFF},
    };
    for (size_t i = 0; i < sizeof(c0_ranges) / sizeof(c0_ranges[0]); i++) {
        scan_vendor_range(fd, 0xC0, 0x0000, c0_ranges[i][0], c0_ranges[i][1], aborted);
        if (*aborted) return;
    }

    const uint8_t c1_ranges[][2] = {
        {0x00, 0x0F},
        {0x80, 0x8F},
    };
    for (size_t i = 0; i < sizeof(c1_ranges) / sizeof(c1_ranges[0]); i++) {
        scan_vendor_range(fd, 0xC1, 0x0000, c1_ranges[i][0], c1_ranges[i][1], aborted);
        if (*aborted) return;
    }
}

static void probe_d_if1_passive_bulk(int fd) {
    log_msg("\n=== Probe D: IF1 (iAP) Passive Bulk IN Read (EP 0x81) ===\n");
    uint8_t buf[64];
    memset(buf, 0, sizeof(buf));
    struct usbdevfs_bulktransfer bt = {
        .ep = 0x81,
        .len = sizeof(buf),
        .timeout = 300,
        .data = buf,
    };
    int rc = ioctl(fd, USBDEVFS_BULK, &bt);
    if (rc >= 0) {
        log_msg("IF1 EP 0x81 read: rc=%d bytes\n", rc);
        log_hex_ascii("  ", buf, rc);
        save_bin("bulk_if1.bin", buf, (size_t)rc);
    } else {
        log_msg("IF1 EP 0x81 read: errno=%d (%s)\n", errno, strerror(errno));
    }
}

static uint16_t read_u16_le(const uint8_t *p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static void probe_e_stream_health(int fd) {
    log_msg("\n=== Probe E: Post-Probe Video Streaming Health Check (IF0 Alt1) ===\n");
    struct usbdevfs_setinterface si = {.interface = 0, .altsetting = 1};
    if (ioctl(fd, USBDEVFS_SETINTERFACE, &si) < 0) {
        log_msg("SETINTERFACE(0, 1) failed: errno=%d (%s)\n", errno, strerror(errno));
        return;
    }
    unsigned int ep_in = 0x82, ep_out = 0x06;
    ioctl(fd, USBDEVFS_CLEAR_HALT, &ep_in);
    ioctl(fd, USBDEVFS_CLEAR_HALT, &ep_out);

    uint8_t *pkt = malloc(PKT_BUF_SIZE);
    uint8_t *frame = malloc(FRAME_PAYLOAD_BYTES);
    if (!pkt || !frame) {
        free(pkt);
        free(frame);
        return;
    }

    int frames_ok = 0;
    int pkt_idx = 0;
    uint8_t expected_b1 = 0;
    int attempts = 0;
    while (frames_ok < 3 && attempts < 120) {
        attempts++;
        struct usbdevfs_bulktransfer bt = {
            .ep = 0x82,
            .len = PKT_BUF_SIZE,
            .timeout = 1000,
            .data = pkt,
        };
        int rc = ioctl(fd, USBDEVFS_BULK, &bt);
        if (rc < 0) {
            log_msg("EP 0x82 bulk read err=%d (%s) at attempt %d\n",
                    errno, strerror(errno), attempts);
            if (is_disconnect_err(errno)) break;
            pkt_idx = 0;
            continue;
        }
        if (rc != VIDEO_PKT_LEN || pkt[0] != 0x0c || pkt[6] != 0x01) {
            pkt_idx = 0;
            continue;
        }
        uint8_t b1 = pkt[1];
        if (pkt_idx == 0) {
            if (b1 == 0x8c || b1 == 0x8d) {
                expected_b1 = b1;
                memcpy(frame, pkt + VIDEO_HDR_LEN, VIDEO_PKT_LEN - VIDEO_HDR_LEN);
                pkt_idx = 1;
            }
            continue;
        } else if (pkt_idx < PKTS_PER_FRAME - 1) {
            if (b1 == expected_b1) {
                size_t off = (size_t)pkt_idx * (VIDEO_PKT_LEN - VIDEO_HDR_LEN);
                memcpy(frame + off, pkt + VIDEO_HDR_LEN, VIDEO_PKT_LEN - VIDEO_HDR_LEN);
                pkt_idx++;
            } else {
                pkt_idx = 0;
                if (b1 == 0x8c || b1 == 0x8d) {
                    expected_b1 = b1;
                    memcpy(frame, pkt + VIDEO_HDR_LEN, VIDEO_PKT_LEN - VIDEO_HDR_LEN);
                    pkt_idx = 1;
                }
            }
            continue;
        }
        // pkt_idx == 6 (EOF packet)
        uint8_t expected_end = (expected_b1 == 0x8c) ? 0x8e : 0x8f;
        if (b1 == expected_end) {
            size_t off = 6u * (VIDEO_PKT_LEN - VIDEO_HDR_LEN);
            memcpy(frame + off, pkt + VIDEO_HDR_LEN, VIDEO_PKT_LEN - VIDEO_HDR_LEN);
            frames_ok++;
            pkt_idx = 0;
            const uint8_t *r192 = frame + 192 * 512;
            const uint8_t *r193 = frame + 193 * 512;
            const uint8_t *r194 = frame + 194 * 512;
            uint16_t scene_mean = read_u16_le(r192 + 0);
            uint16_t fpa_raw = read_u16_le(r192 + 2);
            uint16_t shut_avg = read_u16_le(r193 + 0);
            uint16_t shut_raw = read_u16_le(r193 + 2);
            uint16_t fcnt = read_u16_le(r194 + 0);
            log_msg("Frame %d OK (FID=0x%02x->0x%02x): r192[0]=%u (scene_mean) r192[1]=%u (FPA_raw) "
                    "r193[0]=%u (shutAvg) r193[1]=%u (shut_raw) r194[0]=%u\n",
                    frames_ok, expected_b1, expected_end, scene_mean, fpa_raw, shut_avg, shut_raw, fcnt);
            if (frames_ok == 1) {
                save_bin("health_frame0.bin", frame, FRAME_PAYLOAD_BYTES);
            }
        } else {
            pkt_idx = 0;
            if (b1 == 0x8c || b1 == 0x8d) {
                expected_b1 = b1;
                memcpy(frame, pkt + VIDEO_HDR_LEN, VIDEO_PKT_LEN - VIDEO_HDR_LEN);
                pkt_idx = 1;
            }
        }
    }
    log_msg("Streaming health summary: captured %d/3 clean frames in %d reads\n",
            frames_ok, attempts);

    free(pkt);
    free(frame);

    si.altsetting = 0;
    if (ioctl(fd, USBDEVFS_SETINTERFACE, &si) < 0) {
        log_msg("SETINTERFACE(0, 0) restore warn: errno=%d (%s)\n", errno, strerror(errno));
    }
}

int main(int argc, char **argv) {
    if (argc > 1 && argv[1][0] != '\0') {
        snprintf(g_out_dir, sizeof(g_out_dir), "%s", argv[1]);
    }
    mkdir(g_out_dir, 0755);

    char log_path[512];
    snprintf(log_path, sizeof(log_path), "%s/fw_probe.log", g_out_dir);
    g_log = fopen(log_path, "w");
    if (!g_log) {
        fprintf(stderr, "Failed to open log %s: %s\n", log_path, strerror(errno));
        return 1;
    }

    int bus = -1, dev = -1;
    char sys_path[512];
    if (find_target_device(&bus, &dev, sys_path, sizeof(sys_path)) != 0) {
        log_msg("[error] USB device %s:%s not found in /sys/bus/usb/devices\n",
                TARGET_VID, TARGET_PID);
        fclose(g_log);
        return 2;
    }

    char speed[32] = "?", version[32] = "?", bcd[32] = "?";
    read_sysfs_str(sys_path, "speed", speed, sizeof(speed));
    read_sysfs_str(sys_path, "version", version, sizeof(version));
    read_sysfs_str(sys_path, "bcdDevice", bcd, sizeof(bcd));

    char dev_path[64];
    snprintf(dev_path, sizeof(dev_path), "/dev/bus/usb/%03d/%03d", bus, dev);
    log_msg("Found %s:%s at %s (%s) speed=%s Mbps usb=%s bcdDevice=%s\n",
            TARGET_VID, TARGET_PID, dev_path, sys_path, speed, version, bcd);

    int fd = open(dev_path, O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        log_msg("[error] open(%s) failed: errno=%d (%s)\n", dev_path, errno, strerror(errno));
        fclose(g_log);
        return 3;
    }

    int claimed0 = 0, claimed1 = 0, aborted = 0;
    detach_and_claim(fd, 0, &claimed0);
    detach_and_claim(fd, 1, &claimed1);

    probe_a_descriptors_and_status(fd, &aborted);
    if (!aborted) probe_b_dfu_readonly(fd, &aborted);
    if (!aborted) probe_c_vendor_reads(fd, &aborted);
    if (!aborted) probe_d_if1_passive_bulk(fd);
    if (!aborted) {
        probe_e_stream_health(fd);
    } else {
        log_msg("\n[ABORTED] Device disconnected/stalled fatally during probe.\n");
    }

    if (claimed1) {
        int i = 1;
        ioctl(fd, USBDEVFS_RELEASEINTERFACE, &i);
    }
    if (claimed0) {
        int i = 0;
        ioctl(fd, USBDEVFS_RELEASEINTERFACE, &i);
    }
    close(fd);
    fclose(g_log);
    return aborted ? 4 : 0;
}
