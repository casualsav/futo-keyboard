cmake_minimum_required(VERSION 3.22)
project(latinime)

# ------------------------------------------------------------------
# Build options
# ------------------------------------------------------------------
option(EXT_BUILD        "External build" OFF)
option(EXT_BUILD_ASAN   "External build with ASAN" OFF)
option(FLAG_DBG         "Enable debug build" OFF)
option(FLAG_DO_PROFILE  "Enable profiling build" OFF)


# ------------------------------------------------------------------
# Global build settings
# ------------------------------------------------------------------
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_ANDROID_STL_TYPE c++_static)

# We always use optimization because GGML would otherwise run at an unusable speed
set(CMAKE_C_FLAGS_RELEASE   "-O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS_RELEASE "-O3 -DNDEBUG")

if(EXT_BUILD)
    set(CMAKE_C_FLAGS_DEBUG   "-O0 -ggdb")
    set(CMAKE_CXX_FLAGS_DEBUG "-O0 -ggdb")
    find_package(JNI REQUIRED)
else()
    set(CMAKE_C_FLAGS_DEBUG   "-O1 -ggdb")
    set(CMAKE_CXX_FLAGS_DEBUG "-O1 -ggdb")
endif()

add_compile_options(
        -Wall -Wextra -Weffc++ -Wformat=2 -Wcast-qual -Wcast-align
        -Wwrite-strings -Wfloat-equal -Wpointer-arith -Winit-self
        -Wredundant-decls -Woverloaded-virtual -Wsign-promo
        -Wno-system-headers -Wno-deprecated-copy
        -Wno-unused-parameter -Wno-unused-function
        -Wno-vla-cxx-extension
        -fexceptions
        -DHAVE_PTHREAD
)

if(EXT_BUILD_ASAN)
    add_compile_options(-fsanitize=address)
    add_link_options(-fsanitize=address)
endif()

# Enable NEON unconditionally (same as LOCAL_ARM_NEON := true)
if(${ANDROID_ABI} MATCHES "armeabi-v7a")
    add_compile_options(-mfpu=neon)
endif()

# ------------------------------------------------------------------
# Source files
# ------------------------------------------------------------------
include(${CMAKE_CURRENT_SOURCE_DIR}/NativeFileList.cmake)

# ------------------------------------------------------------------
# Static library: libjni_latinime_common_static<suffix>
# Shared library: libjni_latinime<suffix>.so
# Extra arguments are compile options for both.
# ------------------------------------------------------------------
function(add_latinime suffix)
    set(static_lib jni_latinime_common_static${suffix})
    add_library(${static_lib} STATIC ${LATIN_IME_CORE_SRC_FILES})

    target_include_directories(${static_lib} PRIVATE ${LATIN_IME_CORE_INCLUDE})
    target_compile_options(${static_lib} PRIVATE ${ARGN})
    if(EXT_BUILD)
        target_include_directories(${static_lib} PRIVATE ${JNI_INCLUDE_DIRS})
    endif()

    if(FLAG_DO_PROFILE)
        message(STATUS "Making profiling version of native library")
        target_compile_definitions(${static_lib} PRIVATE FLAG_DO_PROFILE)
        target_compile_options(${static_lib} PRIVATE -funwind-tables)
    elseif(FLAG_DBG)
        message(STATUS "Making debug version of native library")
        target_compile_definitions(${static_lib} PRIVATE FLAG_DBG)
    endif()

    if(NOT EXT_BUILD)
        set(shared_lib jni_latinime${suffix})
        add_library(${shared_lib} SHARED ${LATIN_IME_JNI_SRC_FILES})

        target_include_directories(${shared_lib} PRIVATE ${LATIN_IME_JNI_INCLUDE})
        target_compile_options(${shared_lib} PRIVATE ${ARGN})

        target_link_libraries(${shared_lib}
                ${static_lib}
                log
                dl)
    endif()
endfunction()

add_latinime("")

# The same library using the dot-product and half-float instructions that arm64 phones have had
# since about 2018, which make voice typing about a third cheaper to run. JniUtils loads it when
# the CPU has them, and the plain library otherwise.
if(NOT EXT_BUILD AND ANDROID_ABI STREQUAL "arm64-v8a")
    add_latinime("_v82" -march=armv8.2-a+dotprod+fp16)
endif()
