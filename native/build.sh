#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
if [ -f "${SCRIPT_DIR}/versions.conf" ]; then
    # shellcheck disable=SC1091
    source "${SCRIPT_DIR}/versions.conf"
elif [ -f "${SCRIPT_DIR}/versions.env" ]; then
    # shellcheck disable=SC1091
    source "${SCRIPT_DIR}/versions.env"
else
    echo "WARN: Neither versions.conf nor versions.env found; using built-in pinned versions."
    ANDROID_API="23"
    NDK_VERSION="28.2.13676358"
    CMAKE_VERSION="3.22.1"
    TARGET_ABIS="arm64-v8a armeabi-v7a x86_64"
    PAGE_SIZE_LDFLAGS="-Wl,-z,max-page-size=16384"
    FFMPEG_REPO="https://github.com/FFmpeg/FFmpeg.git"
    FFMPEG_REF="n8.1.2"
    DAV1D_REPO="https://github.com/videolan/dav1d.git"
    DAV1D_REF="1.5.1"
    LIBXML2_REPO="https://github.com/GNOME/libxml2.git"
    LIBXML2_REF="v2.13.9"
    LIBPNG_REPO="https://github.com/pnggroup/libpng.git"
    LIBPNG_REF="v1.6.47"
    LIBOGG_REPO="https://github.com/xiph/ogg.git"
    LIBOGG_REF="v1.3.6"
    FLAC_REPO="https://github.com/xiph/flac.git"
    FLAC_REF="1.5.0"
    DVDAUTHOR_REPO="https://github.com/ldo/dvdauthor.git"
    DVDAUTHOR_REF="0.7.2"
    DVDA_AUTHOR_REPO="https://github.com/fabnicol/dvda-author.git"
    DVDA_AUTHOR_REF="master"
    CDRTOOLS_VERSION="3.02a09"
    CDRTOOLS_FALLBACK_URL="https://downloads.sourceforge.net/project/cdrtools/alpha/cdrtools-3.02a09.tar.bz2"
    CDRTOOLS_MIRROR_URL="https://fossies.org/linux/misc/cdrtools-3.02a09.tar.bz2"
fi

SRC_DIR="${SCRIPT_DIR}/.src"
BUILD_ROOT="${SCRIPT_DIR}/.build"
LICENSES_DIR="${ROOT_DIR}/THIRD_PARTY_LICENSES"
COMPAT_DIR="${SCRIPT_DIR}/patches/compat"
MKISOFS_CMAKE_DIR="${SCRIPT_DIR}/mkisofs_cmake"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"

mkdir -p "${SRC_DIR}" "${BUILD_ROOT}" "${LICENSES_DIR}"

resolve_sdk_and_ndk() {
    SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
    if [ -z "${ANDROID_NDK_HOME:-}" ]; then
        if [ -d "${SDK_ROOT}/ndk/${NDK_VERSION}" ]; then
            ANDROID_NDK_HOME="${SDK_ROOT}/ndk/${NDK_VERSION}"
        elif [ -d "${SDK_ROOT}/ndk" ]; then
            ANDROID_NDK_HOME="$(find "${SDK_ROOT}/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1 || true)"
        fi
    fi

    if [ -z "${ANDROID_NDK_HOME:-}" ] || [ ! -d "${ANDROID_NDK_HOME}" ]; then
        echo "ERROR: ANDROID_NDK_HOME not found (expected NDK ${NDK_VERSION} under ${SDK_ROOT}/ndk)."
        exit 1
    fi

    TOOLCHAIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/linux-x86_64"
    if [ ! -d "${TOOLCHAIN}" ]; then
        echo "ERROR: NDK LLVM toolchain not found at ${TOOLCHAIN}"
        exit 1
    fi

    CMAKE_BIN=""
    if [ -x "${SDK_ROOT}/cmake/${CMAKE_VERSION}/bin/cmake" ]; then
        CMAKE_BIN="${SDK_ROOT}/cmake/${CMAKE_VERSION}/bin/cmake"
    else
        CMAKE_BIN="$(command -v cmake || true)"
    fi
    if [ -z "${CMAKE_BIN}" ]; then
        echo "ERROR: cmake not found."
        exit 1
    fi

    for cmd in git meson ninja nasm autoconf automake libtoolize flex bison pkg-config python3 curl tar bzip2; do
        if ! command -v "${cmd}" >/dev/null 2>&1; then
            echo "ERROR: Required host tool '${cmd}' is missing."
            exit 1
        fi
    done

    echo "Using ANDROID_NDK_HOME=${ANDROID_NDK_HOME}"
    echo "Using CMAKE_BIN=${CMAKE_BIN}"
}

fetch_git() {
    local name="$1"
    local repo="$2"
    local ref="$3"
    local dest="${SRC_DIR}/${name}"

    if [ -d "${dest}/.git" ]; then
        echo "=== Reusing cached ${name} (${ref}) ==="
        return
    fi

    echo "=== Fetching ${name} @ ${ref} ==="
    rm -rf "${dest}"
    if git clone --depth 1 --branch "${ref}" "${repo}" "${dest}" 2>/dev/null; then
        :
    else
        git clone "${repo}" "${dest}"
        git -C "${dest}" checkout "${ref}"
    fi
    echo "${name} resolved commit: $(git -C "${dest}" rev-parse HEAD)"
}

prepare_cdrtools_source() {
    local dest="${SRC_DIR}/cdrtools"
    if [ -f "${dest}/mkisofs/mkisofs.c" ]; then
        echo "=== Reusing cached cdrtools source ==="
        return
    fi
    rm -rf "${dest}"
    mkdir -p "${dest}"

    # 1. Check if fabnicol/dvda-author bundles a cdrtools tree or tarball
    local dvda_src="${SRC_DIR}/dvda-author"
    local bundled_dir
    bundled_dir="$(find "${dvda_src}" -maxdepth 3 -type f -path '*/mkisofs/mkisofs.c' | head -n 1 || true)"
    if [ -n "${bundled_dir}" ]; then
        local cdr_root
        cdr_root="$(dirname "$(dirname "${bundled_dir}")")"
        echo "=== Using cdrtools bundled inside dvda-author (${cdr_root}) ==="
        cp -a "${cdr_root}/." "${dest}/"
        return
    fi

    local bundled_tar
    bundled_tar="$(find "${dvda_src}" -maxdepth 3 -type f \( -name 'cdrtools-*.tar.*' -o -name 'mkisofs-*.tar.*' \) | head -n 1 || true)"
    if [ -n "${bundled_tar}" ]; then
        echo "=== Extracting cdrtools tarball bundled inside dvda-author (${bundled_tar}) ==="
        tar -xf "${bundled_tar}" --strip-components=1 -C "${dest}"
        return
    fi

    # 2. Fetch pinned cdrtools 3.02 tarball from upstream mirror
    local archive="${SRC_DIR}/cdrtools-${CDRTOOLS_VERSION}.tar.bz2"
    if [ ! -f "${archive}" ]; then
        echo "=== Downloading cdrtools ${CDRTOOLS_VERSION} ==="
        if ! curl -fsSL -L -o "${archive}" "${CDRTOOLS_FALLBACK_URL}"; then
            echo "Primary URL failed, trying mirror..."
            curl -fsSL -L -o "${archive}" "${CDRTOOLS_MIRROR_URL}"
        fi
    fi
    tar -xjf "${archive}" --strip-components=1 -C "${dest}"
}

prepare_all_sources() {
    fetch_git "ffmpeg" "${FFMPEG_REPO}" "${FFMPEG_REF}"
    fetch_git "dav1d" "${DAV1D_REPO}" "${DAV1D_REF}"
    fetch_git "libxml2" "${LIBXML2_REPO}" "${LIBXML2_REF}"
    fetch_git "libpng" "${LIBPNG_REPO}" "${LIBPNG_REF}"
    fetch_git "libogg" "${LIBOGG_REPO}" "${LIBOGG_REF}"
    fetch_git "flac" "${FLAC_REPO}" "${FLAC_REF}"
    fetch_git "dvdauthor" "${DVDAUTHOR_REPO}" "${DVDAUTHOR_REF}"
    fetch_git "dvda-author" "${DVDA_AUTHOR_REPO}" "${DVDA_AUTHOR_REF}"
    prepare_cdrtools_source

    # Copy upstream license files for in-app Open-Source Licenses & compliance
    cp -f "${SRC_DIR}/ffmpeg/COPYING.GPLv3" "${LICENSES_DIR}/FFMPEG_COPYING.GPLv3.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/ffmpeg/LICENSE.md" "${LICENSES_DIR}/FFMPEG_LICENSE.md" 2>/dev/null || true
    cp -f "${SRC_DIR}/dav1d/COPYING" "${LICENSES_DIR}/DAV1D_COPYING.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/libxml2/Copyright" "${LICENSES_DIR}/LIBXML2_Copyright.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/libpng/LICENSE" "${LICENSES_DIR}/LIBPNG_LICENSE.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/libogg/COPYING" "${LICENSES_DIR}/LIBOGG_COPYING.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/flac/COPYING.Xiph" "${LICENSES_DIR}/FLAC_COPYING.Xiph.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/dvdauthor/COPYING" "${LICENSES_DIR}/DVDAUTHOR_COPYING.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/dvda-author/COPYING" "${LICENSES_DIR}/DVDA_AUTHOR_COPYING.txt" 2>/dev/null || true
    cp -f "${SRC_DIR}/cdrtools/COPYING" "${LICENSES_DIR}/CDRTOOLS_COPYING.txt" 2>/dev/null || true

    # Apply source patches once
    python3 "${SCRIPT_DIR}/patches/apply_patches.py" --target ffmpeg --src "${SRC_DIR}/ffmpeg"
    python3 "${SCRIPT_DIR}/patches/apply_patches.py" --target dvdauthor --src "${SRC_DIR}/dvdauthor"
    python3 "${SCRIPT_DIR}/patches/apply_patches.py" --target dvda-author --src "${SRC_DIR}/dvda-author"
    python3 "${SCRIPT_DIR}/patches/apply_patches.py" --target cdrtools --src "${SRC_DIR}/cdrtools"

    # Regenerate autotools scripts once for dvdauthor and dvda-author
    if [ ! -f "${SRC_DIR}/dvdauthor/configure" ]; then
        echo "=== Generating configure for dvdauthor ==="
        (
            cd "${SRC_DIR}/dvdauthor"
            mkdir -p autotools
            if [ -f /usr/share/gettext/config.rpath ]; then
                cp -f /usr/share/gettext/config.rpath autotools/
            fi
            autoreconf -fi
        )
    fi

    if [ ! -f "${SRC_DIR}/dvda-author/configure" ] \
        || [ ! -f "${SRC_DIR}/dvda-author/config.h.in" ] \
        || grep -qE '^[[:space:]]*(LT_INIT|AM_PROG_LIBTOOL|AC_PROG_LIBTOOL)\b' "${SRC_DIR}/dvda-author/configure"; then
        echo "=== Regenerating autotools (configure + config.h.in) for dvda-author ==="
        (
            cd "${SRC_DIR}/dvda-author"
            libtoolize --force --copy
            if [ -d m4 ]; then
                aclocal --force -I m4
            else
                aclocal --force
            fi
            autoheader --force
            autoconf --force
            if [ -f Makefile.am ]; then
                automake --add-missing --copy --force-missing
            fi
        )
        python3 "${SCRIPT_DIR}/patches/apply_patches.py" --target dvda-author --src "${SRC_DIR}/dvda-author"
    fi
    if [ ! -f "${SRC_DIR}/dvda-author/config.h.in" ]; then
        echo "ERROR: dvda-author config.h.in is still missing after autotools regeneration."
        exit 1
    fi
    if grep -qE '^[[:space:]]*(LT_INIT|AM_PROG_LIBTOOL|AC_PROG_LIBTOOL)\b' "${SRC_DIR}/dvda-author/configure"; then
        echo "ERROR: dvda-author configure still contains unexpanded libtool macro."
        exit 1
    fi
    ensure_autotools_aux_files "${SRC_DIR}/dvda-author"
}

ensure_autotools_aux_files() {
    local src="$1"
    local aux_dirs
    aux_dirs="$(python3 - "${src}" <<'PY'
import re
import sys
from pathlib import Path

src = Path(sys.argv[1])
found = []

def add_dir(raw: str) -> None:
    d = raw.strip().strip("[]'\"").rstrip("/")
    if not d:
        d = "."
    p = Path(d)
    if p.is_absolute() or ".." in p.parts:
        return
    norm = "." if d in (".", "./") else str(p)
    if norm not in found:
        found.append(norm)

cfg = src / "configure"
if cfg.exists():
    txt = cfg.read_text(encoding="utf-8", errors="replace")
    m = re.search(
        r"""for\s+ac_dir\s+in\s+["']?\$srcdir["']?(?:/([^"'\s;]+))?""",
        txt,
    )
    if m:
        add_dir(m.group(1) or ".")

cfg_ac = src / "configure.ac"
if cfg_ac.exists():
    txt = cfg_ac.read_text(encoding="utf-8", errors="replace")
    for m in re.finditer(r"""AC_CONFIG_AUX_DIR\s*\(\s*\[?\s*([^\]\)\s,'"]+)\s*\]?\s*\)""", txt):
        add_dir(m.group(1))

if not found:
    found.append(".")

print("\n".join(found))
PY
)"

    local am_libdir=""
    if command -v automake >/dev/null 2>&1; then
        am_libdir="$(automake --print-libdir 2>/dev/null || true)"
    fi

    find_aux_file() {
        local fname="$1"
        local cand
        for cand in \
            "${am_libdir:+${am_libdir}/${fname}}" \
            "/usr/share/misc/${fname}" \
            "/usr/share/libtool/build-aux/${fname}" \
            "${SRC_DIR}/dvdauthor/autotools/${fname}"
        do
            if [ -n "${cand}" ] && [ -f "${cand}" ]; then
                echo "${cand}"
                return 0
            fi
        done
        return 1
    }

    local rel_dir target_dir fname helper
    while IFS= read -r rel_dir; do
        [ -z "${rel_dir}" ] && continue
        target_dir="${src}/${rel_dir}"
        mkdir -p "${target_dir}"
        echo "=== Ensuring autotools aux files in ${target_dir} ==="

        # Always refresh config.guess and config.sub when available so Android triplets parse cleanly
        for fname in config.guess config.sub; do
            if helper="$(find_aux_file "${fname}")"; then
                cp -f "${helper}" "${target_dir}/${fname}"
                chmod +x "${target_dir}/${fname}"
            fi
        done

        # Copy install-sh and common helper scripts if missing
        for fname in install-sh compile missing depcomp ar-lib; do
            if [ ! -f "${target_dir}/${fname}" ]; then
                if helper="$(find_aux_file "${fname}")"; then
                    cp -f "${helper}" "${target_dir}/${fname}"
                    chmod +x "${target_dir}/${fname}"
                fi
            fi
        done

        for fname in install-sh config.guess config.sub; do
            if [ ! -f "${target_dir}/${fname}" ]; then
                echo "ERROR: Could not locate ${fname} to populate ${target_dir}"
                exit 1
            fi
        done
    done <<< "${aux_dirs}"

    if [ -f "${src}/configure" ]; then
        chmod +x "${src}/configure"
        if [ -f "${src}/configure.ac" ] && [ "${src}/configure.ac" -nt "${src}/configure" ]; then
            touch "${src}/configure"
        fi
    fi
}

build_compat() {
    local abi="$1"
    local sysroot="$2"
    local obj_dir="${BUILD_ROOT}/compat/${abi}"
    mkdir -p "${obj_dir}" "${sysroot}/lib/pkgconfig" "${sysroot}/include/compat"
    cp -rf "${COMPAT_DIR}/include/." "${sysroot}/include/compat/"

    # Copy NDK zlib headers so they are discoverable in sysroot include
    if [ -f "${TOOLCHAIN}/sysroot/usr/include/zlib.h" ]; then
        cp -f "${TOOLCHAIN}/sysroot/usr/include/zlib.h" "${sysroot}/include/"
    fi
    if [ -f "${TOOLCHAIN}/sysroot/usr/include/zconf.h" ]; then
        cp -f "${TOOLCHAIN}/sysroot/usr/include/zconf.h" "${sysroot}/include/"
    fi

    # Generate standard zlib.pc for pkg-config consumers (libpng.pc, libxml-2.0.pc)
    cat > "${sysroot}/lib/pkgconfig/zlib.pc" <<EOF
prefix=${sysroot}
exec_prefix=\${prefix}
libdir=\${prefix}/lib
sharedlibdir=\${prefix}/lib
includedir=${TOOLCHAIN}/sysroot/usr/include

Name: zlib
Description: zlib compression library for Android NDK
Version: 1.3.1
Requires:
Libs: -lz
Cflags: -I\${includedir}
EOF

    "${CC}" -fPIE -fPIC -O2 -Wall -Wextra -Werror \
        -I"${sysroot}/include/compat" \
        -c "${COMPAT_DIR}/src/android_compat.c" \
        -o "${obj_dir}/android_compat.o"
    "${AR}" rcs "${sysroot}/lib/libandroid_compat.a" "${obj_dir}/android_compat.o"
    "${RANLIB}" "${sysroot}/lib/libandroid_compat.a"
}

build_dav1d() {
    local abi="$1"
    local sysroot="$2"
    local meson_family="$3"
    local meson_cpu="$4"
    local bdir="${BUILD_ROOT}/dav1d/${abi}"
    local cross_file="${bdir}/android-cross.txt"

    if [ -f "${sysroot}/lib/libdav1d.a" ]; then
        echo "=== Skipping dav1d (${abi}), already built ==="
        return
    fi

    echo "=== Building dav1d (${abi}) ==="
    rm -rf "${bdir}"
    mkdir -p "${bdir}"
    cat > "${cross_file}" <<EOF
[binaries]
c = '${CC}'
cpp = '${CXX}'
ar = '${AR}'
strip = '${STRIP}'
pkg-config = 'pkg-config'

[host_machine]
system = 'android'
cpu_family = '${meson_family}'
cpu = '${meson_cpu}'
endian = 'little'
EOF

    meson setup "${bdir}" "${SRC_DIR}/dav1d" \
        --cross-file "${cross_file}" \
        --prefix="${sysroot}" \
        --libdir="lib" \
        --default-library=static \
        --buildtype=release \
        -Denable_tools=false \
        -Denable_tests=false
    ninja -C "${bdir}" -j"${JOBS}"
    ninja -C "${bdir}" install
}

cmake_build_static() {
    local name="$1"
    local abi="$2"
    local src="$3"
    local sysroot="$4"
    shift 4
    local bdir="${BUILD_ROOT}/${name}/${abi}"

    echo "=== Building ${name} (${abi}) ==="
    rm -rf "${bdir}"
    export PKG_CONFIG_LIBDIR="${sysroot}/lib/pkgconfig"
    export PKG_CONFIG_PATH="${sysroot}/lib/pkgconfig"
    "${CMAKE_BIN}" -S "${src}" -B "${bdir}" \
        -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="${ANDROID_NDK_HOME}/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="${abi}" \
        -DANDROID_PLATFORM="android-${ANDROID_API}" \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
        -DCMAKE_INSTALL_PREFIX="${sysroot}" \
        -DCMAKE_INSTALL_LIBDIR="lib" \
        -DCMAKE_PREFIX_PATH="${sysroot}" \
        -DCMAKE_FIND_ROOT_PATH="${sysroot}" \
        "$@"
    "${CMAKE_BIN}" --build "${bdir}" -j"${JOBS}"
    "${CMAKE_BIN}" --install "${bdir}"
}

build_ffmpeg() {
    local abi="$1"
    local triple="$2"
    local arch="$3"
    local cpu="$4"
    local sysroot="$5"
    local jnilibs="$6"
    local bdir="${BUILD_ROOT}/ffmpeg/${abi}"

    echo "=== Building FFmpeg ${FFMPEG_REF} (${abi}) ==="
    rm -rf "${bdir}"
    mkdir -p "${bdir}"
    (
        cd "${bdir}"
        export PKG_CONFIG_LIBDIR="${sysroot}/lib/pkgconfig"
        export PKG_CONFIG_PATH="${sysroot}/lib/pkgconfig"
        "${SRC_DIR}/ffmpeg/configure" \
            --prefix="${sysroot}" \
            --target-os=android \
            --arch="${arch}" \
            --cpu="${cpu}" \
            --enable-cross-compile \
            --cross-prefix="${TOOLCHAIN}/bin/${triple}-" \
            --cc="${CC}" \
            --cxx="${CXX}" \
            --ar="${AR}" \
            --ranlib="${RANLIB}" \
            --strip="${STRIP}" \
            --nm="${NM}" \
            --pkg-config=pkg-config \
            --pkg-config-flags="--static" \
            --sysroot="${TOOLCHAIN}/sysroot" \
            --enable-static \
            --disable-shared \
            --enable-pic \
            --enable-pthreads \
            --enable-zlib \
            --enable-gpl \
            --enable-version3 \
            --enable-libdav1d \
            --enable-ffmpeg \
            --enable-ffprobe \
            --disable-ffplay \
            --disable-doc \
            --enable-avdevice \
            --disable-indevs \
            --disable-outdevs \
            --enable-indev=lavfi \
            --extra-cflags="-I${sysroot}/include -fPIE -O2" \
            --extra-ldflags="-L${sysroot}/lib -pie ${PAGE_SIZE_LDFLAGS}"

        # Verify required encoders, muxers, lavfi input device, and filters were enabled by configure
        local enc key
        for enc in mpeg2video ac3 mp2 pcm_dvd dca flac mlp png; do
            key="CONFIG_$(echo "${enc}" | tr '[:lower:]' '[:upper:]')_ENCODER"
            if ! grep -q "^${key}=yes" ffbuild/config.mak; then
                echo "ERROR: FFmpeg encoder '${enc}' (${key}) is NOT enabled!"
                exit 1
            fi
        done
        if ! grep -q "^CONFIG_MPEG2DVD_MUXER=yes" ffbuild/config.mak; then
            echo "ERROR: FFmpeg 'dvd' muxer (CONFIG_MPEG2DVD_MUXER) is NOT enabled!"
            exit 1
        fi
        if ! grep -q "^CONFIG_MLP_MUXER=yes" ffbuild/config.mak; then
            echo "ERROR: FFmpeg 'mlp' muxer (CONFIG_MLP_MUXER) is NOT enabled!"
            exit 1
        fi
        if ! grep -q "^CONFIG_AVDEVICE=yes" ffbuild/config.mak; then
            echo "ERROR: FFmpeg libavdevice (CONFIG_AVDEVICE) is NOT enabled!"
            exit 1
        fi
        if ! grep -q "^CONFIG_LAVFI_INDEV=yes" ffbuild/config.mak; then
            echo "ERROR: FFmpeg 'lavfi' input device (CONFIG_LAVFI_INDEV) is NOT enabled!"
            exit 1
        fi
        local flt fkey
        for flt in testsrc anullsrc scale pad setsar bwdif tinterlace setfield aresample aformat surround highpass lowpass; do
            fkey="CONFIG_$(echo "${flt}" | tr '[:lower:]' '[:upper:]')_FILTER"
            if ! grep -q "^${fkey}=yes" ffbuild/config.mak; then
                echo "ERROR: FFmpeg filter '${flt}' (${fkey}) is NOT enabled!"
                exit 1
            fi
        done

        make -j"${JOBS}" ffmpeg ffprobe
        cp -f ffmpeg "${jnilibs}/libffmpeg.so"
        cp -f ffprobe "${jnilibs}/libffprobe.so"
        "${STRIP}" "${jnilibs}/libffmpeg.so" "${jnilibs}/libffprobe.so"
    )
}

build_dvdauthor() {
    local abi="$1"
    local triple="$2"
    local sysroot="$3"
    local jnilibs="$4"
    local bdir="${BUILD_ROOT}/dvdauthor/${abi}"

    echo "=== Building dvdauthor ${DVDAUTHOR_REF} (${abi}) ==="
    rm -rf "${bdir}"
    mkdir -p "${bdir}"
    (
        cd "${bdir}"
        export PKG_CONFIG_LIBDIR="${sysroot}/lib/pkgconfig"
        export PKG_CONFIG_PATH="${sysroot}/lib/pkgconfig"
        export CC CXX AR RANLIB STRIP NM
        export ac_cv_func_malloc_0_nonnull=yes
        export ac_cv_func_realloc_0_nonnull=yes
        export am_cv_func_iconv=yes
        export am_cv_lib_iconv=no
        export CPPFLAGS="-I${sysroot}/include/compat -I${sysroot}/include -I${sysroot}/include/libxml2 -I${sysroot}/include/libpng16 -include ${sysroot}/include/compat/android_api23_shims.h"
        export CFLAGS="-fPIE -O2 -Wno-implicit-function-declaration -Wno-incompatible-pointer-types -Wno-int-conversion -Wno-deprecated-non-prototype"
        export LDFLAGS="-L${sysroot}/lib -pie ${PAGE_SIZE_LDFLAGS}"
        export LIBS="-lxml2 -lpng16 -lz -lm -landroid_compat"
        export LIBPNG_CFLAGS="-I${sysroot}/include/libpng16 -I${sysroot}/include"
        export LIBPNG_LIBS="-L${sysroot}/lib -lpng16 -lz"
        export XML_CFLAGS="-I${sysroot}/include/libxml2"
        export XML_LIBS="-L${sysroot}/lib -lxml2 -lz"
        export XML_CPPFLAGS="-I${sysroot}/include/libxml2"

        "${SRC_DIR}/dvdauthor/configure" \
            --host="${triple}" \
            --prefix="${sysroot}" \
            --disable-shared \
            --enable-static \
            --disable-dvdunauthor \
            --enable-default-video-format=ntsc

        make -j"${JOBS}" -C src dvdauthor spumux

        local dvdauthor_bin="src/dvdauthor"
        if [ -f "src/.libs/dvdauthor" ]; then
            dvdauthor_bin="src/.libs/dvdauthor"
        fi
        local spumux_bin="src/spumux"
        if [ -f "src/.libs/spumux" ]; then
            spumux_bin="src/.libs/spumux"
        fi
        cp -f "${dvdauthor_bin}" "${jnilibs}/libdvdauthor.so"
        cp -f "${spumux_bin}" "${jnilibs}/libspumux.so"
        "${STRIP}" "${jnilibs}/libdvdauthor.so" "${jnilibs}/libspumux.so"
    )
}

build_dvda_author() {
    local abi="$1"
    local triple="$2"
    local sysroot="$3"
    local jnilibs="$4"
    local bdir="${BUILD_ROOT}/dvda-author/${abi}"

    echo "=== Building dvda-author (${abi}) ==="
    rm -rf "${bdir}"
    mkdir -p "$(dirname "${bdir}")"
    cp -a "${SRC_DIR}/dvda-author" "${bdir}"
    (
        cd "${bdir}"
        export PKG_CONFIG_LIBDIR="${sysroot}/lib/pkgconfig"
        export PKG_CONFIG_PATH="${sysroot}/lib/pkgconfig"
        export CC CXX AR RANLIB STRIP NM
        export ac_cv_func_malloc_0_nonnull=yes
        export ac_cv_func_realloc_0_nonnull=yes
        export CPPFLAGS="-I${sysroot}/include/compat -I${sysroot}/include -DWITHOUT_sox -DWITHOUT_SOX -DWITHOUT_SOX_EXECUTABLE -DHAVE_core_BUILD=1 -DHAVE_OGG_FLAC=1 -include ${sysroot}/include/compat/android_api23_shims.h"
        export CFLAGS="-fPIE -O2 -std=gnu99 -Wno-implicit-function-declaration -Wno-incompatible-pointer-types -Wno-int-conversion -Wno-unused-result -Wno-deprecated-non-prototype"
        export LDFLAGS="-L${sysroot}/lib -pie ${PAGE_SIZE_LDFLAGS}"
        export LIBS="-lFLAC -logg -lm -landroid_compat"
        export FLAC_CFLAGS="-I${sysroot}/include"
        export FLAC_LIBS="-L${sysroot}/lib -lFLAC -logg -lm"
        export OGG_CFLAGS="-I${sysroot}/include"
        export OGG_LIBS="-L${sysroot}/lib -logg -lm"

        if ! ./configure \
            --host="${triple}" \
            --prefix="${sysroot}" \
            --enable-core-build \
            --without-sox \
            --without-libiberty; then
            echo "=== dvda-author configure failed; tail of config.log ==="
            tail -n 80 config.log || true
            exit 1
        fi

        # Avoid baking the CI runner's absolute build sysroot path for dvda-author.conf into the binary
        for cfgf in config.h src/Makefile; do
            if [ -f "${cfgf}" ] && grep -q "dvda-author\.conf" "${cfgf}"; then
                sed -i "s|${sysroot}[^\"' ]*dvda-author\.conf|dvda-author.conf|g" "${cfgf}" || true
            fi
        done

        rm -f libfixwav/src/libfixwav.a libutils/src/libc_utils.a
        # Upstream Makefiles use archive-member rules (lib.a(obj.o)); parallel -j invokes
        # llvm-ar concurrently on the same archive and can drop object members or race .symtab.
        make -j1 -C libfixwav/src CC="${CC}" AR="${AR}" RANLIB="${RANLIB}"
        "${RANLIB}" libfixwav/src/libfixwav.a
        make -j1 -C libutils/src CC="${CC}" AR="${AR}" RANLIB="${RANLIB}"
        "${RANLIB}" libutils/src/libc_utils.a
        make -j"${JOBS}" -C src CC="${CC}" AR="${AR}" RANLIB="${RANLIB}" LDFLAGS="${LDFLAGS}"

        local bin_path="${bdir}/src/dvda-author"
        if [ -f "${bdir}/src/.libs/dvda-author" ]; then
            bin_path="${bdir}/src/.libs/dvda-author"
        elif [ ! -x "${bin_path}" ]; then
            bin_path="$(find "${bdir}/src" -maxdepth 2 -type f -name 'dvda-author*' ! -name '*.o' ! -name '*.c' ! -name '*.h' -perm -111 | head -n 1 || true)"
        fi
        if [ -z "${bin_path}" ] || [ ! -s "${bin_path}" ] || [ ! -x "${bin_path}" ]; then
            echo "ERROR: Built dvda-author executable missing, empty, or not executable under ${bdir}/src"
            ls -la "${bdir}/src" || true
            exit 1
        fi

        # Install the upstream CLI executable without renaming it into the ABI-specific sysroot bin dir.
        local staged_bin="${sysroot}/bin/dvda-author"
        install -D -m 0755 "${bin_path}" "${staged_bin}"
        if [ ! -s "${staged_bin}" ] || [ ! -x "${staged_bin}" ]; then
            echo "ERROR: Failed to install ${staged_bin}"
            exit 1
        fi
        echo "Installed standalone dvda-author executable to ${staged_bin}"

        # Android APK packaging copy: ToolRunner.kt loads `libdvda_author.so` from nativeLibraryDir
        # because Android's jniLibs + useLegacyPackaging=true only extracts `lib*.so` with exec bits.
        install -D -m 0755 "${bin_path}" "${jnilibs}/libdvda_author.so"
        "${STRIP}" "${jnilibs}/libdvda_author.so"
    )
}

build_mkisofs() {
    local abi="$1"
    local sysroot="$2"
    local jnilibs="$3"
    local bdir="${BUILD_ROOT}/mkisofs/${abi}"

    echo "=== Building cdrtools mkisofs (${abi}) ==="
    rm -rf "${bdir}"
    if ! "${CMAKE_BIN}" -S "${MKISOFS_CMAKE_DIR}" -B "${bdir}" \
        -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="${ANDROID_NDK_HOME}/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="${abi}" \
        -DANDROID_PLATFORM="android-${ANDROID_API}" \
        -DCMAKE_BUILD_TYPE=Release \
        -DCDRTOOLS_SRC_DIR="${SRC_DIR}/cdrtools" \
        -DCOMPAT_INCLUDE_DIR="${sysroot}/include/compat" \
        -DCOMPAT_LIB="${sysroot}/lib/libandroid_compat.a"; then
        echo "=== mkisofs CMake configure failed; tail of CMakeError.log ==="
        tail -n 100 "${bdir}/CMakeFiles/CMakeError.log" 2>/dev/null || true
        exit 1
    fi
    "${CMAKE_BIN}" --build "${bdir}" -j"${JOBS}"
    cp -f "${bdir}/libmkisofs.so" "${jnilibs}/libmkisofs.so"
    "${STRIP}" "${jnilibs}/libmkisofs.so"
}

verify_elf_pie_binary() {
    local abi="$1"
    local f="$2"
    local expected_machine=""
    case "${abi}" in
        arm64-v8a) expected_machine="AArch64" ;;
        armeabi-v7a) expected_machine="ARM" ;;
        x86_64) expected_machine="Advanced Micro Devices X86-64" ;;
        *)
            echo "ERROR: Unsupported ABI '${abi}' in verify_elf_pie_binary"
            exit 1
            ;;
    esac

    if [ ! -s "${f}" ]; then
        echo "ERROR: Missing or empty output binary ${f}"
        exit 1
    fi
    local ehdr
    ehdr="$("${READELF}" -h "${f}")"
    if ! grep -q "Machine:[[:space:]]*${expected_machine}$" <<< "${ehdr}"; then
        echo "ERROR: ${f} ELF machine does not match ${abi} (expected ${expected_machine})"
        grep -E "Class:|Machine:" <<< "${ehdr}" || true
        exit 1
    fi
    local phdrs
    phdrs="$("${READELF}" -l -W "${f}")"
    if ! grep -q "INTERP" <<< "${phdrs}"; then
        echo "ERROR: ${f} is missing PT_INTERP (must be a PIE executable, not a shared library)"
        exit 1
    fi
    # Check every PT_LOAD segment alignment >= 16384 (0x4000) using wide single-line output
    local load_aligns load_count=0 bad_align=""
    load_aligns="$(awk '/^[[:space:]]*LOAD[[:space:]]/{print $NF}' <<< "${phdrs}")"
    while IFS= read -r a; do
        [ -z "${a}" ] && continue
        load_count=$((load_count + 1))
        if [[ ! "${a}" =~ ^(0x[0-9a-fA-F]+|[0-9]+)$ ]]; then
            bad_align="${bad_align} INVALID:${a}"
            continue
        fi
        val=$((a))
        if [ "${val}" -lt 16384 ]; then
            bad_align="${bad_align} BAD:${a}"
        fi
    done <<< "${load_aligns}"
    if [ "${load_count}" -eq 0 ]; then
        echo "ERROR: ${f} has no PT_LOAD segments detected"
        exit 1
    fi
    if [ -n "${bad_align}" ]; then
        echo "ERROR: ${f} has PT_LOAD alignment < 16384:${bad_align}"
        exit 1
    fi
    local dyn
    dyn="$("${READELF}" -d "${f}")"
    if grep -qE "\(RPATH\)|\(RUNPATH\)|/usr/lib" <<< "${dyn}"; then
        echo "ERROR: ${f} contains unexpected host library path or RPATH/RUNPATH"
        grep -E "\(NEEDED\)|\(RPATH\)|\(RUNPATH\)" <<< "${dyn}" || true
        exit 1
    fi
    ls -lh "${f}"
}

verify_abi_outputs() {
    local abi="$1"
    local sysroot="$2"
    local jnilibs="$3"
    echo "=== Verifying PIE executables, architecture, deps & 16 KB ELF alignment for ${abi} ==="
    for tool in libffmpeg.so libffprobe.so libdvdauthor.so libspumux.so libdvda_author.so libmkisofs.so; do
        verify_elf_pie_binary "${abi}" "${jnilibs}/${tool}"
    done

    local dvda_staged="${sysroot}/bin/dvda-author"
    if [ ! -x "${dvda_staged}" ]; then
        echo "ERROR: Standalone dvda-author binary missing or not executable at ${dvda_staged}"
        exit 1
    fi
    verify_elf_pie_binary "${abi}" "${dvda_staged}"
}

build_for_abi() {
    local abi="$1"
    local triple="" ffmpeg_arch="" ffmpeg_cpu="" meson_family="" meson_cpu=""
    case "${abi}" in
        arm64-v8a)
            triple="aarch64-linux-android"
            ffmpeg_arch="aarch64"
            ffmpeg_cpu="armv8-a"
            meson_family="aarch64"
            meson_cpu="aarch64"
            ;;
        armeabi-v7a)
            triple="armv7a-linux-androideabi"
            ffmpeg_arch="arm"
            ffmpeg_cpu="armv7-a"
            meson_family="arm"
            meson_cpu="armv7"
            ;;
        x86_64)
            triple="x86_64-linux-android"
            ffmpeg_arch="x86_64"
            ffmpeg_cpu="x86-64"
            meson_family="x86_64"
            meson_cpu="x86_64"
            ;;
        *)
            echo "ERROR: Unsupported ABI '${abi}'"
            exit 1
            ;;
    esac

    export CC="${TOOLCHAIN}/bin/${triple}${ANDROID_API}-clang"
    export CXX="${TOOLCHAIN}/bin/${triple}${ANDROID_API}-clang++"
    export AR="${TOOLCHAIN}/bin/llvm-ar"
    export RANLIB="${TOOLCHAIN}/bin/llvm-ranlib"
    export STRIP="${TOOLCHAIN}/bin/llvm-strip"
    export NM="${TOOLCHAIN}/bin/llvm-nm"
    export READELF="${TOOLCHAIN}/bin/llvm-readelf"

    local sysroot="${BUILD_ROOT}/sysroot/${abi}"
    local jnilibs="${ROOT_DIR}/app/src/main/jniLibs/${abi}"
    mkdir -p "${sysroot}" "${jnilibs}"

    build_compat "${abi}" "${sysroot}"
    build_dav1d "${abi}" "${sysroot}" "${meson_family}" "${meson_cpu}"

    if [ ! -f "${sysroot}/lib/libxml2.a" ]; then
        cmake_build_static "libxml2" "${abi}" "${SRC_DIR}/libxml2" "${sysroot}" \
            -DBUILD_SHARED_LIBS=OFF \
            -DLIBXML2_WITH_ICONV=OFF \
            -DLIBXML2_WITH_PYTHON=OFF \
            -DLIBXML2_WITH_TESTS=OFF \
            -DLIBXML2_WITH_PROGRAMS=OFF \
            -DLIBXML2_WITH_LZMA=OFF \
            -DLIBXML2_WITH_ZLIB=ON
    fi

    if [ ! -f "${sysroot}/lib/libpng16.a" ]; then
        cmake_build_static "libpng" "${abi}" "${SRC_DIR}/libpng" "${sysroot}" \
            -DPNG_SHARED=OFF \
            -DPNG_STATIC=ON \
            -DPNG_TESTS=OFF \
            -DPNG_TOOLS=OFF
        ln -sf libpng16.a "${sysroot}/lib/libpng.a"
    fi

    if [ ! -f "${sysroot}/lib/libogg.a" ]; then
        cmake_build_static "libogg" "${abi}" "${SRC_DIR}/libogg" "${sysroot}" \
            -DBUILD_SHARED_LIBS=OFF \
            -DINSTALL_DOCS=OFF \
            -DBUILD_TESTING=OFF
    fi

    if [ ! -f "${sysroot}/lib/libFLAC.a" ]; then
        cmake_build_static "flac" "${abi}" "${SRC_DIR}/flac" "${sysroot}" \
            -DBUILD_SHARED_LIBS=OFF \
            -DBUILD_CXXLIBS=OFF \
            -DBUILD_PROGRAMS=OFF \
            -DBUILD_EXAMPLES=OFF \
            -DBUILD_TESTING=OFF \
            -DBUILD_DOCS=OFF \
            -DINSTALL_MANPAGES=OFF \
            -DWITH_OGG=ON \
            -DOGG_INCLUDE_DIR="${sysroot}/include" \
            -DOGG_LIBRARY="${sysroot}/lib/libogg.a"
    fi

    build_ffmpeg "${abi}" "${triple}" "${ffmpeg_arch}" "${ffmpeg_cpu}" "${sysroot}" "${jnilibs}"
    build_dvdauthor "${abi}" "${triple}" "${sysroot}" "${jnilibs}"
    build_dvda_author "${abi}" "${triple}" "${sysroot}" "${jnilibs}"
    build_mkisofs "${abi}" "${sysroot}" "${jnilibs}"
    verify_abi_outputs "${abi}" "${sysroot}" "${jnilibs}"
}

resolve_sdk_and_ndk
prepare_all_sources

for abi in ${TARGET_ABIS}; do
    build_for_abi "${abi}"
done

echo "=== All native CLI PIE binaries built and verified for: ${TARGET_ABIS} ==="
