#include "IpcBridge.hpp"

#include <atomic>
#include <cstring>

namespace nexus::ipc {

SharedIpcClient::~SharedIpcClient() {
    Close();
}

bool SharedIpcClient::OpenOrCreate(const wchar_t* mappingName) {
    if (view_ != nullptr) {
        return true;
    }

    mappingHandle_ = CreateFileMappingW(
        INVALID_HANDLE_VALUE,
        nullptr,
        PAGE_READWRITE,
        0,
        static_cast<DWORD>(sizeof(NexusSharedIpcMemory)),
        mappingName);

    if (mappingHandle_ == nullptr) {
        return false;
    }

    const bool createdNew = (GetLastError() != ERROR_ALREADY_EXISTS);
    void* mapped = MapViewOfFile(
        mappingHandle_,
        FILE_MAP_ALL_ACCESS,
        0,
        0,
        sizeof(NexusSharedIpcMemory));

    if (mapped == nullptr) {
        CloseHandle(mappingHandle_);
        mappingHandle_ = nullptr;
        return false;
    }

    if (createdNew) {
        std::memset(mapped, 0, sizeof(NexusSharedIpcMemory));
    }

    view_ = static_cast<volatile NexusSharedIpcMemory*>(mapped);
    localDriverSeq_ = static_cast<uint32_t>(view_->driver.driverSeq & ~1u);
    return true;
}

void SharedIpcClient::Close() {
    if (view_ != nullptr) {
        UnmapViewOfFile(const_cast<NexusSharedIpcMemory*>(view_));
        view_ = nullptr;
    }
    if (mappingHandle_ != nullptr) {
        CloseHandle(mappingHandle_);
        mappingHandle_ = nullptr;
    }
}

bool SharedIpcClient::ReadDesktopState(NexusDesktopToDriverBlock& outState) const {
    if (view_ == nullptr) {
        return false;
    }

    const volatile NexusDesktopToDriverBlock* src = &view_->desktop;
    for (int attempt = 0; attempt < 32; ++attempt) {
        const uint32_t seq1 = src->writeSeq;
        std::atomic_thread_fence(std::memory_order_acquire);
        if ((seq1 & 1u) != 0u) {
            YieldProcessor();
            continue;
        }

        NexusDesktopToDriverBlock copy{};
        std::memcpy(&copy, const_cast<const NexusDesktopToDriverBlock*>(src), sizeof(copy));

        std::atomic_thread_fence(std::memory_order_acquire);
        const uint32_t seq2 = src->writeSeq;
        if (seq1 == seq2 && copy.magic == kDesktopMagic && copy.structVersion == kStructVersion) {
            outState = copy;
            return true;
        }
    }
    return false;
}

void SharedIpcClient::WriteDriverStatus(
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
    const PresentedFrameInfo& frameInfo) {
    std::lock_guard<std::mutex> lock(writeMutex_);
    if (view_ == nullptr) {
        return;
    }

    volatile NexusDriverToDesktopBlock* dst = &view_->driver;
    const uint32_t oddSeq = localDriverSeq_ + 1u;
    dst->driverMagic = kDriverMagic;
    dst->structVersion = kStructVersion;
    dst->driverSeq = oddSeq;
    std::atomic_thread_fence(std::memory_order_release);

    dst->driverLoaded = driverLoaded ? 1u : 0u;
    dst->hmdActivated = hmdActivated ? 1u : 0u;
    dst->controllersActivated = controllersActivated;
    dst->hmdObjectId = hmdObjectId;
    dst->leftControllerId = leftControllerId;
    dst->rightControllerId = rightControllerId;
    dst->steamVrProcessId = GetCurrentProcessId();
    dst->framesSubmitted = framesSubmitted;
    dst->driverLastTickMs = GetTickCount64();
    dst->virtualDisplayPresents = virtualDisplayPresents;
    dst->pendingHapticLeftUs = pendingHapticLeftUs;
    dst->pendingHapticRightUs = pendingHapticRightUs;
    dst->sharedTextureHandle = frameInfo.sharedTextureHandle;
    dst->frameWidth = frameInfo.width;
    dst->frameHeight = frameInfo.height;
    dst->frameDxgiFormat = frameInfo.dxgiFormat;
    dst->presentFrameSeq = frameInfo.presentFrameSeq;
    dst->lastPresentFrameId = frameInfo.lastPresentFrameId;

    std::atomic_thread_fence(std::memory_order_release);
    localDriverSeq_ = oddSeq + 1u;
    dst->driverSeq = localDriverSeq_;
}

void SharedIpcClient::PublishPresentedFrame(uint64_t virtualDisplayPresents, const PresentedFrameInfo& frameInfo) {
    std::lock_guard<std::mutex> lock(writeMutex_);
    if (view_ == nullptr) {
        return;
    }

    volatile NexusDriverToDesktopBlock* dst = &view_->driver;
    const uint32_t oddSeq = localDriverSeq_ + 1u;
    dst->driverMagic = kDriverMagic;
    dst->structVersion = kStructVersion;
    dst->driverSeq = oddSeq;
    std::atomic_thread_fence(std::memory_order_release);

    dst->driverLastTickMs = GetTickCount64();
    dst->virtualDisplayPresents = virtualDisplayPresents;
    dst->sharedTextureHandle = frameInfo.sharedTextureHandle;
    dst->frameWidth = frameInfo.width;
    dst->frameHeight = frameInfo.height;
    dst->frameDxgiFormat = frameInfo.dxgiFormat;
    dst->presentFrameSeq = frameInfo.presentFrameSeq;
    dst->lastPresentFrameId = frameInfo.lastPresentFrameId;

    std::atomic_thread_fence(std::memory_order_release);
    localDriverSeq_ = oddSeq + 1u;
    dst->driverSeq = localDriverSeq_;
}

} // namespace nexus::ipc
