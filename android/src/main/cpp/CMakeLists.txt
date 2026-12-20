cmake_minimum_required(VERSION 3.22)
project(vision C)

find_program(RUSTC rustc HINTS "$ENV{HOME}/.cargo/bin" NO_CMAKE_FIND_ROOT_PATH REQUIRED)
set(KERNEL_SRC "${CMAKE_CURRENT_SOURCE_DIR}/../rust/pixels.rs")
set(KERNEL_LIB "${CMAKE_CURRENT_BINARY_DIR}/libroad_pixels.a")
add_custom_command(OUTPUT "${KERNEL_LIB}"
    COMMAND "${RUSTC}" --crate-name road_pixels --edition=2021 --crate-type staticlib
            --target aarch64-linux-android -C panic=abort -C opt-level=3 -C codegen-units=1
            -C relocation-model=pic "${KERNEL_SRC}" -o "${KERNEL_LIB}"
    DEPENDS "${KERNEL_SRC}"
    VERBATIM)
add_custom_target(road_pixels DEPENDS "${KERNEL_LIB}")
add_library(vision SHARED vision.c)
add_dependencies(vision road_pixels)
target_link_libraries(vision PRIVATE "${KERNEL_LIB}")
target_compile_options(vision PRIVATE -O3 -Wall -Wextra -Werror)
target_link_options(vision PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")
