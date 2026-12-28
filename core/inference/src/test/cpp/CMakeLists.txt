# Host tests for the JNI-free native code. Run them with scripts/native_host_tests.sh.
cmake_minimum_required(VERSION 3.22)
project(elvyn_native_host_tests LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(REPO_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../../..")
set(LLAMA_SRC "${REPO_ROOT}/third_party/llama.cpp")
if(NOT EXISTS "${LLAMA_SRC}/CMakeLists.txt")
    message(FATAL_ERROR "Pinned llama.cpp checkout missing. Run scripts/bootstrap_native.sh first.")
endif()

if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
endif()
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
add_subdirectory("${LLAMA_SRC}" "${CMAKE_CURRENT_BINARY_DIR}/build-llama" EXCLUDE_FROM_ALL)

set(ELVYN_CPP "${CMAKE_CURRENT_LIST_DIR}/../../main/cpp")
add_executable(elvyn_prompt_test elvyn_prompt_test.cpp "${ELVYN_CPP}/elvyn_prompt.cpp" "${ELVYN_CPP}/elvyn_photos.cpp")
target_include_directories(elvyn_prompt_test PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_prompt_test PRIVATE llama llama-common)
target_compile_options(elvyn_prompt_test PRIVATE -Wall -Wextra -Wno-unused-parameter)

enable_testing()
add_test(NAME elvyn_prompt_test COMMAND elvyn_prompt_test "${LLAMA_SRC}/models")

add_executable(elvyn_prompt_cache_test elvyn_prompt_cache_test.cpp "${ELVYN_CPP}/elvyn_prompt_cache.cpp"
        "${ELVYN_CPP}/elvyn_prompt.cpp" "${ELVYN_CPP}/elvyn_photos.cpp")
target_include_directories(elvyn_prompt_cache_test PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_prompt_cache_test PRIVATE llama llama-common)
target_compile_options(elvyn_prompt_cache_test PRIVATE -Wall -Wextra -Wno-unused-parameter)
add_test(NAME elvyn_prompt_cache_test COMMAND elvyn_prompt_cache_test)

# The engine as a library with the app's own export list, so a symbol that the fast library needs and the list lacks
# fails here too. The test sits inside it, because nothing else is visible from outside.
set_target_properties(ggml-base PROPERTIES C_VISIBILITY_PRESET default CXX_VISIBILITY_PRESET default)
add_library(elvyn_cpu_engine SHARED elvyn_cpu_test.cpp "${ELVYN_CPP}/elvyn_cpu.cpp")
target_include_directories(elvyn_cpu_engine PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/ggml/include")
target_link_libraries(elvyn_cpu_engine PRIVATE ggml)
target_link_options(elvyn_cpu_engine PRIVATE "-Wl,--version-script=${ELVYN_CPP}/exports.map")
target_compile_options(elvyn_cpu_engine PRIVATE -Wall -Wextra)
include("${ELVYN_CPP}/fast_cpu.cmake")
if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
    elvyn_add_fast_cpu_library(elvyn_fast elvyn_cpu_engine -march=armv8.2-a+dotprod+fp16)
    elvyn_move_kleidiai(elvyn_fast)
else()
    elvyn_add_fast_cpu_library(elvyn_fast elvyn_cpu_engine -msse4.2 -mavx2 -mfma -mf16c -mbmi2)
endif()
target_link_options(elvyn_fast PRIVATE "-Wl,-z,defs")
add_executable(elvyn_cpu_test elvyn_cpu_test_main.c)
target_link_libraries(elvyn_cpu_test PRIVATE elvyn_cpu_engine)
add_test(NAME elvyn_cpu_test COMMAND elvyn_cpu_test $<TARGET_FILE:elvyn_fast>)

add_executable(elvyn_speed_tuner_test elvyn_speed_tuner_test.cpp "${ELVYN_CPP}/elvyn_speed_tuner.cpp")
target_include_directories(elvyn_speed_tuner_test PRIVATE "${ELVYN_CPP}")
target_compile_options(elvyn_speed_tuner_test PRIVATE -Wall -Wextra)
add_test(NAME elvyn_speed_tuner_test COMMAND elvyn_speed_tuner_test)

add_executable(elvyn_cores_test elvyn_cores_test.cpp "${ELVYN_CPP}/elvyn_cores.cpp" "${ELVYN_CPP}/elvyn_speed_tuner.cpp")
target_include_directories(elvyn_cores_test PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_cores_test PRIVATE llama llama-common)
target_compile_options(elvyn_cores_test PRIVATE -Wall -Wextra -Wno-unused-parameter)
add_test(NAME elvyn_cores_test COMMAND elvyn_cores_test)

add_executable(elvyn_sampler_test elvyn_sampler_test.cpp "${ELVYN_CPP}/elvyn_sampler.cpp")
target_include_directories(elvyn_sampler_test PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_sampler_test PRIVATE llama llama-common)
target_compile_options(elvyn_sampler_test PRIVATE -Wall -Wextra -Wno-unused-parameter)
add_test(NAME elvyn_sampler_test COMMAND elvyn_sampler_test)

add_executable(elvyn_reply_test elvyn_reply_test.cpp)
target_include_directories(elvyn_reply_test PRIVATE "${ELVYN_CPP}")
target_compile_options(elvyn_reply_test PRIVATE -Wall -Wextra)
add_test(NAME elvyn_reply_test COMMAND elvyn_reply_test)

# Needs a downloaded model, so it is not part of ctest. Run it with scripts/check_mode_models.sh.
add_executable(elvyn_model_check EXCLUDE_FROM_ALL elvyn_model_check.cpp "${ELVYN_CPP}/elvyn_prompt.cpp"
        "${ELVYN_CPP}/elvyn_prompt_cache.cpp" "${ELVYN_CPP}/elvyn_cpu.cpp" "${ELVYN_CPP}/elvyn_cores.cpp"
        "${ELVYN_CPP}/elvyn_sampler.cpp" "${ELVYN_CPP}/elvyn_speed_tuner.cpp" "${ELVYN_CPP}/elvyn_photos.cpp"
        "${ELVYN_CPP}/elvyn_photo_reader.cpp")
# On an ARM computer it uses the same maths library as a phone, which takes ggml from this program.
set_target_properties(elvyn_model_check PROPERTIES ENABLE_EXPORTS ON)
add_dependencies(elvyn_model_check elvyn_fast)
target_compile_definitions(elvyn_model_check PRIVATE ELVYN_FAST_LIBRARY="$<TARGET_FILE:elvyn_fast>")
target_include_directories(elvyn_model_check PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_model_check PRIVATE llama llama-common mtmd)

add_executable(elvyn_meaning_check EXCLUDE_FROM_ALL elvyn_meaning_check.cpp "${ELVYN_CPP}/elvyn_meaning.cpp" "${ELVYN_CPP}/elvyn_cpu.cpp")
set_target_properties(elvyn_meaning_check PROPERTIES ENABLE_EXPORTS ON)
add_dependencies(elvyn_meaning_check elvyn_fast)
target_compile_definitions(elvyn_meaning_check PRIVATE ELVYN_FAST_LIBRARY="$<TARGET_FILE:elvyn_fast>")
target_include_directories(elvyn_meaning_check PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_meaning_check PRIVATE llama llama-common)

# A tiny model with made-up numbers goes the whole way: downloaded files, the phone's files, a picture.
set(ELVYN_PICTURE_SOURCES "${ELVYN_CPP}/elvyn_pictures.cpp" "${ELVYN_CPP}/elvyn_picture_files.cpp"
        "${ELVYN_CPP}/elvyn_cores.cpp" "${ELVYN_CPP}/elvyn_speed_tuner.cpp")
set(ELVYN_PICTURE_INCLUDES "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include" "${LLAMA_SRC}/vendor")
add_executable(elvyn_pictures_test elvyn_pictures_test.cpp ${ELVYN_PICTURE_SOURCES})
target_include_directories(elvyn_pictures_test PRIVATE ${ELVYN_PICTURE_INCLUDES})
target_link_libraries(elvyn_pictures_test PRIVATE llama llama-common)
target_compile_options(elvyn_pictures_test PRIVATE -Wall -Wextra -Wno-unused-parameter)
add_test(NAME elvyn_pictures_test COMMAND elvyn_pictures_test)

# Needs the downloaded picture model. Run it with scripts/check_picture_model.sh.
add_executable(elvyn_picture_check EXCLUDE_FROM_ALL elvyn_picture_check.cpp ${ELVYN_PICTURE_SOURCES} "${ELVYN_CPP}/elvyn_cpu.cpp")
set_target_properties(elvyn_picture_check PROPERTIES ENABLE_EXPORTS ON)
add_dependencies(elvyn_picture_check elvyn_fast)
target_compile_definitions(elvyn_picture_check PRIVATE ELVYN_FAST_LIBRARY="$<TARGET_FILE:elvyn_fast>")
target_include_directories(elvyn_picture_check PRIVATE ${ELVYN_PICTURE_INCLUDES})
target_link_libraries(elvyn_picture_check PRIVATE llama llama-common)

add_executable(elvyn_voice_check EXCLUDE_FROM_ALL elvyn_voice_check.cpp "${ELVYN_CPP}/elvyn_voice.cpp" "${ELVYN_CPP}/elvyn_cpu.cpp")
set_target_properties(elvyn_voice_check PROPERTIES ENABLE_EXPORTS ON)
add_dependencies(elvyn_voice_check elvyn_fast)
target_compile_definitions(elvyn_voice_check PRIVATE ELVYN_FAST_LIBRARY="$<TARGET_FILE:elvyn_fast>")
target_include_directories(elvyn_voice_check PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/ggml/include" "${LLAMA_SRC}/ggml/src")
target_link_libraries(elvyn_voice_check PRIVATE ggml)
