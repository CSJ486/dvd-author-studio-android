cmake_minimum_required(VERSION 3.18.1)
project("dvdauthorstudio" LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include_directories(${CMAKE_CURRENT_SOURCE_DIR}/include)

find_library(log-lib log)
find_library(android-lib android)

set(FFMPEG_DIR "${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg/${ANDROID_ABI}")
set(FFMPEG_LIBS "")
set(HAVE_FFMPEG FALSE)

if(EXISTS "${FFMPEG_DIR}/lib/libavcodec.so")
    message(STATUS "Linking prebuilt FFmpeg for ${ANDROID_ABI} from ${FFMPEG_DIR}")
    set(HAVE_FFMPEG TRUE)
    include_directories("${FFMPEG_DIR}/include")
    foreach(FFLIB avutil swresample swscale avcodec avformat avfilter avdevice)
        if(EXISTS "${FFMPEG_DIR}/lib/lib${FFLIB}.so")
            add_library(${FFLIB} SHARED IMPORTED)
            set_target_properties(${FFLIB} PROPERTIES
                IMPORTED_LOCATION "${FFMPEG_DIR}/lib/lib${FFLIB}.so"
            )
            list(APPEND FFMPEG_LIBS ${FFLIB})
        endif()
    endforeach()
endif()

# 1. Core engine library
add_library(dvdengine SHARED
    dvd_engine.cpp
    dvd_validation.cpp
    dvd_metadata.cpp
    dvd_progress.cpp
)
target_link_libraries(dvdengine ${FFMPEG_LIBS} ${log-lib})

# 2. FFmpeg media converter library
add_library(dvdconverter SHARED dvd_converter.cpp)
target_link_libraries(dvdconverter dvdengine ${FFMPEG_LIBS} ${log-lib})

# 3. DVD-Video authoring library
add_library(dvdvideo SHARED dvd_video_author.cpp dvd_chapter_manager.cpp)
target_link_libraries(dvdvideo dvdconverter dvdengine ${log-lib})

# 4. DVD-Audio authoring library
add_library(dvdaudio SHARED dvd_audio_author.cpp)
target_link_libraries(dvdaudio dvdconverter dvdengine ${log-lib})

# 5. DVD Menu engine library
add_library(dvdmenu SHARED dvd_menu_engine.cpp)
target_link_libraries(dvdmenu dvdconverter dvdengine ${log-lib})

# 6. DVD Manager & ISO library
add_library(dvdmanager SHARED dvd_manager.cpp dvd_iso_engine.cpp)
target_link_libraries(dvdmanager dvdvideo dvdaudio dvdmenu dvdengine ${log-lib})

# 7. JNI Bridge library
add_library(dvdbridge SHARED native_bridge.cpp)
target_link_libraries(dvdbridge
    dvdmanager
    dvdvideo
    dvdaudio
    dvdmenu
    dvdconverter
    dvdengine
    ${FFMPEG_LIBS}
    ${log-lib}
    ${android-lib}
)

if(HAVE_FFMPEG)
    foreach(TGT dvdengine dvdconverter dvdvideo dvdaudio dvdmenu dvdmanager dvdbridge)
        target_compile_definitions(${TGT} PRIVATE HAVE_FFMPEG=1)
    endforeach()
endif()

# 16KB ELF alignment support on modern Android
foreach(TGT dvdengine dvdconverter dvdvideo dvdaudio dvdmenu dvdmanager dvdbridge)
    target_link_options(${TGT} PRIVATE "-Wl,-z,max-page-size=16384")
endforeach()
