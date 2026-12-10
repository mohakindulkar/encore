cmake_minimum_required(VERSION 3.22)
project(encoreusb C)

add_library(encoreusb SHARED usbaudio.c)
target_compile_options(encoreusb PRIVATE -O2 -Wall)
target_link_libraries(encoreusb log)
target_link_options(encoreusb PRIVATE "-Wl,-z,max-page-size=16384")
