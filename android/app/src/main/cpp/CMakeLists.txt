cmake_minimum_required(VERSION 3.22.1)
project(thermalcore LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(GLSLC_EXECUTABLE "${ANDROID_NDK}/shader-tools/linux-x86_64/glslc")
if(NOT EXISTS "${GLSLC_EXECUTABLE}")
    message(FATAL_ERROR "NDK glslc not found at ${GLSLC_EXECUTABLE}")
endif()

set(SHADER_OUT_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated_shaders")
file(MAKE_DIRECTORY "${SHADER_OUT_DIR}")

function(compile_spv_header SHADER_FILE VAR_NAME OUT_HEADER)
    add_custom_command(
        OUTPUT "${OUT_HEADER}"
        COMMAND "${GLSLC_EXECUTABLE}"
            -mfmt=c
            --target-env=vulkan1.1
            -O
            "${SHADER_FILE}"
            -o "${SHADER_OUT_DIR}/${VAR_NAME}.inc"
        COMMAND ${CMAKE_COMMAND}
            -DSRC_INC="${SHADER_OUT_DIR}/${VAR_NAME}.inc"
            -DVAR_NAME="${VAR_NAME}"
            -DOUT_HDR="${OUT_HEADER}"
            -P "${CMAKE_CURRENT_SOURCE_DIR}/cmake/wrap_spv.cmake"
        DEPENDS "${SHADER_FILE}" "${CMAKE_CURRENT_SOURCE_DIR}/cmake/wrap_spv.cmake"
        COMMENT "Compiling SPIR-V ${VAR_NAME}"
    )
endfunction()

file(MAKE_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/cmake")
compile_spv_header(
    "${CMAKE_CURRENT_SOURCE_DIR}/shaders/mfsr_splat.comp"
    "kMfsrSplatSpv"
    "${SHADER_OUT_DIR}/mfsr_splat_spv.h"
)
compile_spv_header(
    "${CMAKE_CURRENT_SOURCE_DIR}/shaders/dde_colormap_msx.comp"
    "kDdeColormapMsxSpv"
    "${SHADER_OUT_DIR}/dde_colormap_msx_spv.h"
)

add_library(thermalcore_native SHARED
    core/protocol.cpp
    core/radiometry.cpp
    core/mfsr_ref.cpp
    core/radiometric_io.cpp
    android/usb_usbfs.cpp
    android/vulkan_renderer.cpp
    android/jni_bridge.cpp
    "${SHADER_OUT_DIR}/mfsr_splat_spv.h"
    "${SHADER_OUT_DIR}/dde_colormap_msx_spv.h"
)

target_include_directories(thermalcore_native PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/core"
    "${CMAKE_CURRENT_SOURCE_DIR}/android"
    "${SHADER_OUT_DIR}"
)

target_compile_definitions(thermalcore_native PRIVATE VK_USE_PLATFORM_ANDROID_KHR)

find_library(log-lib log)
find_library(android-lib android)
find_library(vulkan-lib vulkan)
find_library(z-lib z)

target_link_libraries(thermalcore_native
    ${android-lib}
    ${log-lib}
    ${vulkan-lib}
    ${z-lib}
)

# Root USB fd passer packaged directly into jniLibs as libthermal_usbfd.so
add_executable(thermal_usbfd android/aether_usbfd.c)
set_target_properties(thermal_usbfd PROPERTIES
    PREFIX "lib"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
)
target_link_options(thermal_usbfd PRIVATE -pie)
