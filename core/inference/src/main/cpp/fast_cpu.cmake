# Builds ggml's processor code a second time, for newer processors, as a library of its own. elvyn_cpu.cpp swaps it in
# when the phone can run it. The first copy stays inside the engine and runs everywhere.
#
# engine: the target that holds ggml and exports what exports.map lists
# ARGN:   compiler options for the newer processors
function(elvyn_add_fast_cpu_library name engine)
    get_target_property(_dir ggml-cpu SOURCE_DIR)
    get_target_property(_sources ggml-cpu SOURCES)
    get_target_property(_includes ggml-cpu INCLUDE_DIRECTORIES)
    get_target_property(_definitions ggml-cpu COMPILE_DEFINITIONS)
    get_directory_property(_directory_definitions DIRECTORY "${_dir}" COMPILE_DEFINITIONS)

    set(_files "")
    foreach(_source ${_sources})
        cmake_path(ABSOLUTE_PATH _source BASE_DIRECTORY "${_dir}")
        list(APPEND _files "${_source}")
    endforeach()

    add_library(${name} SHARED ${_files})
    target_include_directories(${name} PRIVATE ${_includes} "${_dir}/../include")
    target_compile_definitions(${name} PRIVATE
        ${_definitions} ${_directory_definitions} GGML_BACKEND_DL GGML_BACKEND_BUILD GGML_BACKEND_SHARED)
    target_compile_features(${name} PRIVATE c_std_11 cxx_std_17)
    target_compile_options(${name} PRIVATE ${ARGN})
    # Everything but the entry point stays inside, so the two copies can never call into each other.
    target_link_options(${name} PRIVATE
        "-Wl,--gc-sections" "-Wl,--version-script=${CMAKE_CURRENT_FUNCTION_LIST_DIR}/fast_exports.map")
    target_link_libraries(${name} PRIVATE ${engine} m)
    set_target_properties(${name} PROPERTIES
        C_VISIBILITY_PRESET hidden CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON
        INTERPROCEDURAL_OPTIMIZATION OFF)
endfunction()

# KleidiAI's routines need the newer processors too, so the copy inside the engine can never use them. This leaves them
# only in the fast library. Call it after elvyn_add_fast_cpu_library.
function(elvyn_move_kleidiai name)
    target_link_libraries(${name} PRIVATE kleidiai)
    foreach(_property SOURCES COMPILE_DEFINITIONS LINK_LIBRARIES INTERFACE_LINK_LIBRARIES)
        get_target_property(_values ggml-cpu ${_property})
        if(_values)
            list(FILTER _values EXCLUDE REGEX "kleidiai|KLEIDIAI")
            set_target_properties(ggml-cpu PROPERTIES ${_property} "${_values}")
        endif()
    endforeach()
endfunction()
