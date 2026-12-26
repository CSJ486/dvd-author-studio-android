cmake_minimum_required(VERSION 3.18.1)
project("dvdauthorstudio" LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include_directories(${CMAKE_CURRENT_SOURCE_DIR}/include)

find_library(log-lib log)
find_library(android-lib android)

# Core logical native module targets requested by architecture:
add_library(dvdengine SHARED dvd_engine.cpp dvd_validation.cpp)
target_link_libraries(dvdengine ${log-lib})

add_library(dvdbridge SHARED native_bridge.cpp)
target_link_libraries(dvdbridge dvdengine ${log-lib} ${android-lib})

# Optional integration hooks when prebuilt FFmpeg / dvdauthor / dvda-author are placed under cpp/
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg/${ANDROID_ABI}/lib/libavcodec.so")
    message(STATUS "Found prebuilt FFmpeg for ${ANDROID_ABI}")
    target_compile_definitions(dvdengine PRIVATE HAVE_FFMPEG=1)
    include_directories(${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg/${ANDROID_ABI}/include)
endif()
