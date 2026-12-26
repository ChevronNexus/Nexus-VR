#include "NexusServerDriver.hpp"

#include <cstring>

#if defined(_WIN32)
#define NEXUS_DRIVER_EXPORT extern "C" __declspec(dllexport)
#else
#define NEXUS_DRIVER_EXPORT extern "C"
#endif

namespace {
nexus::driver::NexusServerDriver g_nexusServerDriver;
} // namespace

NEXUS_DRIVER_EXPORT void* HmdDriverFactory(const char* pInterfaceName, int* pReturnCode) {
    if (pInterfaceName != nullptr &&
        std::strcmp(vr::IServerTrackedDeviceProvider_Version, pInterfaceName) == 0) {
        if (pReturnCode != nullptr) {
            *pReturnCode = vr::VRInitError_None;
        }
        return &g_nexusServerDriver;
    }

    if (pReturnCode != nullptr) {
        *pReturnCode = vr::VRInitError_Init_InterfaceNotFound;
    }
    return nullptr;
}
