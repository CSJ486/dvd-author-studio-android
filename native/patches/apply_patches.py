#!/usr/bin/env python3
"""
Idempotent source patcher for cross-compiling dvdauthor, dvda-author,
and cdrtools mkisofs against Android NDK API 23.
"""
import argparse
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

    # 1. Disable ImageMagick / GraphicsMagick so host MagickCore-config is never probed
    text = re.sub(
        r"AC_CHECK_PROGS\s*\(\s*MAGICKCONFIG\s*,.*?\bif test \"\$usemagick\" != 1; then.*?PKG_CHECK_MODULES\(\[MAGICK\].*?\bfi\b",
        "usemagick=0\nMAGICKCONFIG=\"\"",
        text,
        flags=re.DOTALL,
    )

    # 2. Disable Fontconfig & FriBidi (single-line PKG_CHECK_MODULES calls that contain nested parens)
    text = re.sub(
        r"^[^\n]*PKG_CHECK_MODULES\s*\(\s*\[?\s*(?:FONTCONFIG|FRIBIDI)\s*\]?[^\n]*$",
        (
            "FONTCONFIG_CFLAGS=\"\"\nFONTCONFIG_LIBS=\"\"\n"
            "FRIBIDI_CFLAGS=\"\"\nFRIBIDI_LIBS=\"\"\n"
            "AC_SUBST(FONTCONFIG_CFLAGS)\nAC_SUBST(FONTCONFIG_LIBS)\n"
            "AC_SUBST(FRIBIDI_CFLAGS)\nAC_SUBST(FRIBIDI_LIBS)"
        ),
        text,
        flags=re.MULTILINE,
    )

    # 3. Disable mandatory FreeType check (app renders all menu/subtitle text using Android Canvas)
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

    # 4. Replace AM_PATH_XML2 (requires host libxml2.m4) and xml2-config with cross pkg-config
    text = re.sub(
        r"ifdef\s*\(\s*\[?AM_PATH_XML2\]?\s*,.*?m4_exit\s*\(\s*1\s*\).*?\]\s*\)\s*\]\s*\)",
        (
            "PKG_CHECK_MODULES([XML], [libxml-2.0])\n"
            "XML_CPPFLAGS=\"$XML_CFLAGS\"\n"
            "AC_SUBST(XML_CPPFLAGS)\n"
            "AC_SUBST(XML_LIBS)"
        ),
        text,
        flags=re.DOTALL,
    )
    text = re.sub(
        r"AC_CHECK_PROGS\s*\(\s*XML2CONFIG\s*,.*?AC_MSG_ERROR\(\[xml2-config not found\]\)",
        (
            "PKG_CHECK_MODULES([XML], [libxml-2.0])\n"
            "XML_CPPFLAGS=\"$XML_CFLAGS\"\n"
            "AC_SUBST(XML_CPPFLAGS)\n"
            "AC_SUBST(XML_LIBS)"
        ),
        text,
        flags=re.DOTALL,
    )

    write_if_changed(cfg, text)
    print(f"Patched dvdauthor at {src_dir}")


def patch_dvda_author(src_dir: Path) -> None:
    # 1. Strip host /usr/include and /usr/local/include from configure, configure.ac and all Makefile.in
    for rel in ("configure.ac", "configure"):
        f = src_dir / rel
        if f.exists():
            txt = f.read_text(encoding="utf-8", errors="replace")
            txt = txt.replace("-I/usr/include -I/usr/local/include", "")
            txt = txt.replace("-I/usr/include", "")
            txt = txt.replace("-I/usr/local/include", "")
            write_if_changed(f, txt)

    for f in src_dir.rglob("Makefile.in"):
        txt = f.read_text(encoding="utf-8", errors="replace")
        txt = txt.replace("-I/usr/include -I/usr/local/include", "")
        txt = txt.replace("-I/usr/include", "")
        txt = txt.replace("-I/usr/local/include", "")
        txt = re.sub(r"^LDFLAGS\s*:?=.*$", "LDFLAGS ?=", txt, flags=re.MULTILINE)
        txt = re.sub(r"^CPPFLAGS\s*:=", "CPPFLAGS +=", txt, flags=re.MULTILINE)
        write_if_changed(f, txt)

    # 2. Stub out legacy FFmpeg MLP headers & functions in src/include/mlp.h and src/mlp.c
    mlp_h = src_dir / "src" / "include" / "mlp.h"
    if mlp_h.exists():
        write_if_changed(
            mlp_h,
            """#ifndef MLP_H_INCLUDED
#define MLP_H_INCLUDED

#include "mlplayout.h"
#include "structures.h"
#include "c_utils.h"
#include "auxiliary.h"

int decode_mlp_file(fileinfo_t* info, globalData* globals);
int encode_mlp_file(fileinfo_t* info, globalData* globals);
void transport_to_mlp(fileinfo_t* info, globalData* globals);

#endif // MLP_H_INCLUDED
""",
        )

    mlp_c = src_dir / "src" / "mlp.c"
    if mlp_c.exists():
        write_if_changed(
            mlp_c,
            """#include "mlp.h"
#include <stdio.h>

int decode_mlp_file(fileinfo_t* info, globalData* globals) {
    (void)info;
    (void)globals;
    fprintf(stderr, "MLP decoding is disabled in Android dvda-author build; convert input with ffmpeg first.\\n");
    return -1;
}

int encode_mlp_file(fileinfo_t* info, globalData* globals) {
    (void)info;
    (void)globals;
    fprintf(stderr, "MLP encoding is disabled in Android dvda-author build.\\n");
    return -1;
}

void transport_to_mlp(fileinfo_t* info, globalData* globals) {
    (void)info;
    (void)globals;
}
""",
        )

    # 3. Clean up src/Makefile.in: preserve cross LDFLAGS, drop old libav*.a, link static FLAC+ogg+compat
    src_mk = src_dir / "src" / "Makefile.in"
    if src_mk.exists():
        mk = src_mk.read_text(encoding="utf-8", errors="replace")

        mk = re.sub(r"^LDFLAGS\s*:?=.*$", "LDFLAGS ?=", mk, flags=re.MULTILINE)
        mk = re.sub(r"^CPPFLAGS\s*:=", "CPPFLAGS +=", mk, count=1, flags=re.MULTILINE)
        mk = re.sub(
            r'ifeq "\$\(DEBUG_FLAGS\)" ""\s*\n\s*LDFLAGS \+= -s\s*\nendif',
            "",
            mk,
        )

        # Replace broken static-lib WITHOUT_* shell expansion with explicit Android flags:
        # menus disabled via HAVE_core_BUILD=1, SoX disabled via WITHOUT_sox, static FLAC + ogg enabled.
        mk = re.sub(
            r"CPPFLAGS \+= \$\(foreach prog,\$\(STATIC_LIBS\),\$\$\(if test.*?\n",
            "CPPFLAGS += -DWITHOUT_sox -DHAVE_core_BUILD=1 -DHAVE_OGG_FLAC=1\n",
            mk,
        )

        # Replace entire LDLIBS FFmpeg-archive continuation block cleanly
        mk = re.sub(
            r"LDLIBS \+= \$\(LDLIBS_append\).*?@WINLIBS@",
            "LDLIBS += $(LDLIBS_append) -lFLAC -logg -lm -landroid_compat @WINLIBS@",
            mk,
            flags=re.DOTALL,
        )

        if "ANDROID_DVDA_MAKEFILE_PATCHED" not in mk:
            mk += "\n# ANDROID_DVDA_MAKEFILE_PATCHED\n"

        write_if_changed(src_mk, mk)

    print(f"Patched dvda-author at {src_dir}")


def patch_cdrtools(src_dir: Path) -> None:
    joliet = src_dir / "mkisofs" / "joliet.c"
    if joliet.exists():
        jt = joliet.read_text(encoding="utf-8", errors="replace")
        if "ANDROID_CDRTOOLS_PATCHED" not in jt:
            jt = "/* ANDROID_CDRTOOLS_PATCHED */\n" + jt
            write_if_changed(joliet, jt)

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
