cmake_minimum_required(VERSION 3.22.1)
project(hires_xposed_hook LANGUAGES CXX)

# Note: libshadowhook.so is loaded dynamically via dlopen() at runtime so libhires_xposed_hook.so
# has ZERO non-system DT_NEEDED dependencies when System.load() runs inside another app's
# classloader linker namespace on Android 14/15.
add_library(hires_xposed_hook SHARED
    shadowhook_dyn.cpp
    native_socket_client.cpp
    aaudio_hook.cpp
    opensles_hook.cpp
    xposed_native_jni.cpp
)

target_include_directories(hires_xposed_hook PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../../core/src/main/cpp
)

target_compile_features(hires_xposed_hook PRIVATE cxx_std_20)
target_compile_options(hires_xposed_hook PRIVATE
    -Wall
    -Wextra
    -O3
    -fno-exceptions
    -fno-rtti
    -mbranch-protection=standard
)

# Android 15 16KB page-size alignment on ARM64
target_link_options(hires_xposed_hook PRIVATE
    "-Wl,-z,max-page-size=16384"
)

find_library(log-lib log)
find_library(aaudio-lib aaudio)
find_library(opensles-lib OpenSLES)

target_link_libraries(hires_xposed_hook
    PRIVATE
    ${aaudio-lib}
    ${opensles-lib}
    ${log-lib}
    dl
)
