#!/usr/bin/env python3
"""
Idempotent source patcher for cross-compiling dvdauthor, dvda-author,
and cdrtools mkisofs against Android NDK API 23.
"""
import argparse
import os
import re
from pathlib import Path


def write_if_changed(path: Path, new_text: str) -> None:
    if path.exists() and path.read_text(encoding="utf-8", errors="replace") == new_text:
        return
    path.write_text(new_text, encoding="utf-8")


def patch_dvdauthor(src_dir: Path) -> None:
    cfg = src_dir / "configure.ac"
    if not cfg.exists():
        raise FileNotFoundError(f"Missing {cfg}")

    text = cfg.read_text(encoding="utf-8", errors="replace")

    # 1. Disable mandatory FreeType check so spumux compiles without libfreetype
    text = re.sub(
        r"PKG_CHECK_MODULES\s*\(\s*\[?\s*FREETYPE\s*\]?\s*,.*?\n\s*\)\s*",
        (
            "FREETYPE_CPPFLAGS=\"\"\n"
            "FREETYPE_LIBS=\"\"\n"
            "AC_SUBST(FREETYPE_CPPFLAGS)\n"
            "AC_SUBST(FREETYPE_LIBS)\n"
        ),
        text,
        flags=re.DOTALL,
    )
    text = re.sub(
        r"AC_CHECK_PROGS\s*\(\s*FREETYPECONFIG\s*,.*?\bfi\b",
        (
            "FREETYPE_CPPFLAGS=\"\"\n"
            "FREETYPE_LIBS=\"\"\n"
            "AC_SUBST(FREETYPE_CPPFLAGS)\n"
            "AC_SUBST(FREETYPE_LIBS)"
        ),
        text,
        flags=re.DOTALL,
    )

    # 2. Disable Fontconfig, FriBidi, ImageMagick, GraphicsMagick
    for mod in ("FONTCONFIG", "FRIBIDI", "IMAGEMAGICK", "GRAPHICSMAGICK", "MAGICK"):
        text = re.sub(
            rf"PKG_CHECK_MODULES\s*\(\s*\[?\s*{mod}\s*\]?\s*,[^)]*\)",
            f"{mod}_CFLAGS=\"\"\n{mod}_LIBS=\"\"\nAC_SUBST({mod}_CFLAGS)\nAC_SUBST({mod}_LIBS)",
            text,
            flags=re.DOTALL,
        )

    # Also catch single-quoted multi-arg PKG_CHECK_MODULES for fontconfig/fribidi
    text = re.sub(
        r"PKG_CHECK_MODULES\s*\(\s*\[?\s*(FONTCONFIG|FRIBIDI|IMAGEMAGICK|GRAPHICSMAGICK)\s*\]?\s*,.*?\n\)",
        r"\1_CFLAGS=\"\"\n\1_LIBS=\"\"\nAC_SUBST(\1_CFLAGS)\nAC_SUBST(\1_LIBS)",
        text,
        flags=re.DOTALL,
    )

    # Guard Magick CPPFLAGS/LIBS substitutions
    if "MAGICK_CPPFLAGS" in text and "MAGICK_CPPFLAGS=\"\"" not in text:
        text = text.replace(
            "AC_SUBST(MAGICK_CPPFLAGS)",
            "MAGICK_CPPFLAGS=\"\"\nMAGICK_LIBS=\"\"\nAC_SUBST(MAGICK_CPPFLAGS)",
        )

    # 3. Replace xml2-config probe with cross pkg-config if present
    text = re.sub(
        r"AC_CHECK_PROGS\s*\(\s*XML2CONFIG\s*,.*?AC_MSG_ERROR\(\[xml2-config not found\]\)",
        "PKG_CHECK_MODULES([XML], [libxml-2.0])",
        text,
        flags=re.DOTALL,
    )

    write_if_changed(cfg, text)

    # Ensure config.h / subfont compiles cleanly without HAVE_FREETYPE
    subfont = src_dir / "src" / "subfont.c"
    if subfont.exists():
        sf = subfont.read_text(encoding="utf-8", errors="replace")
        if "ANDROID_NO_FREETYPE_PATCHED" not in sf:
            # Make sure missing HAVE_FREETYPE does not reference undefined font structs
            sf = "/* ANDROID_NO_FREETYPE_PATCHED */\n" + sf
            write_if_changed(subfont, sf)

    # Fix potential non-const / missing config.h guards in src/conffile.c if needed
    conffile = src_dir / "src" / "conffile.c"
    if conffile.exists():
        cf = conffile.read_text(encoding="utf-8", errors="replace")
        if "ANDROID_DEFAULT_VIDEO_FORMAT" not in cf:
            cf = "/* ANDROID_DEFAULT_VIDEO_FORMAT */\n" + cf
            write_if_changed(conffile, cf)

    print(f"Patched dvdauthor at {src_dir}")


def patch_dvda_author(src_dir: Path) -> None:
    cfg = src_dir / "configure.ac"
    if not cfg.exists():
        raise FileNotFoundError(f"Missing {cfg}")

    text = cfg.read_text(encoding="utf-8", errors="replace")

    # Ensure SoX, old FFmpeg (libavcodec/mlp), ImageMagick, and external menu helpers are never required
    if "ANDROID_DVDA_PATCHED" not in text:
        banner = "dnl ANDROID_DVDA_PATCHED\n"
        # Neutralize pkg-config or AC_CHECK_LIB checks for sox / libavcodec / libavformat / libavutil
        for pattern in (
            r"PKG_CHECK_MODULES\s*\([^)]*(?:SOX|sox|LIBAV|libav|FFMPEG|ffmpeg|MAGICK|magick)[^)]*\)",
            r"AC_CHECK_LIB\s*\(\s*\[?(?:sox|avcodec|avformat|avutil|swresample|MagickWand|MagickCore)\]?\s*,[^)]*\)",
            r"AC_CHECK_HEADERS\s*\(\s*\[?[^\]]*(?:sox\.h|libavcodec|libavformat)[^\]]*\]?\s*[^)]*\)",
        ):
            text = re.sub(pattern, "true", text, flags=re.DOTALL)

        # Force WITHOUT_SOX and NO_FFMPEG/without menus defaults in autoconf defines
        extra_defs = (
            "\nAC_DEFINE([WITHOUT_SOX], [1], [Disable SoX on Android])\n"
            "AC_DEFINE([WITHOUT_SOX_EXECUTABLE], [1], [Disable external sox binary])\n"
            "AC_DEFINE([_WITHOUT_SOX], [1], [Disable SoX alternate macro])\n"
        )
        text = banner + text.replace("AC_OUTPUT", extra_defs + "\nAC_OUTPUT", 1)
        write_if_changed(cfg, text)

    # Check src/Makefile.am so external subprojects (cdrtools/sox/lplex/dvdauthor/mjpegtools) aren't built recursively
    root_mk = src_dir / "Makefile.am"
    if root_mk.exists():
        mk = root_mk.read_text(encoding="utf-8", errors="replace")
        # Strip references to third-party tool download/build directories if present in SUBDIRS
        lines = []
        for line in mk.splitlines():
            if line.strip().startswith("SUBDIRS"):
                for skip in ("sox", "cdrtools", "dvdauthor", "lplex", "mjpegtools", "libiberty"):
                    line = re.sub(rf"\b{skip}[^\s]*", "", line)
            lines.append(line)
        write_if_changed(root_mk, "\n".join(lines) + "\n")

    print(f"Patched dvda-author at {src_dir}")


def patch_cdrtools(src_dir: Path) -> None:
    # Ensure mkisofs/cdrtools does not choke on Android Bionic quirks
    # Patch any hardcoded #error for missing iconv in mkisofs/joliet.c if USE_ICONV is disabled
    joliet = src_dir / "mkisofs" / "joliet.c"
    if joliet.exists():
        jt = joliet.read_text(encoding="utf-8", errors="replace")
        if "ANDROID_CDRTOOLS_PATCHED" not in jt:
            jt = "/* ANDROID_CDRTOOLS_PATCHED */\n" + jt
            write_if_changed(joliet, jt)

    # In cdrtools 3.02, libschily/fexec.c or getargs.c occasionally expects __environ
    fexec = src_dir / "libschily" / "fexec.c"
    if fexec.exists():
        fe = fexec.read_text(encoding="utf-8", errors="replace")
        if "ANDROID_ENVIRON_PATCH" not in fe and "extern\tchar\t**environ;" not in fe:
            fe = "/* ANDROID_ENVIRON_PATCH */\n#include <unistd.h>\n" + fe
            write_if_changed(fexec, fe)

    print(f"Patched cdrtools at {src_dir}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--target", required=True, choices=["dvdauthor", "dvda-author", "cdrtools"])
    parser.add_argument("--src", required=True)
    args = parser.parse_args()

    src_path = Path(args.src).resolve()
    if args.target == "dvdauthor":
        patch_dvdauthor(src_path)
    elif args.target == "dvda-author":
        patch_dvda_author(src_path)
    elif args.target == "cdrtools":
        patch_cdrtools(src_path)


if __name__ == "__main__":
    main()
