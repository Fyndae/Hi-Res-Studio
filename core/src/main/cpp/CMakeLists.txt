cmake_minimum_required(VERSION 3.22.1)
project(hires_dsp LANGUAGES CXX)

add_library(hires_dsp SHARED
    df3_bridge.cpp
    dsp_engine.cpp
    jni_bridge.cpp
)

target_compile_features(hires_dsp PRIVATE cxx_std_20)
target_compile_options(hires_dsp PRIVATE
    -Wall
    -Wextra
    -O3
    -fno-exceptions
    -fno-rtti
)

# Android 15 16KB page-size alignment support on ARM64
target_link_options(hires_dsp PRIVATE
    "-Wl,-z,max-page-size=16384"
)

find_library(log-lib log)

target_link_libraries(hires_dsp
    PRIVATE
    ${log-lib}
    dl
)
