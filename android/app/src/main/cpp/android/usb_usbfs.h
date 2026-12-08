#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <thread>
#include <vector>
#include "../core/protocol.h"

namespace thermalcore {

class UsbBulkReader {
public:
    using PacketCallback = std::function<void(const uint8_t* data, int len, uint64_t tsNs)>;

    UsbBulkReader() = default;
    ~UsbBulkReader();

    // Takes ownership or borrows an already-opened usbfs file descriptor.
    // Claims interface 0 alt-setting 1, starts 6 async 14,348-B URBs on EP 0x82.
    bool start(int fd, bool claimOwnership, bool preferRtPriority, PacketCallback onPacket, std::string& errOut);
    void stop();

    bool sendCommand(uint16_t cmdBigEndian);
    bool isRunning() const { return running_.load(); }
    bool isRtPriorityActive() const { return rtActive_.load(); }

private:
    int fd_ = -1;
    bool ownsFd_ = false;
    bool ifaceClaimed_ = false;
    std::atomic<bool> running_{false};
    std::atomic<bool> rtActive_{false};
    std::thread readerThread_;
    PacketCallback callback_;

    void readerLoop(bool preferRtPriority);
};

} // namespace thermalcore
