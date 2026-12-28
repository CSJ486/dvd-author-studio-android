cmake_minimum_required(VERSION 3.22.1)
project(mkisofs_android C)

set(CMAKE_C_STANDARD 99)

if(NOT DEFINED CDRTOOLS_SRC_DIR OR NOT EXISTS "${CDRTOOLS_SRC_DIR}/mkisofs/mkisofs.c")
    message(FATAL_ERROR "Set -DCDRTOOLS_SRC_DIR to the extracted cdrtools-3.02 source directory.")
endif()

if(NOT DEFINED COMPAT_INCLUDE_DIR OR NOT EXISTS "${COMPAT_INCLUDE_DIR}/android_api23_shims.h")
    message(FATAL_ERROR "Set -DCOMPAT_INCLUDE_DIR to native/patches/compat/include.")
endif()

if(NOT DEFINED COMPAT_LIB OR NOT EXISTS "${COMPAT_LIB}")
    message(FATAL_ERROR "Set -DCOMPAT_LIB to the compiled libandroid_compat.a path.")
endif()

# Helper: extract CFILES (including CFILES_* / Targets) from a cdrtools module makefile
function(collect_schily_cfiles MODULE_DIR OUT_VAR)
    set(collected "")
    set(candidate_files
        "${MODULE_DIR}/Targets"
        "${MODULE_DIR}/Targets.stdio"
        "${MODULE_DIR}/Makefile"
        "${MODULE_DIR}/Makefile.in"
    )
    foreach(mf IN LISTS candidate_files)
        if(EXISTS "${mf}")
            file(READ "${mf}" content)
            # Join line continuations
            string(REGEX REPLACE "\\\\\r?\n" " " joined "${content}")
            string(REPLACE "\r" "" joined "${joined}")
            string(REPLACE "\n" ";" lines "${joined}")
            foreach(line IN LISTS lines)
                if(line MATCHES "^[ \t]*CFILES[^=]*=[ \t]*(.*)$")
                    set(rhs "${CMAKE_MATCH_1}")
                    # Strip comments
                    string(REGEX REPLACE "#.*$" "" rhs "${rhs}")
                    separate_arguments(tokens UNIX_COMMAND "${rhs}")
                    foreach(tok IN LISTS tokens)
                        if(tok MATCHES "\\.c$")
                            if(EXISTS "${MODULE_DIR}/${tok}")
                                list(APPEND collected "${MODULE_DIR}/${tok}")
                            elseif(EXISTS "${MODULE_DIR}/stdio/${tok}")
                                list(APPEND collected "${MODULE_DIR}/stdio/${tok}")
                            endif()
                        endif()
                    endforeach()
                endif()
            endforeach()
        endif()
    endforeach()

    # Fallback: scan direct *.c if makefile didn't expose CFILES directly
    if(NOT collected)
        file(GLOB direct_c "${MODULE_DIR}/*.c")
        list(APPEND collected ${direct_c})
    endif()

    list(REMOVE_DUPLICATES collected)

    # Filter out non-POSIX platform-specific files or standalone test programs
    set(filtered "")
    foreach(src IN LISTS collected)
        get_filename_component(fname "${src}" NAME)
        if(NOT fname MATCHES "^(win32|dos|os2|vms|beos|amiga|macos|atari|next|sunos)"
           AND NOT fname MATCHES "(win32|dos|os2|vms|beos|amiga|_test|test_)\\.c$")
            list(APPEND filtered "${src}")
        endif()
    endforeach()

    set(${OUT_VAR} "${filtered}" PARENT_SCOPE)
endfunction()

# Collect sources from cdrtools-3.02 subdirectories
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/libschily" LIBSCHILY_SRCS)
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/libhfs_iso" LIBHFS_SRCS)
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/libunls" LIBUNLS_SRCS)
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/libdeflt" LIBDEFLT_SRCS)
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/libfind" LIBFIND_SRCS)
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/libsiconv" LIBSICONV_SRCS)
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/libfile" LIBFILE_SRCS)
collect_schily_cfiles("${CDRTOOLS_SRC_DIR}/mkisofs" MKISOFS_SRCS)

# Ensure libschily stdio wrappers are included if split into libschily/stdio/
if(EXISTS "${CDRTOOLS_SRC_DIR}/libschily/stdio")
    file(GLOB SCHILY_STDIO_SRCS "${CDRTOOLS_SRC_DIR}/libschily/stdio/*.c")
    foreach(f IN LISTS SCHILY_STDIO_SRCS)
        get_filename_component(fn "${f}" NAME)
        if(NOT fn MATCHES "test")
            list(APPEND LIBSCHILY_SRCS "${f}")
        endif()
    endforeach()
    list(REMOVE_DUPLICATES LIBSCHILY_SRCS)
endif()

# Exclude any duplicate diag/standalone mains from mkisofs/ if globbed
list(FILTER MKISOFS_SRCS EXCLUDE REGEX "/(diag|mkhybrid|devdump|isodump|isoinfo|isovfy|isodebug)\\.c$")

# Feature-detect platform time APIs against the active NDK sysroot
include(CheckSymbolExists)
include(CheckCSourceCompiles)
include(CMakePushCheckState)

check_symbol_exists(futimens "sys/stat.h" PLATFORM_HAS_FUTIMENS)
check_symbol_exists(utimensat "sys/stat.h" PLATFORM_HAS_UTIMENSAT)
check_c_source_compiles(
    "#include <sys/time.h>\nint main(void) { struct timezone tz = {0, 0}; return tz.tz_minuteswest; }\n"
    PLATFORM_HAS_STRUCT_TIMEZONE
)
check_c_source_compiles(
    "#include <time.h>\nint main(void) { struct timespec ts = {0, 0}; return (int)ts.tv_sec; }\n"
    PLATFORM_HAS_STRUCT_TIMESPEC
)

cmake_push_check_state(RESET)
set(CMAKE_REQUIRED_FLAGS "-std=gnu99")
set(CMAKE_REQUIRED_DEFINITIONS "-D_GNU_SOURCE")
set(CMAKE_REQUIRED_INCLUDES
    "${CMAKE_CURRENT_SOURCE_DIR}/include"
    "${COMPAT_INCLUDE_DIR}"
)
check_symbol_exists(getrusage "sys/resource.h" PLATFORM_HAS_GETRUSAGE)
check_c_source_compiles(
    "#include <sys/resource.h>\nint main(void) { struct rusage ru; ru.ru_utime.tv_sec = 0; ru.ru_stime.tv_usec = 0; return (int)ru.ru_utime.tv_sec; }\n"
    PLATFORM_HAS_STRUCT_RUSAGE
)
cmake_pop_check_state()

message(STATUS "Platform time probes: futimens=${PLATFORM_HAS_FUTIMENS}, utimensat=${PLATFORM_HAS_UTIMENSAT}, struct_timezone=${PLATFORM_HAS_STRUCT_TIMEZONE}, struct_timespec=${PLATFORM_HAS_STRUCT_TIMESPEC}")
message(STATUS "Platform resource probes: getrusage=${PLATFORM_HAS_GETRUSAGE}, struct_rusage=${PLATFORM_HAS_STRUCT_RUSAGE}")

if(PLATFORM_HAS_GETRUSAGE)
    add_compile_definitions(HAVE_GETRUSAGE=1)
endif()
if(PLATFORM_HAS_STRUCT_RUSAGE)
    add_compile_definitions(HAVE_STRUCT_RUSAGE=1)
endif()

if(PLATFORM_HAS_FUTIMENS)
    message(STATUS "Platform provides native futimens(); skipping libschily/futimens.c fallback")
    list(FILTER LIBSCHILY_SRCS EXCLUDE REGEX "/libschily/futimens\\.c$")
endif()

# Derive target triplet and Schily Makefile string macros cleanly via a generated header
# so CMake/Ninja never suffer nested shell-quote escaping issues.
if(DEFINED ANDROID_ABI AND NOT "${ANDROID_ABI}" STREQUAL "")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(SCHILY_HOST_CPU "aarch64")
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(SCHILY_HOST_CPU "x86_64")
    elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
        set(SCHILY_HOST_CPU "arm")
    elseif(ANDROID_ABI STREQUAL "x86")
        set(SCHILY_HOST_CPU "i386")
    else()
        set(SCHILY_HOST_CPU "${ANDROID_ABI}")
    endif()
elseif(CMAKE_SYSTEM_PROCESSOR)
    set(SCHILY_HOST_CPU "${CMAKE_SYSTEM_PROCESSOR}")
else()
    set(SCHILY_HOST_CPU "unknown")
endif()

if(ANDROID)
    set(SCHILY_HOST_VENDOR "android")
    set(SCHILY_HOST_OS "linux-android")
else()
    set(SCHILY_HOST_VENDOR "unknown")
    if(CMAKE_SYSTEM_NAME)
        string(TOLOWER "${CMAKE_SYSTEM_NAME}" SCHILY_HOST_OS)
    else()
        set(SCHILY_HOST_OS "unknown")
    endif()
endif()

set(SCHILY_INS_BASE "/usr")
set(SCHILY_INS_RBASE "")
set(SCHILY_TEXT_DOMAIN "mkisofs")
set(SCHILY_MAGIC "/etc/magic")
set(SCHILY_DEV_NULL "/dev/null")
set(SCHILY_DEV_TTY "/dev/tty")
set(SCHILY_DEV_ZERO "/dev/zero")

set(SCHILY_GENERATED_INCLUDE_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated_include")
file(MAKE_DIRECTORY "${SCHILY_GENERATED_INCLUDE_DIR}")
file(WRITE "${SCHILY_GENERATED_INCLUDE_DIR}/schily_build_defs.h"
"#ifndef SCHILY_CMAKE_BUILD_DEFS_H
#define SCHILY_CMAKE_BUILD_DEFS_H

#ifndef HOST_CPU
#define HOST_CPU \"${SCHILY_HOST_CPU}\"
#endif
#ifndef HOST_VENDOR
#define HOST_VENDOR \"${SCHILY_HOST_VENDOR}\"
#endif
#ifndef HOST_OS
#define HOST_OS \"${SCHILY_HOST_OS}\"
#endif
#ifndef HOST_SUB
#define HOST_SUB \"\"
#endif
#ifndef INS_BASE
#define INS_BASE \"${SCHILY_INS_BASE}\"
#endif
#ifndef INS_RBASE
#define INS_RBASE \"${SCHILY_INS_RBASE}\"
#endif
#ifndef TEXT_DOMAIN
#define TEXT_DOMAIN \"${SCHILY_TEXT_DOMAIN}\"
#endif
#ifndef MAGIC
#define MAGIC \"${SCHILY_MAGIC}\"
#endif
#ifndef DEV_NULL
#define DEV_NULL \"${SCHILY_DEV_NULL}\"
#endif
#ifndef DEV_TTY
#define DEV_TTY \"${SCHILY_DEV_TTY}\"
#endif
#ifndef DEV_ZERO
#define DEV_ZERO \"${SCHILY_DEV_ZERO}\"
#endif

#endif
")

set(SCHILY_TRIPLET_TEST_C "${SCHILY_GENERATED_INCLUDE_DIR}/test_triplet.c")
file(WRITE "${SCHILY_TRIPLET_TEST_C}"
[[#include "schily_build_defs.h"
int main(void) {
    const char *cpu = HOST_CPU;
    const char *vendor = HOST_VENDOR;
    const char *os = HOST_OS;
    const char *base = INS_BASE;
    const char *rbase = INS_RBASE;
    const char *dom = TEXT_DOMAIN;
    const char *mag = MAGIC;
    const char *devnull = DEV_NULL;
    return (cpu[0] == '\0') + (vendor[0] == '\0') + (os[0] == '\0')
         + (base[0] == '\0') + (rbase[0] != '\0') + (dom[0] == '\0') + (mag[0] == '\0')
         + (devnull[0] == '\0');
}
]])

try_compile(
    SCHILY_HAS_HOST_TRIPLET_DEFS
    "${CMAKE_CURRENT_BINARY_DIR}"
    "${SCHILY_TRIPLET_TEST_C}"
    CMAKE_FLAGS "-DINCLUDE_DIRECTORIES=${SCHILY_GENERATED_INCLUDE_DIR}"
    OUTPUT_VARIABLE SCHILY_TRIPLET_TEST_OUTPUT
)
if(NOT SCHILY_HAS_HOST_TRIPLET_DEFS)
    message(FATAL_ERROR "Failed to verify HOST_CPU/HOST_VENDOR/HOST_OS definitions for cdrtools:\n${SCHILY_TRIPLET_TEST_OUTPUT}")
endif()
message(STATUS "Target triplet defs: HOST_CPU=${SCHILY_HOST_CPU}, HOST_VENDOR=${SCHILY_HOST_VENDOR}, HOST_OS=${SCHILY_HOST_OS}")

# Common include paths: Android xconfig/align/avoffset and API 23 compat headers FIRST
# Note: Do NOT use BEFORE with multiple arguments — CMake prepends items one-by-one and reverses their order.
include_directories(
    "${SCHILY_GENERATED_INCLUDE_DIR}"
    "${CMAKE_CURRENT_SOURCE_DIR}/include"
    "${COMPAT_INCLUDE_DIR}"
    "${CDRTOOLS_SRC_DIR}/include"
    "${CDRTOOLS_SRC_DIR}/libschily"
    "${CDRTOOLS_SRC_DIR}/libhfs_iso"
    "${CDRTOOLS_SRC_DIR}/libunls"
    "${CDRTOOLS_SRC_DIR}/libdeflt"
    "${CDRTOOLS_SRC_DIR}/libfind"
    "${CDRTOOLS_SRC_DIR}/libsiconv"
    "${CDRTOOLS_SRC_DIR}/mkisofs"
    "${CDRTOOLS_SRC_DIR}/libfile"
)

add_compile_definitions(
    _GNU_SOURCE
    _FILE_OFFSET_BITS=64
    _LARGEFILE_SOURCE
    _LARGEFILE64_SOURCE
    PROTOTYPES
    USE_LARGEFILES=1
    USE_LIBSCHILY
    SORTING
    JOLIET
    ROCK
    UDF
    APPLE_HYB
    DVD_VIDEO
    DVD_AUD_VID
    USE_FIND
    USE_ICONV
    ABORT_DEEP_ISO_ONLY
)

add_compile_options(
    -fPIE
    -O2
    "SHELL:-include \"${SCHILY_GENERATED_INCLUDE_DIR}/schily_build_defs.h\""
    "SHELL:-include \"${COMPAT_INCLUDE_DIR}/android_api23_shims.h\""
    -Wno-implicit-function-declaration
    -Wno-implicit-int
    -Wno-int-conversion
    -Wno-deprecated-non-prototype
    -Wno-incompatible-pointer-types
    -Wno-unused-parameter
    -Wno-sign-compare
)

# Static support libraries
add_library(schily STATIC ${LIBSCHILY_SRCS})

set(SCHILY_DEPS schily)

if(LIBHFS_SRCS)
    add_library(hfs_iso STATIC ${LIBHFS_SRCS})
    list(APPEND SCHILY_DEPS hfs_iso)
endif()

if(LIBUNLS_SRCS)
    add_library(unls STATIC ${LIBUNLS_SRCS})
    list(APPEND SCHILY_DEPS unls)
endif()

if(LIBDEFLT_SRCS)
    add_library(deflt STATIC ${LIBDEFLT_SRCS})
    list(APPEND SCHILY_DEPS deflt)
endif()

if(LIBFIND_SRCS)
    add_library(find_schily STATIC ${LIBFIND_SRCS})
    list(APPEND SCHILY_DEPS find_schily)
endif()

if(LIBSICONV_SRCS)
    add_library(siconv STATIC ${LIBSICONV_SRCS})
    list(APPEND SCHILY_DEPS siconv)
endif()

if(LIBFILE_SRCS)
    add_library(file_magic STATIC ${LIBFILE_SRCS})
    list(APPEND SCHILY_DEPS file_magic)
endif()

# PIE executable disguised as libmkisofs.so for ProcessBuilder execution on Android API 23+
add_executable(mkisofs_bin ${MKISOFS_SRCS})
set_target_properties(mkisofs_bin PROPERTIES
    OUTPUT_NAME "mkisofs"
    PREFIX "lib"
    SUFFIX ".so"
)

target_link_options(mkisofs_bin PRIVATE
    -pie
    -Wl,-z,max-page-size=16384
)

# Link twice / wrap archives cleanly for mutual symbols between libschily and libfind/hfs
target_link_libraries(mkisofs_bin PRIVATE
    ${SCHILY_DEPS}
    schily
    "${COMPAT_LIB}"
    m
    z
    c
)
