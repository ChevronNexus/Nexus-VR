#pragma once

#include "SharedIpc.hpp"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <mutex>

namespace nexus::ipc {

struct PresentedFrameInfo {
    uint64_t sharedTextureHandle = 0;
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t dxgiFormat = 0;
    uint32_t presentFrameSeq = 0;
    uint64_t lastPresentFrameId = 0;
};

/**
 * Lock-free Shared Memory IPC client hosted inside driver_nexusvr.dll.
 * Reads Desktop -> Driver telemetry via seqlock and publishes Driver -> Desktop status.
 */
class SharedIpcClient {
public:
    SharedIpcClient() = default;
    ~SharedIpcClient();

    SharedIpcClient(const SharedIpcClient&) = delete;
    SharedIpcClient& operator=(const SharedIpcClient&) = delete;

    bool OpenOrCreate(const wchar_t* mappingName = kSharedMemoryName);
    void Close();

    bool IsOpen() const { return view_ != nullptr; }

    /// Performs a tear-free seqlock read of the desktop telemetry block.
    bool ReadDesktopState(NexusDesktopToDriverBlock& outState) const;

    /// Atomically publishes driver runtime state into the driver-owned half of SHM.
    void WriteDriverStatus(
        bool driverLoaded,
        bool hmdActivated,
        uint32_t controllersActivated,
        uint32_t hmdObjectId,
        uint32_t leftControllerId,
        uint32_t rightControllerId,
        uint64_t framesSubmitted,
        uint64_t virtualDisplayPresents,
        uint64_t pendingHapticLeftUs,
        uint64_t pendingHapticRightUs,
        const PresentedFrameInfo& frameInfo = {});

    /// Fast update called immediately after IVRVirtualDisplay::Present captures a frame.
    void PublishPresentedFrame(uint64_t virtualDisplayPresents, const PresentedFrameInfo& frameInfo);

private:
    HANDLE mappingHandle_ = nullptr;
    volatile NexusSharedIpcMemory* view_ = nullptr;
    uint32_t localDriverSeq_ = 0;
    mutable std::mutex writeMutex_;
};

} // namespace nexus::ipc
