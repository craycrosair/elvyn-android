# Host tests for the JNI-free native code. Run them with scripts/native_host_tests.sh.
cmake_minimum_required(VERSION 3.22)
project(elvyn_native_host_tests LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(REPO_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../../..")
set(LLAMA_SRC "${REPO_ROOT}/third_party/llama.cpp")
if(NOT EXISTS "${LLAMA_SRC}/CMakeLists.txt")
    message(FATAL_ERROR "Pinned llama.cpp checkout missing. Run scripts/bootstrap_native.sh first.")
endif()

add_subdirectory("${LLAMA_SRC}" "${CMAKE_CURRENT_BINARY_DIR}/build-llama" EXCLUDE_FROM_ALL)

set(ELVYN_CPP "${CMAKE_CURRENT_LIST_DIR}/../../main/cpp")
add_executable(elvyn_prompt_test elvyn_prompt_test.cpp "${ELVYN_CPP}/elvyn_prompt.cpp")
target_include_directories(elvyn_prompt_test PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_prompt_test PRIVATE llama llama-common)
target_compile_options(elvyn_prompt_test PRIVATE -Wall -Wextra -Wno-unused-parameter)

enable_testing()
add_test(NAME elvyn_prompt_test COMMAND elvyn_prompt_test "${LLAMA_SRC}/models")

add_executable(elvyn_prompt_cache_test elvyn_prompt_cache_test.cpp "${ELVYN_CPP}/elvyn_prompt_cache.cpp")
target_include_directories(elvyn_prompt_cache_test PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_prompt_cache_test PRIVATE llama llama-common)
target_compile_options(elvyn_prompt_cache_test PRIVATE -Wall -Wextra -Wno-unused-parameter)
add_test(NAME elvyn_prompt_cache_test COMMAND elvyn_prompt_cache_test)

add_executable(elvyn_reply_test elvyn_reply_test.cpp)
target_include_directories(elvyn_reply_test PRIVATE "${ELVYN_CPP}")
target_compile_options(elvyn_reply_test PRIVATE -Wall -Wextra)
add_test(NAME elvyn_reply_test COMMAND elvyn_reply_test)

# Needs a downloaded model, so it is not part of ctest. Run it with scripts/check_mode_models.sh.
add_executable(elvyn_model_check EXCLUDE_FROM_ALL elvyn_model_check.cpp "${ELVYN_CPP}/elvyn_prompt.cpp"
        "${ELVYN_CPP}/elvyn_prompt_cache.cpp")
target_include_directories(elvyn_model_check PRIVATE "${ELVYN_CPP}" "${LLAMA_SRC}/common" "${LLAMA_SRC}/include")
target_link_libraries(elvyn_model_check PRIVATE llama llama-common)
