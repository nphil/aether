/**
 * Root-invoked minimal helper binary (packaged as libthermal_usbfd.so in nativeLibraryDir).
 *
 * Usage (via su):
 *   libthermal_usbfd.so <abstract_socket_name> <usbfs_path_or_auto>
 *
 * Scans /dev/bus/usb/BBB/DDD for USB VID=0x04b4 PID=0x000a (Revasri R-T256), opens O_RDWR,
 * passes the live usbfs file descriptor to the app process over SCM_RIGHTS, and exits.
 */

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

static int is_rt256_fd(int fd) {
    uint8_t desc[18];
    if (pread(fd, desc, sizeof(desc), 0) != sizeof(desc)) return 0;
    if (desc[0] != 18 || desc[1] != 1) return 0;
    uint16_t vid = (uint16_t)desc[8] | ((uint16_t)desc[9] << 8);
    uint16_t pid = (uint16_t)desc[10] | ((uint16_t)desc[11] << 8);
    return (vid == 0x04B4 && pid == 0x000A);
}

static int find_and_open_rt256(char* matched_path, size_t path_cap) {
    const char* root = "/dev/bus/usb";
    DIR* bus_dir = opendir(root);
    if (!bus_dir) return -1;

    struct dirent* bus_ent;
    while ((bus_ent = readdir(bus_dir)) != NULL) {
        if (bus_ent->d_name[0] == '.') continue;
        char bus_path[128];
        snprintf(bus_path, sizeof(bus_path), "%s/%s", root, bus_ent->d_name);
        DIR* dev_dir = opendir(bus_path);
        if (!dev_dir) continue;

        struct dirent* dev_ent;
        while ((dev_ent = readdir(dev_dir)) != NULL) {
            if (dev_ent->d_name[0] == '.') continue;
            char dev_path[256];
            snprintf(dev_path, sizeof(dev_path), "%s/%s", bus_path, dev_ent->d_name);
            int fd = open(dev_path, O_RDWR | O_CLOEXEC);
            if (fd < 0) continue;
            if (is_rt256_fd(fd)) {
                snprintf(matched_path, path_cap, "%s", dev_path);
                closedir(dev_dir);
                closedir(bus_dir);
                return fd;
            }
            close(fd);
        }
        closedir(dev_dir);
    }
    closedir(bus_dir);
    return -1;
}

int main(int argc, char** argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s <abstract_socket> [dev_path]\n", argv[0]);
        return 2;
    }

    const char* sock_name = argv[1];
    char dev_path[256] = {0};
    int usb_fd = -1;

    if (argc >= 3 && strcmp(argv[2], "auto") != 0 && strncmp(argv[2], "/dev/bus/usb/", 13) == 0) {
        int fd = open(argv[2], O_RDWR | O_CLOEXEC);
        if (fd >= 0 && is_rt256_fd(fd)) {
            usb_fd = fd;
            snprintf(dev_path, sizeof(dev_path), "%s", argv[2]);
        } else if (fd >= 0) {
            close(fd);
        }
    }
    if (usb_fd < 0) {
        usb_fd = find_and_open_rt256(dev_path, sizeof(dev_path));
    }
    if (usb_fd < 0) {
        fprintf(stderr, "no R-T256 (04b4:000a) found\n");
        return 3;
    }

    int sfd = socket(AF_UNIX, SOCK_SEQPACKET, 0);
    if (sfd < 0) {
        close(usb_fd);
        return 4;
    }

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    size_t nlen = strlen(sock_name);
    if (nlen >= sizeof(addr.sun_path) - 1) nlen = sizeof(addr.sun_path) - 2;
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, sock_name, nlen);
    socklen_t alen = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + nlen);

    if (connect(sfd, (struct sockaddr*)&addr, alen) < 0) {
        perror("connect");
        close(sfd);
        close(usb_fd);
        return 5;
    }

    struct msghdr msg;
    memset(&msg, 0, sizeof(msg));
    struct iovec iov;
    iov.iov_base = dev_path;
    iov.iov_len = strlen(dev_path) + 1;
    msg.msg_iov = &iov;
    msg.msg_iovlen = 1;

    union {
        char buf[CMSG_SPACE(sizeof(int))];
        struct cmsghdr align;
    } cmsg_u;
    memset(&cmsg_u, 0, sizeof(cmsg_u));
    msg.msg_control = cmsg_u.buf;
    msg.msg_controllen = sizeof(cmsg_u.buf);

    struct cmsghdr* cm = CMSG_FIRSTHDR(&msg);
    cm->cmsg_level = SOL_SOCKET;
    cm->cmsg_type = SCM_RIGHTS;
    cm->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(cm), &usb_fd, sizeof(int));

    ssize_t sent = sendmsg(sfd, &msg, 0);
    close(sfd);
    close(usb_fd);
    return (sent > 0) ? 0 : 6;
}
