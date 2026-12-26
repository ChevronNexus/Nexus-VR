cmake_minimum_required(VERSION 3.20)
project(NexusVR_OpenVRDriver LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(DRIVER_OUT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/driver_pkg/nexusvr/bin/win64")

add_library(driver_nexusvr SHARED
    src/DllMain.cpp
    src/IpcBridge.cpp
    src/NexusHmdDevice.cpp
    src/NexusControllerDevice.cpp
    src/NexusServerDriver.cpp
)

target_include_directories(driver_nexusvr PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/src"
    "${CMAKE_CURRENT_SOURCE_DIR}/third_party/openvr"
)

target_compile_definitions(driver_nexusvr PRIVATE
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
)

set_target_properties(driver_nexusvr PROPERTIES
    OUTPUT_NAME "driver_nexusvr"
    PREFIX ""
    SUFFIX ".dll"
    RUNTIME_OUTPUT_DIRECTORY "${DRIVER_OUT_DIR}"
    RUNTIME_OUTPUT_DIRECTORY_RELEASE "${DRIVER_OUT_DIR}"
    RUNTIME_OUTPUT_DIRECTORY_DEBUG "${DRIVER_OUT_DIR}"
)

if (MSVC)
    target_compile_options(driver_nexusvr PRIVATE /W4 /O2 /MT)
endif()

target_link_libraries(driver_nexusvr PRIVATE d3d11 dxgi)

add_executable(OpenVrMockHostTest
    tests/OpenVrMockHostTest.cpp
)

target_include_directories(OpenVrMockHostTest PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/src"
    "${CMAKE_CURRENT_SOURCE_DIR}/third_party/openvr"
)

target_compile_definitions(OpenVrMockHostTest PRIVATE
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
)

if (MSVC)
    target_compile_options(OpenVrMockHostTest PRIVATE /W4 /O2 /MT)
endif()
