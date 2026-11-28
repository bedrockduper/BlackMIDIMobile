cmake_minimum_required(VERSION 3.22.1)
project("blackmidi")

find_package(oboe REQUIRED CONFIG)

add_library(blackmidi SHARED
    native-lib.cpp
)

target_link_libraries(blackmidi
    oboe::oboe
    android
    log
)
