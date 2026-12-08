#include "usb_usbfs.h"

#include <android/log.h>
#include <cerrno>
#include <cstring>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <pthread.h>
#include <sched.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>
#include <array>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "ThermalUsb", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "ThermalUsb", __VA_ARGS__)

namespace thermalcore {

namespace {

inline uint64_t nowNs() {
    struct timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<uint64_t>(ts.tv_sec) * 1000000000ull + static_cast<uint64_t>(ts.tv_nsec);
}

} // namespace

UsbBulkReader::~UsbBulkReader() {
    stop();
}

bool UsbBulkReader::start(int fd, bool claimOwnership, bool preferRtPriority, PacketCallback onPacket, std::string& errOut) {
    stop();
    if (fd < 0) {
        errOut = "Invalid USB fd";
        return false;
    }

    int iface = 0;
    ioctl(fd, USBDEVFS_DISCONNECT, &iface);
    if (ioctl(fd, USBDEVFS_CLAIMINTERFACE, &iface) < 0) {
        errOut = std::string("CLAIMINTERFACE failed: ") + std::strerror(errno);
        if (claimOwnership) close(fd);
        return false;
    }

    struct usbdevfs_setinterface setIf{};
    setIf.interface = 0;
    setIf.altsetting = 1;
    if (ioctl(fd, USBDEVFS_SETINTERFACE, &setIf) < 0) {
        errOut = std::string("SETINTERFACE(0,1) failed: ") + std::strerror(errno);
        ioctl(fd, USBDEVFS_RELEASEINTERFACE, &iface);
        if (claimOwnership) close(fd);
        return false;
    }

    fd_ = fd;
    ownsFd_ = claimOwnership;
    ifaceClaimed_ = true;
    callback_ = std::move(onPacket);
    running_.store(true);
    readerThread_ = std::thread(&UsbBulkReader::readerLoop, this, preferRtPriority);
    LOGI("Started async usbfs reader on fd=%d", fd_);
    return true;
}

void UsbBulkReader::stop() {
    running_.store(false);
    if (readerThread_.joinable()) {
        readerThread_.join();
    }
    if (fd_ >= 0) {
        if (ifaceClaimed_) {
            int iface = 0;
            ioctl(fd_, USBDEVFS_RELEASEINTERFACE, &iface);
            ifaceClaimed_ = false;
        }
        if (ownsFd_) {
            close(fd_);
            ownsFd_ = false;
        }
        fd_ = -1;
    }
    rtActive_.store(false);
}

bool UsbBulkReader::sendCommand(uint16_t cmdBigEndian) {
    if (fd_ < 0 || !running_.load()) return false;
    uint8_t buf[2] = {
        static_cast<uint8_t>((cmdBigEndian >> 8) & 0xFF),
        static_cast<uint8_t>(cmdBigEndian & 0xFF)
    };
    struct usbdevfs_bulktransfer xfer{};
    xfer.ep = kEpBulkOut;
    xfer.len = 2;
    xfer.timeout = 350;
    xfer.data = buf;
    int rc = ioctl(fd_, USBDEVFS_BULK, &xfer);
    if (rc < 0) {
        LOGW("BULK OUT 0x%04x failed: %s", cmdBigEndian, std::strerror(errno));
        return false;
    }
    return rc == 2;
}

void UsbBulkReader::readerLoop(bool preferRtPriority) {
    if (preferRtPriority) {
        struct sched_param sp{};
        sp.sched_priority = 2;
        if (pthread_setschedparam(pthread_self(), SCHED_FIFO, &sp) == 0) {
            rtActive_.store(true);
            LOGI("Enabled SCHED_FIFO priority on USB URB thread");
        }
    }

    constexpr int kQueueDepth = 6;
    std::array<std::array<uint8_t, kPacketTotalBytes>, kQueueDepth> buffers{};
    std::array<struct usbdevfs_urb, kQueueDepth> urbs{};

    auto submitOne = [&](int slot) -> bool {
        std::memset(&urbs[slot], 0, sizeof(struct usbdevfs_urb));
        urbs[slot].type = USBDEVFS_URB_TYPE_BULK;
        urbs[slot].endpoint = kEpBulkIn;
        urbs[slot].buffer = buffers[slot].data();
        urbs[slot].buffer_length = kPacketTotalBytes;
        urbs[slot].usercontext = reinterpret_cast<void*>(static_cast<uintptr_t>(slot));
        return ioctl(fd_, USBDEVFS_SUBMITURB, &urbs[slot]) == 0;
    };

    int activeCount = 0;
    for (int i = 0; i < kQueueDepth; ++i) {
        if (submitOne(i)) ++activeCount;
    }
    if (activeCount == 0) {
        LOGW("Initial SUBMITURB failed: %s", std::strerror(errno));
        running_.store(false);
        return;
    }

    while (running_.load()) {
        struct pollfd pfd{};
        pfd.fd = fd_;
        pfd.events = POLLOUT | POLLERR | POLLHUP;
        int pr = poll(&pfd, 1, 200);
        if (!running_.load()) break;
        if (pr < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (pr == 0) continue;
        if (pfd.revents & (POLLERR | POLLHUP)) {
            LOGW("USB fd hangup/error revents=0x%x", pfd.revents);
            break;
        }

        while (running_.load()) {
            struct usbdevfs_urb* completed = nullptr;
            int rc = ioctl(fd_, USBDEVFS_REAPURBNDELAY, &completed);
            if (rc < 0) {
                if (errno == EAGAIN) break;
                LOGW("REAPURBNDELAY error: %s", std::strerror(errno));
                running_.store(false);
                break;
            }
            if (!completed) break;

            int slot = static_cast<int>(reinterpret_cast<uintptr_t>(completed->usercontext));
            if (completed->status == 0 && completed->actual_length > 0 && callback_) {
                callback_(buffers[slot].data(), completed->actual_length, nowNs());
            }
            if (!submitOne(slot)) {
                LOGW("Resubmit URB slot %d failed: %s", slot, std::strerror(errno));
                if (errno == ENODEV) {
                    running_.store(false);
                    break;
                }
            }
        }
    }

    for (int i = 0; i < kQueueDepth; ++i) {
        ioctl(fd_, USBDEVFS_DISCARDURB, &urbs[i]);
    }
    for (int i = 0; i < kQueueDepth; ++i) {
        struct usbdevfs_urb* tmp = nullptr;
        ioctl(fd_, USBDEVFS_REAPURBNDELAY, &tmp);
    }
}

} // namespace thermalcore
