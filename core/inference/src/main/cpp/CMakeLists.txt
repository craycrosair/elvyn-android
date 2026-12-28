cmake_minimum_required(VERSION 3.31.6)

project("elvyn_llama" VERSION 0.1.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if(DEFINED ANDROID_ABI)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
        set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
        set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        message(STATUS "Building elvyn_llama for x86_64; SSE4.2 enabled and AVX/AVX2/FMA/F16C/AVX512/KleidiAI disabled for emulator portability.")
        set(GGML_SYSTEM_ARCH "x86" CACHE STRING "" FORCE)
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
        set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
        set(GGML_SSE42 ON CACHE BOOL "" FORCE)
        set(GGML_AVX OFF CACHE BOOL "" FORCE)
        set(GGML_AVX_VNNI OFF CACHE BOOL "" FORCE)
        set(GGML_AVX2 OFF CACHE BOOL "" FORCE)
        set(GGML_BMI2 OFF CACHE BOOL "" FORCE)
        set(GGML_FMA OFF CACHE BOOL "" FORCE)
        set(GGML_F16C OFF CACHE BOOL "" FORCE)
        set(GGML_AVX512 OFF CACHE BOOL "" FORCE)
        set(GGML_AVX512_VBMI OFF CACHE BOOL "" FORCE)
        set(GGML_AVX512_VNNI OFF CACHE BOOL "" FORCE)
        set(GGML_AVX512_BF16 OFF CACHE BOOL "" FORCE)
        set(GGML_AMX_TILE OFF CACHE BOOL "" FORCE)
        set(GGML_AMX_INT8 OFF CACHE BOOL "" FORCE)
        set(GGML_AMX_BF16 OFF CACHE BOOL "" FORCE)
    else()
        message(STATUS "Building elvyn_llama for non-ARM64 ABI ${ANDROID_ABI}; KleidiAI disabled.")
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
        set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    endif()
endif()

set(LLAMA_SRC "${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/llama.cpp")
if(NOT EXISTS "${LLAMA_SRC}/CMakeLists.txt")
    message(FATAL_ERROR "Pinned llama.cpp checkout missing at ${LLAMA_SRC}. See third_party/llama.cpp.pin.")
endif()

# Allow offline reuse if KleidiAI source was pre-fetched into third_party/kleidiai or an existing CMake _deps cache
set(KLEIDIAI_LOCAL "${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/kleidiai")
if(EXISTS "${KLEIDIAI_LOCAL}/CMakeLists.txt")
    set(FETCHCONTENT_SOURCE_DIR_KLEIDIAI "${KLEIDIAI_LOCAL}" CACHE PATH "" FORCE)
else()
    file(GLOB KLEIDIAI_CXX_CACHES "${CMAKE_CURRENT_LIST_DIR}/../../../.cxx/*/*/arm64-v8a/_deps/kleidiai-src")
    foreach(_KLEIDIAI_CAND ${KLEIDIAI_CXX_CACHES})
        if(EXISTS "${_KLEIDIAI_CAND}/CMakeLists.txt")
            set(FETCHCONTENT_SOURCE_DIR_KLEIDIAI "${_KLEIDIAI_CAND}" CACHE PATH "" FORCE)
            break()
        endif()
    endforeach()
endif()

# Let the linker see the whole engine at once, so unused code goes and small functions are joined.
set(CMAKE_POLICY_DEFAULT_CMP0069 NEW)
set(CMAKE_INTERPROCEDURAL_OPTIMIZATION ON)

# Only the JNI functions leave the library (exports.map), so everything inside may be hidden, merged or dropped.
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

# The part of llama.cpp that reads photos. Without its command line tools and without video.
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)

add_subdirectory("${LLAMA_SRC}" "${CMAKE_CURRENT_BINARY_DIR}/build-llama" EXCLUDE_FROM_ALL)

# The maths is compiled as its authors do it.
set_target_properties(ggml-base ggml-cpu PROPERTIES INTERPROCEDURAL_OPTIMIZATION OFF)

# The maths is in ggml and stays at -O3. What runs once per message or less is built for size.
option(ELVYN_SMALL_COLD_CODE "Build the rarely used parts of llama.cpp for size" ON)
if(ELVYN_SMALL_COLD_CODE)
    foreach(_cold llama-common cpp-httplib mtmd)
        if(TARGET ${_cold})
            target_compile_options(${_cold} PRIVATE -Os)
        endif()
    endforeach()
endif()

add_library(elvyn_llama SHARED
    elvyn_cores.cpp
    elvyn_cpu.cpp
    elvyn_llama.cpp
    elvyn_meaning.cpp
    elvyn_photo_reader.cpp
    elvyn_photos.cpp
    elvyn_picture_files.cpp
    elvyn_pictures.cpp
    elvyn_prompt.cpp
    elvyn_prompt_cache.cpp
    elvyn_sampler.cpp
    elvyn_speed_tuner.cpp
    elvyn_voice.cpp
)

target_compile_definitions(elvyn_llama PRIVATE
    ELVYN_ANDROID_ABI="${ANDROID_ABI}"
)

target_compile_options(elvyn_llama PRIVATE
    -O3
    -Wall
    -Wextra
    -Wno-unused-parameter
)

target_link_options(elvyn_llama PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
    "-Wl,--version-script=${CMAKE_CURRENT_LIST_DIR}/exports.map"
    "-Wl,--gc-sections"
    "-Wl,--icf=safe"
    # Compact relocation tables. Android understands them since API 28, the oldest version ELVYN runs on.
    "-Wl,--pack-dyn-relocs=android+relr"
    "-Wl,--use-android-relr-tags"
)
set_target_properties(elvyn_llama PROPERTIES LINK_DEPENDS "${CMAKE_CURRENT_LIST_DIR}/exports.map")

target_include_directories(elvyn_llama PRIVATE
    "${LLAMA_SRC}"
    "${LLAMA_SRC}/common"
    "${LLAMA_SRC}/include"
    "${LLAMA_SRC}/ggml/include"
    "${LLAMA_SRC}/ggml/src"
    "${LLAMA_SRC}/vendor"
)

target_link_libraries(elvyn_llama PRIVATE
    llama
    llama-common
    mtmd
    android
    log
)

# Every phone can run the engine. Phones from about 2018 on also get a copy of the maths built for them, with KleidiAI,
# whose routines need such a processor anyway.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # exports.map can only list symbols that are not hidden already.
    set_target_properties(ggml-base PROPERTIES C_VISIBILITY_PRESET default CXX_VISIBILITY_PRESET default)

    include(fast_cpu.cmake)
    elvyn_add_fast_cpu_library(elvyn_fast elvyn_llama -march=armv8.2-a+dotprod+fp16)
    elvyn_move_kleidiai(elvyn_fast)
    target_link_options(elvyn_fast PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384"
    )
endif()
