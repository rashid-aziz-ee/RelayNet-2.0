cmake_minimum_required(VERSION 3.22.1)

project("codec2_jni")

add_library(
        codec2_jni
        SHARED
        codec2_jni.c
)

find_library(
        log-lib
        log
)

target_link_libraries(
        codec2_jni
        ${log-lib}
)
