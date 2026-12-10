cmake_minimum_required(VERSION 3.22.1)
project(micctl C)

add_executable(micctl micctl.c)

target_compile_options(micctl PRIVATE -Wall -Wextra -O2)

set_target_properties(micctl PROPERTIES
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
    PREFIX "lib"
    OUTPUT_NAME "micctl"
    SUFFIX ".so"
)
