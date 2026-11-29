cmake_minimum_required(VERSION 3.22.1)
project("m4slame" C)

set(LAME_DIR ${CMAKE_SOURCE_DIR}/lame)

file(GLOB LAME_SOURCES
        ${LAME_DIR}/*.c
        ${LAME_DIR}/mpglib/*.c)

add_library(m4slame SHARED
        ${LAME_SOURCES}
        ${CMAKE_SOURCE_DIR}/lame_jni.c)

target_include_directories(m4slame PRIVATE
        ${LAME_DIR}
        ${LAME_DIR}/mpglib)

target_compile_definitions(m4slame PRIVATE HAVE_CONFIG_H=1)

target_compile_options(m4slame PRIVATE
        -O2
        -fno-strict-aliasing
        -Wno-all
        -Wno-everything)

find_library(log-lib log)
target_link_libraries(m4slame ${log-lib} m)
