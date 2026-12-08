#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/usbdevice_fs.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define TARGET_VID "04b4"
#define TARGET_PID "000a"
#define IFACE_NUM 0
#define ALT_SETTING 1
#define EP_IN 0x82
#define EP_OUT 0x06

#define PKT_BUF_SIZE 16384
#define VIDEO_PKT_LEN 14348
#define PACKETS_PER_FRAME 7
#define FRAME_LEN (VIDEO_PKT_LEN * PACKETS_PER_FRAME) /* 100436 */
#define K_PKT_COUNT 192
#define K_HEADER_SIZE 12
#define K_DATA_SIZE 512

static uint64_t monotonic_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static int read_sysfs_str(const char *path, char *buf, size_t sz) {
    FILE *f = fopen(path, "r");
    if (!f) return -1;
    if (!fgets(buf, (int)sz, f)) {
        fclose(f);
        return -1;
    }
    fclose(f);
    size_t len = strlen(buf);
    while (len > 0 && (buf[len - 1] == '\n' || buf[len - 1] == '\r')) {
        buf[--len] = '\0';
    }
    return 0;
}

static int find_rt256_device(char *sysfs_dir, size_t sysfs_sz, char *usb_dev_path, size_t dev_sz) {
    DIR *d = opendir("/sys/bus/usb/devices");
    if (!d) {
        perror("opendir /sys/bus/usb/devices");
        return -1;
    }
    struct dirent *ent;
    int found = -1;
    while ((ent = readdir(d)) != NULL) {
        if (ent->d_name[0] == '.' || strchr(ent->d_name, ':') != NULL) continue;
        char vpath[512], ppath[512], vid[32], pid[32];
        snprintf(vpath, sizeof(vpath), "/sys/bus/usb/devices/%s/idVendor", ent->d_name);
        snprintf(ppath, sizeof(ppath), "/sys/bus/usb/devices/%s/idProduct", ent->d_name);
        if (read_sysfs_str(vpath, vid, sizeof(vid)) == 0 &&
            read_sysfs_str(ppath, pid, sizeof(pid)) == 0) {
            if (strcasecmp(vid, TARGET_VID) == 0 && strcasecmp(pid, TARGET_PID) == 0) {
                char bpath[512], dpath[512], bus_s[32], dev_s[32];
                snprintf(bpath, sizeof(bpath), "/sys/bus/usb/devices/%s/busnum", ent->d_name);
                snprintf(dpath, sizeof(dpath), "/sys/bus/usb/devices/%s/devnum", ent->d_name);
                if (read_sysfs_str(bpath, bus_s, sizeof(bus_s)) == 0 &&
                    read_sysfs_str(dpath, dev_s, sizeof(dev_s)) == 0) {
                    int bus = atoi(bus_s);
                    int dev = atoi(dev_s);
                    snprintf(sysfs_dir, sysfs_sz, "/sys/bus/usb/devices/%s", ent->d_name);
                    snprintf(usb_dev_path, dev_sz, "/dev/bus/usb/%03d/%03d", bus, dev);
                    found = 0;
                    break;
                }
            }
        }
    }
    closedir(d);
    return found;
}

static void print_hex(FILE *out, const uint8_t *buf, size_t n) {
    for (size_t i = 0; i < n; i++) {
        fprintf(out, "%02x%s", buf[i], (i + 1 < n) ? " " : "");
    }
}

static int ctrl_get_descriptor(int fd, uint8_t desc_type, uint8_t desc_idx, uint16_t lang, uint8_t *buf, uint16_t len) {
    struct usbdevfs_ctrltransfer ct;
    memset(&ct, 0, sizeof(ct));
    ct.bRequestType = 0x80; /* IN | STANDARD | DEVICE */
    ct.bRequest = 0x06;     /* GET_DESCRIPTOR */
    ct.wValue = (uint16_t)((desc_type << 8) | desc_idx);
    ct.wIndex = lang;
    ct.wLength = len;
    ct.timeout = 1000;
    ct.data = buf;
    return ioctl(fd, USBDEVFS_CONTROL, &ct);
}

static void decode_usb_string(const uint8_t *raw, int raw_len, char *out, size_t out_sz) {
    if (raw_len < 2) {
        snprintf(out, out_sz, "<short len=%d>", raw_len);
        return;
    }
    int pos = 0;
    for (int i = 2; i + 1 < raw_len && i < raw[0]; i += 2) {
        uint16_t ch = (uint16_t)(raw[i] | (raw[i + 1] << 8));
        if (pos + 2 < (int)out_sz) {
            out[pos++] = (ch >= 0x20 && ch < 0x7f) ? (char)ch : '?';
        }
    }
    out[pos] = '\0';
}

static void dump_descriptors(int fd, const char *sysfs_dir, FILE *logf) {
    uint8_t buf[512];
    char desc_path[512];
    snprintf(desc_path, sizeof(desc_path), "%s/descriptors", sysfs_dir);
    int dfd = open(desc_path, O_RDONLY);
    if (dfd >= 0) {
        ssize_t n = read(dfd, buf, sizeof(buf));
        close(dfd);
        if (n > 0) {
            fprintf(logf, "sysfs_descriptors (%zd bytes): ", n);
            print_hex(logf, buf, (size_t)n);
            fprintf(logf, "\n");
        }
    }

    int r = ctrl_get_descriptor(fd, 0x01, 0, 0, buf, 18);
    if (r >= 0) {
        fprintf(logf, "device_descriptor (%d bytes): ", r);
        print_hex(logf, buf, (size_t)r);
        fprintf(logf, "\n  bcdUSB=0x%04x vid=0x%04x pid=0x%04x bcdDevice=0x%04x iMfr=%u iProd=%u iSer=%u bNumCfg=%u\n",
                buf[2] | (buf[3] << 8), buf[8] | (buf[9] << 8), buf[10] | (buf[11] << 8),
                buf[12] | (buf[13] << 8), buf[14], buf[15], buf[16], buf[17]);
    } else {
        fprintf(logf, "device_descriptor failed: %s\n", strerror(errno));
    }

    r = ctrl_get_descriptor(fd, 0x02, 0, 0, buf, sizeof(buf));
    if (r >= 0) {
        fprintf(logf, "config_descriptor (%d bytes): ", r);
        print_hex(logf, buf, (size_t)r);
        fprintf(logf, "\n");
    }

    r = ctrl_get_descriptor(fd, 0x03, 0, 0, buf, sizeof(buf));
    uint16_t lang = 0x0409;
    if (r >= 4) {
        lang = (uint16_t)(buf[2] | (buf[3] << 8));
        fprintf(logf, "string[0] langid=0x%04x (%d bytes)\n", lang, r);
    }
    for (uint8_t idx = 1; idx <= 8; idx++) {
        r = ctrl_get_descriptor(fd, 0x03, idx, lang, buf, sizeof(buf));
        if (r >= 2) {
            char s[256];
            decode_usb_string(buf, r, s, sizeof(s));
            fprintf(logf, "string[%u]=\"%s\"\n", idx, s);
        }
    }

    r = ctrl_get_descriptor(fd, 0x0F, 0, 0, buf, sizeof(buf));
    if (r >= 0) {
        fprintf(logf, "bos_descriptor (%d bytes): ", r);
        print_hex(logf, buf, (size_t)r);
        fprintf(logf, "\n");
    } else {
        fprintf(logf, "bos_descriptor: unavailable (%s)\n", strerror(errno));
    }
}

static int bulk_write_cmd(int fd, uint16_t cmd, FILE *logf) {
    uint8_t payload[2] = {(uint8_t)((cmd >> 8) & 0xff), (uint8_t)(cmd & 0xff)};
    struct usbdevfs_bulktransfer bt;
    memset(&bt, 0, sizeof(bt));
    bt.ep = EP_OUT;
    bt.len = sizeof(payload);
    bt.timeout = 1000;
    bt.data = payload;
    int r = ioctl(fd, USBDEVFS_BULK, &bt);
    fprintf(logf, "CMD 0x%04x ([%02x %02x]) @ %llu ns -> ret=%d%s%s\n",
            cmd, payload[0], payload[1], (unsigned long long)monotonic_ns(), r,
            (r < 0) ? " err=" : "", (r < 0) ? strerror(errno) : "");
    return r;
}

static int bulk_read_pkt(int fd, uint8_t *buf, unsigned int timeout_ms) {
    struct usbdevfs_bulktransfer bt;
    memset(&bt, 0, sizeof(bt));
    bt.ep = EP_IN;
    bt.len = PKT_BUF_SIZE;
    bt.timeout = timeout_ms;
    bt.data = buf;
    return ioctl(fd, USBDEVFS_BULK, &bt);
}

static int capture_frames(int fd, const char *bin_path, const char *csv_path, int target_frames,
                          int log_first_n, int *out_timeouts, FILE *logf) {
    FILE *bf = fopen(bin_path, "wb");
    if (!bf) {
        perror("fopen bin");
        return -1;
    }
    FILE *cf = csv_path ? fopen(csv_path, "w") : NULL;
    if (cf) {
        fprintf(cf, "frame_idx,t_start_ns,t_end_ns,inter_frame_ms,frame_byte1_pair,drop_events_before_frame\n");
    }

    uint8_t *pkt = malloc(PKT_BUF_SIZE);
    uint8_t *frame = malloc(FRAME_LEN);
    if (!pkt || !frame) {
        fclose(bf);
        if (cf) fclose(cf);
        free(pkt);
        free(frame);
        return -1;
    }

    int frames_done = 0;
    int pkt_idx = 0;
    uint8_t expected_b1 = 0;
    uint64_t t_frame_start = 0;
    uint64_t prev_frame_end = 0;
    int drop_events = 0;
    int timeouts = 0;
    int max_iters = target_frames * PACKETS_PER_FRAME + 400;

    for (int it = 0; it < max_iters && frames_done < target_frames; it++) {
        int n = bulk_read_pkt(fd, pkt, 500);
        uint64_t now = monotonic_ns();
        if (n < 0) {
            if (errno == ETIMEDOUT || errno == EAGAIN) {
                timeouts++;
                drop_events++;
                pkt_idx = 0;
                continue;
            }
            fprintf(logf, "capture(%s) bulk_read error @ it=%d: %s\n", bin_path, it, strerror(errno));
            break;
        }
        if (n != VIDEO_PKT_LEN || pkt[0] != 0x0c || pkt[6] != 0x01) {
            fprintf(logf, "capture(%s) unexpected pkt len=%d hdr=", bin_path, n);
            print_hex(logf, pkt, (size_t)(n < 16 ? n : 16));
            fprintf(logf, "\n");
            drop_events++;
            pkt_idx = 0;
            continue;
        }

        uint8_t b1 = pkt[1];
        if (pkt_idx == 0) {
            if (b1 == 0x8c || b1 == 0x8d) {
                expected_b1 = b1;
                t_frame_start = now;
                memcpy(frame, pkt, VIDEO_PKT_LEN);
                pkt_idx = 1;
            } else {
                drop_events++;
            }
        } else if (pkt_idx < PACKETS_PER_FRAME - 1) {
            if (b1 == expected_b1) {
                memcpy(frame + pkt_idx * VIDEO_PKT_LEN, pkt, VIDEO_PKT_LEN);
                pkt_idx++;
            } else {
                drop_events++;
                pkt_idx = 0;
                if (b1 == 0x8c || b1 == 0x8d) {
                    expected_b1 = b1;
                    t_frame_start = now;
                    memcpy(frame, pkt, VIDEO_PKT_LEN);
                    pkt_idx = 1;
                }
            }
        } else { /* pkt_idx == 6 */
            uint8_t expected_end = (expected_b1 == 0x8c) ? 0x8e : 0x8f;
            if (b1 == expected_end) {
                memcpy(frame + 6 * VIDEO_PKT_LEN, pkt, VIDEO_PKT_LEN);
                fwrite(frame, 1, FRAME_LEN, bf);
                double dt_ms = prev_frame_end ? (double)(now - prev_frame_end) / 1e6 : 0.0;
                if (cf) {
                    fprintf(cf, "%d,%llu,%llu,%.3f,0x%02x_0x%02x,%d\n",
                            frames_done, (unsigned long long)t_frame_start,
                            (unsigned long long)now, dt_ms, expected_b1, expected_end, drop_events);
                }
                if (frames_done < log_first_n) {
                    fprintf(logf, "  frame[%d] dt=%.3f ms b1=0x%02x->0x%02x pkt0_hdr=",
                            frames_done, dt_ms, expected_b1, expected_end);
                    print_hex(logf, frame, 16);
                    fprintf(logf, " pkt6_hdr=");
                    print_hex(logf, frame + 6 * VIDEO_PKT_LEN, 16);
                    fprintf(logf, "\n");
                }
                prev_frame_end = now;
                frames_done++;
                pkt_idx = 0;
                drop_events = 0;
            } else {
                drop_events++;
                pkt_idx = 0;
                if (b1 == 0x8c || b1 == 0x8d) {
                    expected_b1 = b1;
                    t_frame_start = now;
                    memcpy(frame, pkt, VIDEO_PKT_LEN);
                    pkt_idx = 1;
                }
            }
        }
    }

    if (out_timeouts) *out_timeouts = timeouts;
    fclose(bf);
    if (cf) fclose(cf);
    free(pkt);
    free(frame);
    return frames_done;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "Usage: %s <output_dir> [--range-check]\n", argv[0]);
        return 2;
    }
    const char *out_dir = argv[1];
    int range_check_only = (argc >= 3 && strcmp(argv[2], "--range-check") == 0);
    mkdir(out_dir, 0755);

    char log_path[512];
    snprintf(log_path, sizeof(log_path), "%s/%s", out_dir, range_check_only ? "range_check.log" : "probe.log");
    FILE *logf = fopen(log_path, "w");
    if (!logf) {
        perror("fopen probe.log");
        return 1;
    }

    char sysfs_dir[512], dev_path[256];
    if (find_rt256_device(sysfs_dir, sizeof(sysfs_dir), dev_path, sizeof(dev_path)) != 0) {
        fprintf(stderr, "ERROR: 04b4:000a not found\n");
        fclose(logf);
        return 1;
    }
    fprintf(logf, "Found device: sysfs=%s dev=%s\n", sysfs_dir, dev_path);
    printf("Found device: sysfs=%s dev=%s\n", sysfs_dir, dev_path);

    int fd = open(dev_path, O_RDWR);
    if (fd < 0) {
        perror("open usb dev");
        fclose(logf);
        return 1;
    }

    dump_descriptors(fd, sysfs_dir, logf);

    struct usbdevfs_getdriver gd;
    memset(&gd, 0, sizeof(gd));
    gd.interface = IFACE_NUM;
    if (ioctl(fd, USBDEVFS_GETDRIVER, &gd) == 0) {
        fprintf(logf, "IF%d kernel driver attached: %s -> detaching\n", IFACE_NUM, gd.driver);
        struct usbdevfs_ioctl dio;
        dio.ifno = IFACE_NUM;
        dio.ioctl_code = USBDEVFS_DISCONNECT;
        dio.data = NULL;
        ioctl(fd, USBDEVFS_IOCTL, &dio);
    } else {
        fprintf(logf, "IF%d no kernel driver attached (errno=%d)\n", IFACE_NUM, errno);
    }

    unsigned int iface = IFACE_NUM;
    if (ioctl(fd, USBDEVFS_CLAIMINTERFACE, &iface) != 0) {
        perror("USBDEVFS_CLAIMINTERFACE");
        close(fd);
        fclose(logf);
        return 1;
    }

    struct usbdevfs_setinterface si = { .interface = IFACE_NUM, .altsetting = ALT_SETTING };
    if (ioctl(fd, USBDEVFS_SETINTERFACE, &si) != 0) {
        perror("USBDEVFS_SETINTERFACE");
        ioctl(fd, USBDEVFS_RELEASEINTERFACE, &iface);
        close(fd);
        fclose(logf);
        return 1;
    }

    unsigned int ep_in = EP_IN;
    unsigned int ep_out = EP_OUT;
    ioctl(fd, USBDEVFS_CLEAR_HALT, &ep_in);
    ioctl(fd, USBDEVFS_CLEAR_HALT, &ep_out);

    uint8_t *pkt = malloc(PKT_BUF_SIZE);
    if (!pkt) return 1;

    if (range_check_only) {
        char p1[512], p2[512];
        int to = 0;
        fprintf(logf, "\n=== Range check: current state before commands ===\n");
        snprintf(p1, sizeof(p1), "%s/range_before.bin", out_dir);
        capture_frames(fd, p1, NULL, 5, 2, &to, logf);

        fprintf(logf, "\n=== Send 0x8021 (400C) and monitor 60 frames (~2.4s) + 0x8000 ===\n");
        bulk_write_cmd(fd, 0x8021, logf);
        snprintf(p1, sizeof(p1), "%s/range400_60.bin", out_dir);
        capture_frames(fd, p1, NULL, 60, 2, &to, logf);

        fprintf(logf, "\n=== Send 0x8020 (120C) and monitor 80 frames (~3.2s) + 0x8000 ===\n");
        bulk_write_cmd(fd, 0x8020, logf);
        snprintf(p2, sizeof(p2), "%s/range120_80.bin", out_dir);
        capture_frames(fd, p2, NULL, 80, 2, &to, logf);

        fprintf(logf, "\n=== Send 0x8000 shutter + 35 frames ===\n");
        bulk_write_cmd(fd, 0x8000, logf);
        snprintf(p1, sizeof(p1), "%s/range120_postshutter.bin", out_dir);
        capture_frames(fd, p1, NULL, 35, 2, &to, logf);

        si.altsetting = 0;
        ioctl(fd, USBDEVFS_SETINTERFACE, &si);
        ioctl(fd, USBDEVFS_RELEASEINTERFACE, &iface);
        close(fd);
        free(pkt);
        fclose(logf);
        printf("Range check complete.\n");
        return 0;
    }

    /* 1. Drain initial IN packets */
    fprintf(logf, "\n=== Initial IN drain (up to 10 pkts) ===\n");
    for (int i = 0; i < 10; i++) {
        int n = bulk_read_pkt(fd, pkt, 300);
        fprintf(logf, "  drain[%d]: len=%d", i, n);
        if (n > 0) {
            fprintf(logf, " hdr=");
            print_hex(logf, pkt, (size_t)(n < 16 ? n : 16));
        } else {
            fprintf(logf, " err=%s", strerror(errno));
        }
        fprintf(logf, "\n");
        if (n < 0) break;
    }

    /* 2. Fetch K-table (0x8081) */
    fprintf(logf, "\n=== K-table fetch (0x8081) ===\n");
    char k_path[512], khdr_path[512];
    snprintf(k_path, sizeof(k_path), "%s/k_table.bin", out_dir);
    snprintf(khdr_path, sizeof(khdr_path), "%s/k_headers.txt", out_dir);
    FILE *kf = fopen(k_path, "wb");
    FILE *khf = fopen(khdr_path, "w");
    int k_count = 0, non_k = 0, cmd_retries = 0;
    bulk_write_cmd(fd, 0x8081, logf);

    for (int it = 0; it < 1200 && k_count < K_PKT_COUNT; it++) {
        int n = bulk_read_pkt(fd, pkt, 500);
        if (n < 0) {
            if ((errno == ETIMEDOUT || errno == EAGAIN) && cmd_retries == 0) {
                fprintf(logf, "  K timeout @ k_count=%d, retrying 0x8081 once\n", k_count);
                k_count = 0;
                fseek(kf, 0, SEEK_SET);
                ftruncate(fileno(kf), 0);
                bulk_write_cmd(fd, 0x8081, logf);
                cmd_retries++;
                continue;
            }
            fprintf(logf, "  K read err @ it=%d: %s\n", it, strerror(errno));
            break;
        }
        if (n >= K_HEADER_SIZE + K_DATA_SIZE && pkt[6] == 2) {
            fwrite(pkt + K_HEADER_SIZE, 1, K_DATA_SIZE, kf);
            if (khf) {
                int extra_nz = 0;
                for (int j = K_HEADER_SIZE + K_DATA_SIZE; j < n; j++) {
                    if (pkt[j] != 0) extra_nz++;
                }
                fprintf(khf, "k[%3d] len=%d extra_nz=%d hdr=", k_count, n, extra_nz);
                print_hex(khf, pkt, 16);
                fprintf(khf, "\n");
            }
            k_count++;
        } else {
            non_k++;
            if (non_k <= 10) {
                fprintf(logf, "  interleaved non-K pkt len=%d hdr=", n);
                print_hex(logf, pkt, (size_t)(n < 16 ? n : 16));
                fprintf(logf, "\n");
            }
        }
    }
    fclose(kf);
    if (khf) fclose(khf);
    fprintf(logf, "K-table result: k_count=%d non_k=%d retries=%d\n", k_count, non_k, cmd_retries);
    printf("K-table collected: %d packets (non_k=%d)\n", k_count, non_k);

    /* 3. Capture 100 streaming frames */
    fprintf(logf, "\n=== Streaming 100 frames ===\n");
    char s_bin[512], s_csv[512];
    snprintf(s_bin, sizeof(s_bin), "%s/stream_100.bin", out_dir);
    snprintf(s_csv, sizeof(s_csv), "%s/stream_100_timing.csv", out_dir);
    int to_100 = 0;
    int got_100 = capture_frames(fd, s_bin, s_csv, 100, 3, &to_100, logf);
    fprintf(logf, "Stream 100 result: got=%d timeouts=%d\n", got_100, to_100);
    printf("Stream 100 frames: %d (timeouts=%d)\n", got_100, to_100);

    /* 4. Shutter / NUC (0x8000) + 35 frames */
    fprintf(logf, "\n=== Shutter 0x8000 + 35 frames ===\n");
    bulk_write_cmd(fd, 0x8000, logf);
    char sh_bin[512], sh_csv[512];
    snprintf(sh_bin, sizeof(sh_bin), "%s/shutter_35.bin", out_dir);
    snprintf(sh_csv, sizeof(sh_csv), "%s/shutter_35_timing.csv", out_dir);
    int to_sh = 0;
    int got_sh = capture_frames(fd, sh_bin, sh_csv, 35, 3, &to_sh, logf);
    fprintf(logf, "Shutter 35 result: got=%d timeouts=%d\n", got_sh, to_sh);
    printf("Shutter 35 frames: %d (timeouts=%d)\n", got_sh, to_sh);

    /* 5. High-temp range 400 (0x8021) + 25 frames, then restore 120 (0x8020) + 25 frames + shutter 0x8000 */
    fprintf(logf, "\n=== Range 400 (0x8021) + 25 frames ===\n");
    bulk_write_cmd(fd, 0x8021, logf);
    usleep(200000);
    char r400_bin[512], r400_csv[512];
    snprintf(r400_bin, sizeof(r400_bin), "%s/range400_20.bin", out_dir);
    snprintf(r400_csv, sizeof(r400_csv), "%s/range400_20_timing.csv", out_dir);
    int to_400 = 0;
    int got_400 = capture_frames(fd, r400_bin, r400_csv, 20, 3, &to_400, logf);
    fprintf(logf, "Range 400 result: got=%d timeouts=%d\n", got_400, to_400);
    printf("Range 400 frames: %d\n", got_400);

    fprintf(logf, "\n=== Restore Range 120 (0x8020) + 20 frames ===\n");
    bulk_write_cmd(fd, 0x8020, logf);
    usleep(200000);
    char r120_bin[512], r120_csv[512];
    snprintf(r120_bin, sizeof(r120_bin), "%s/range120_20.bin", out_dir);
    snprintf(r120_csv, sizeof(r120_csv), "%s/range120_20_timing.csv", out_dir);
    int to_120 = 0;
    int got_120 = capture_frames(fd, r120_bin, r120_csv, 20, 3, &to_120, logf);
    fprintf(logf, "Range 120 result: got=%d timeouts=%d\n", got_120, to_120);
    printf("Range 120 frames: %d\n", got_120);

    fprintf(logf, "\n=== Clean shutter restore (0x8000) ===\n");
    bulk_write_cmd(fd, 0x8000, logf);
    usleep(400000);

    /* Release IF0 cleanly */
    si.altsetting = 0;
    ioctl(fd, USBDEVFS_SETINTERFACE, &si);
    ioctl(fd, USBDEVFS_RELEASEINTERFACE, &iface);
    close(fd);
    free(pkt);
    fclose(logf);
    printf("Probe complete.\n");
    return 0;
}
