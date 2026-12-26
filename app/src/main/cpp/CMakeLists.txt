cmake_minimum_required(VERSION 3.22.1)
project(dvdcore LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(dvdcore SHARED
    src/dvd_capacity.cpp
    src/dvd_compliance.cpp
    src/dvd_chapters.cpp
    src/dvd_presets.cpp
    src/dvd_xml.cpp
    src/dvd_jni.cpp
)

target_include_directories(dvdcore PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/include"
)

target_compile_options(dvdcore PRIVATE
    -O2
    -Wall
    -Wextra
    -Werror
)

target_link_options(dvdcore PRIVATE
    -Wl,-z,max-page-size=16384
)

find_library(log-lib log)
target_link_libraries(dvdcore PRIVATE ${log-lib})
