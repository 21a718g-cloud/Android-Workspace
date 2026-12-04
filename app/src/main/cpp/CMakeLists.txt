cmake_minimum_required(VERSION 3.22.1)

project("pty_jni")

add_library(
    pty_jni
    SHARED
    pty_jni.c
)

find_library(
    log-lib
    log
)

target_link_libraries(
    pty_jni
    ${log-lib}
)

# Native execution bridge for PRoot / Alpine environment
add_executable(
    proot_bridge
    proot_bridge.c
)

set_target_properties(proot_bridge PROPERTIES
    OUTPUT_NAME "libproot_bridge.so"
)

target_link_libraries(
    proot_bridge
    ${log-lib}
)
