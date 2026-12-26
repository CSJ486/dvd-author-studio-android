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

    # 5. Provide exact zero-initialized definitions for FreeType-disabled spumux globals
    #    (dvdauthor 0.7.2 wraps these in #ifdef HAVE_FREETYPE in subfont.c, while
    #     subrender.c / subgen-parse-xml.c / subgen.c still reference them.)
    patch_dvdauthor_noft_globals(src_dir)
    print(f"Patched dvdauthor at {src_dir}")


_SPUMUX_NOFT_MARKER = "ANDROID_SPUMUX_NOFT_STUBS"
_SPUMUX_NOFT_SYMBOLS = (
    "vo_font",
    "sub_font",
    "text_font_scale_factor",
    "subtitle_fill_color",
    "subtitle_outline_color",
    "subtitle_font_thickness",
    "subtitle_shadow_dx",
    "subtitle_shadow_dy",
    "subtitle_shadow_color",
)


def _strip_c_comments(source: str) -> str:
    source = re.sub(r"/\*.*?\*/", " ", source, flags=re.DOTALL)
    source = re.sub(r"//[^\n]*", "", source)
    return source


def _split_c_declarators(decl_list: str) -> list[str]:
    parts: list[str] = []
    buf: list[str] = []
    depth = 0
    for ch in decl_list:
        if ch in "([{":
            depth += 1
        elif ch in ")]}" and depth > 0:
            depth -= 1
        if ch == "," and depth == 0:
            parts.append("".join(buf).strip())
            buf = []
        else:
            buf.append(ch)
    if buf:
        parts.append("".join(buf).strip())
    return [p for p in parts if p]


def _extract_c_var_decl(text: str, target_syms: set[str], allow_non_extern: bool) -> dict[str, str]:
    cleaned = _strip_c_comments(text)
    found: dict[str, str] = {}
    # Inspect semicolon-terminated statements outside preprocessor lines
    for raw_stmt in cleaned.split(";"):
        lines = [
            ln.strip()
            for ln in raw_stmt.splitlines()
            if ln.strip() and not ln.lstrip().startswith("#")
        ]
        if not lines:
            continue
        stmt = re.sub(r"\s+", " ", " ".join(lines)).strip()
        while stmt.startswith("}"):
            stmt = stmt[1:].strip()
        if not stmt or len(stmt) > 400:
            continue
        if any(sym in stmt for sym in target_syms):
            is_extern = stmt.startswith("extern ")
            if not is_extern and not allow_non_extern:
                continue
            if stmt.startswith(("static ", "typedef ", "return ", "if ", "for ", "while ")):
                continue
            body = stmt[len("extern ") :].strip() if is_extern else stmt
            # Skip function prototypes/definitions and braced struct bodies before any initializer
            lhs_check = body.split("=", 1)[0]
            if "(" in lhs_check or "{" in lhs_check or "}" in lhs_check:
                continue
            decls = _split_c_declarators(body)
            if not decls:
                continue
            first = decls[0]
            first_no_init = first.split("=", 1)[0].strip()
            m_first = re.match(
                r"^(.+?)\s+(\**\s*[A-Za-z_][A-Za-z0-9_]*(?:\s*\[[^\]]*\])*)$",
                first_no_init,
            )
            if not m_first:
                continue
            base_type = m_first.group(1).strip()
            if base_type in ("extern", "static", "return", "else", "case"):
                continue
            if any(ch in base_type for ch in "()[]{}.,+-/!=&|?:"):
                continue
            first_decl_var = m_first.group(2).strip()
            if base_type.endswith("*"):
                prefix_stars = base_type[len(base_type.rstrip("*")) :]
                base_type = base_type.rstrip("* ").strip()
                first_decl_var = f"{prefix_stars}{first_decl_var}"
            candidates = [first_decl_var] + [d.split("=", 1)[0].strip() for d in decls[1:]]
            for cand in candidates:
                m_name = re.match(r"^(\**\s*)([A-Za-z_][A-Za-z0-9_]*)(\s*\[[^\]]*\])*$", cand)
                if not m_name:
                    continue
                name = m_name.group(2)
                if name in target_syms and name not in found:
                    stars = m_name.group(1).replace(" ", "")
                    arr = cand[m_name.end(2) :].strip()
                    found[name] = f"{base_type} {stars}{name}{arr};"
    return found


def _append_stub_block(path: Path, defs: list[str], extra_note: str = "") -> None:
    if not path.exists() or not defs:
        return
    txt = path.read_text(encoding="utf-8", errors="replace")
    if _SPUMUX_NOFT_MARKER in txt:
        return
    block = (
        f"\n/* {_SPUMUX_NOFT_MARKER}: zero-initialized spumux globals when FreeType is disabled */\n"
        f"#ifndef HAVE_FREETYPE\n"
        + (f"{extra_note}\n" if extra_note else "")
        + "\n".join(defs)
        + "\n#endif\n"
    )
    path.write_text(txt + block, encoding="utf-8")


def patch_dvdauthor_noft_globals(src_dir: Path) -> None:
    src_subdir = src_dir / "src"
    if not src_subdir.exists():
        return

    needed = set(_SPUMUX_NOFT_SYMBOLS)
    decls: dict[str, str] = {}

    # Pass 1: exact extern declarations across src/*.h and src/*.c
    search_files = sorted(src_subdir.glob("*.h")) + sorted(src_subdir.glob("*.c"))
    for f in search_files:
        txt = f.read_text(encoding="utf-8", errors="replace")
        found = _extract_c_var_decl(txt, needed - decls.keys(), allow_non_extern=False)
        decls.update(found)
        if len(decls) == len(needed):
            break

    # Pass 2: fallback to non-extern definitions inside src/subfont.c or other src/*.c
    if len(decls) < len(needed):
        fallback_files = [src_subdir / "subfont.c"] + [
            f for f in sorted(src_subdir.glob("*.c")) if f.name != "subfont.c"
        ]
        for f in fallback_files:
            if not f.exists():
                continue
            txt = f.read_text(encoding="utf-8", errors="replace")
            found = _extract_c_var_decl(txt, needed - decls.keys(), allow_non_extern=True)
            decls.update(found)
            if len(decls) == len(needed):
                break

    missing = [s for s in _SPUMUX_NOFT_SYMBOLS if s not in decls]
    if missing:
        print(f"WARN: Could not auto-detect declarations for dvdauthor symbols: {missing}")

    # Emit definitions in the exact translation units that already have the declarations in scope
    vo_defs = [decls["vo_font"]] if "vo_font" in decls else []
    xml_defs = [decls[s] for s in _SPUMUX_NOFT_SYMBOLS if s != "vo_font" and s in decls]

    if vo_defs:
        print("Injecting spumux no-FreeType stub into src/subrender.c:", vo_defs)
        _append_stub_block(src_subdir / "subrender.c", vo_defs)
    if xml_defs:
        print("Injecting spumux no-FreeType stubs into src/subgen-parse-xml.c:", xml_defs)
        _append_stub_block(src_subdir / "subgen-parse-xml.c", xml_defs)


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
        if any(part.startswith("cdrtools") for part in f.relative_to(src_dir).parts):
            continue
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
            "LDLIBS += $(LDLIBS_append) -Wl,--start-group ../libutils/src/libc_utils.a ../libfixwav/src/libfixwav.a -Wl,--end-group -lFLAC -logg -lm -landroid_compat @WINLIBS@",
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
