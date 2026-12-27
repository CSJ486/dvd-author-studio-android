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

        # Fix upstream post-link `mv dvda-author <var>` when destination expands to empty
        mk, mv_fixed = _fix_dvda_makefile_mv(mk)
        if mv_fixed:
            print(f"Patched {mv_fixed} post-link mv rule(s) in {src_mk}")

        if "ANDROID_DVDA_MAKEFILE_PATCHED" not in mk:
            mk += "\n# ANDROID_DVDA_MAKEFILE_PATCHED\n"

        write_if_changed(src_mk, mk)

    print(f"Patched dvda-author at {src_dir}")


_DVDA_MV_MARKER = "ANDROID_DVDA_MV_GUARD"


def _fix_dvda_makefile_mv(mk: str) -> tuple[str, int]:
    """Replace fragile `mv dvda-author <dest>` lines in src/Makefile.in safely.

    If `<dest>` expands to empty, keep `src/dvda-author` in place instead of
    failing with `mv: missing destination file operand`. If `<dest>` is
    non-empty, create parent directories and install with mode 0755 while
    preserving non-zero exit status on failure.
    """
    lines = mk.splitlines(keepends=True)
    out: list[str] = []
    fixed = 0
    mv_re = re.compile(
        r"^(?P<indent>[ \t]+)"
        r"(?P<prefix>[@+-]*)"
        r"mv(?:\s+-f)?\s+"
        r"(?P<src>['\"]?(?:\./)?dvda-author(?:\$\(EXEEXT\))?['\"]?)"
        r"(?P<rest>[^\n]*?)"
        r"(?P<eol>\r?\n?)$"
    )

    for line in lines:
        if _DVDA_MV_MARKER in line:
            out.append(line)
            continue
        m = mv_re.match(line)
        if not m:
            out.append(line)
            continue

        indent = m.group("indent")
        prefix = m.group("prefix").replace("-", "")
        src = m.group("src")
        rest = m.group("rest")
        eol = m.group("eol") or "\n"

        # Separate trailing chained shell command (`; ...`, `&& ...`, `|| ...`) if present
        sep_match = re.search(r"\s*(;|&&|\|\|)\s*(.*)$", rest)
        if sep_match:
            dest_raw = rest[: sep_match.start()].strip()
            tail_sep = f" {sep_match.group(1)} {sep_match.group(2)}"
        else:
            dest_raw = rest.strip()
            tail_sep = ""

        # Strip wrapping single/double quotes only when balanced so we can safely double-quote
        if len(dest_raw) >= 2 and dest_raw[0] == dest_raw[-1] and dest_raw[0] in ("'", '"'):
            dest_expr = dest_raw[1:-1]
        else:
            dest_expr = dest_raw

        src_clean = src.strip("'\"")
        print(f"Found dvda-author mv rule in src/Makefile.in: {line.strip()}")

        # If destination is literally empty in the template, just validate the built binary.
        if not dest_expr:
            replacement = (
                f"{indent}{prefix}test -s \"{src_clean}\" && test -x \"{src_clean}\""
                f"{tail_sep} # {_DVDA_MV_MARKER}{eol}"
            )
        else:
            replacement = (
                f"{indent}{prefix}sh -c 'src=\"{src_clean}\"; dest=\"{dest_expr}\"; "
                f"test -s \"$$src\" && test -x \"$$src\" || exit 1; "
                f"if [ -z \"$$dest\" ]; then "
                f"echo \"INFO: skipping optional post-link install (empty destination); keeping $$src\"; "
                f"elif [ -d \"$$dest\" ] || [ \"$${{dest%/}}\" != \"$$dest\" ]; then "
                f"mkdir -p \"$$dest\" && install -m 0755 \"$$src\" \"$$dest/dvda-author\"; "
                f"else "
                f"mkdir -p \"$$(dirname \"$$dest\")\" && install -m 0755 \"$$src\" \"$$dest\"; "
                f"fi'{tail_sep} # {_DVDA_MV_MARKER}{eol}"
            )

        out.append(replacement)
        fixed += 1

    return "".join(out), fixed


def _rename_schily_getline(text: str) -> tuple[str, int]:
    """Rename legacy 1/2-arg Schily getline declarations/defs/calls to schily_getline.

    Leaves comments, strings, #include lines, and 3-arg POSIX getline(...) untouched.
    """
    n = len(text)
    out: list[str] = []
    i = 0
    count = 0

    def is_ident_char(ch: str) -> bool:
        return ch.isalnum() or ch == "_"

    def count_call_args(paren_open_idx: int) -> int | None:
        """Given index of '(', return arg count (top-level commas + 1, or 0 if empty)."""
        depth = 0
        commas = 0
        has_nonspace = False
        j = paren_open_idx + 1
        while j < n:
            c = text[j]
            if c == "/" and j + 1 < n and text[j + 1] == "*":
                end = text.find("*/", j + 2)
                j = n if end == -1 else end + 2
                continue
            if c == "/" and j + 1 < n and text[j + 1] == "/":
                end = text.find("\n", j + 2)
                j = n if end == -1 else end + 1
                continue
            if c in ('"', "'"):
                q = c
                j += 1
                while j < n:
                    if text[j] == "\\":
                        j += 2
                        continue
                    if text[j] == q:
                        j += 1
                        break
                    j += 1
                has_nonspace = True
                continue
            if c == "(":
                depth += 1
                has_nonspace = True
            elif c == ")":
                if depth == 0:
                    return (commas + 1) if has_nonspace else 0
                depth -= 1
            elif c == "," and depth == 0:
                commas += 1
            elif not c.isspace():
                has_nonspace = True
            j += 1
        return None

    while i < n:
        c = text[i]
        # Skip block comments
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            end = text.find("*/", i + 2)
            end = n if end == -1 else end + 2
            out.append(text[i:end])
            i = end
            continue
        # Skip line comments
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            end = text.find("\n", i + 2)
            end = n if end == -1 else end + 1
            out.append(text[i:end])
            i = end
            continue
        # Skip string / char literals
        if c in ('"', "'"):
            q = c
            start = i
            i += 1
            while i < n:
                if text[i] == "\\":
                    i += 2
                    continue
                if text[i] == q:
                    i += 1
                    break
                i += 1
            out.append(text[start:i])
            continue
        # Skip #include lines verbatim
        if c == "#" and (i == 0 or text[i - 1] == "\n"):
            end = text.find("\n", i)
            line_end = n if end == -1 else end + 1
            if re.match(r"#\s*include\b", text[i:line_end]):
                out.append(text[i:line_end])
                i = line_end
                continue
        # Check for standalone identifier `getline`
        if (
            text.startswith("getline", i)
            and (i == 0 or not is_ident_char(text[i - 1]))
            and (i + 7 >= n or not is_ident_char(text[i + 7]))
        ):
            k = i + 7
            while k < n and text[k].isspace():
                k += 1
            args: int | None = None
            if text.startswith("__PR", k):
                m = k + 4
                while m < n and text[m].isspace():
                    m += 1
                if m < n and text[m] == "(":
                    m2 = m + 1
                    while m2 < n and text[m2].isspace():
                        m2 += 1
                    if m2 < n and text[m2] == "(":
                        args = count_call_args(m2)
                    else:
                        args = count_call_args(m)
            elif k < n and text[k] == "(":
                args = count_call_args(k)
            if args is not None and args <= 2:
                out.append("schily_getline")
                i += 7
                count += 1
                continue
        out.append(c)
        i += 1

    return "".join(out), count


def _guard_schily_openfd(text: str) -> str:
    """Wrap libschily/stdio/openfd.c body in #ifndef _openfd after schilyio.h."""
    if "ANDROID_OPENFD_GUARD" in text or "_openfd" not in text:
        return text

    lines = text.splitlines(keepends=True)
    if_depth = 0
    in_block_comment = False
    insert_after_idx: int | None = None
    last_depth0_include_idx: int | None = None

    for idx, line in enumerate(lines):
        # Track multi-line block comments while scanning preprocessor directives
        stripped = line.lstrip()
        if not in_block_comment and stripped.startswith("#"):
            directive = re.match(r"#\s*([A-Za-z_]+)", stripped)
            if directive:
                kw = directive.group(1)
                if kw in ("if", "ifdef", "ifndef"):
                    if_depth += 1
                elif kw == "endif" and if_depth > 0:
                    if_depth -= 1
                elif kw == "include" and if_depth == 0:
                    last_depth0_include_idx = idx
                    if re.search(r'"schilyio\.h"', stripped):
                        insert_after_idx = idx
                        break
        # Simple block-comment state update for non-directive lines
        pos = 0
        while pos < len(line):
            if in_block_comment:
                end = line.find("*/", pos)
                if end == -1:
                    break
                in_block_comment = False
                pos = end + 2
            else:
                start = line.find("/*", pos)
                line_comment = line.find("//", pos)
                if line_comment != -1 and (start == -1 or line_comment < start):
                    break
                if start == -1:
                    break
                end = line.find("*/", start + 2)
                if end == -1:
                    in_block_comment = True
                    break
                pos = end + 2

    if insert_after_idx is None:
        insert_after_idx = last_depth0_include_idx
    if insert_after_idx is None:
        return text

    head = "".join(lines[: insert_after_idx + 1])
    tail = "".join(lines[insert_after_idx + 1 :])
    if head and not head.endswith("\n"):
        head += "\n"
    if tail and not tail.endswith("\n"):
        tail += "\n"
    return (
        head
        + "#ifndef _openfd /* ANDROID_OPENFD_GUARD */\n"
        + tail
        + "#endif /* ANDROID_OPENFD_GUARD */\n"
    )


def _guard_struct_def(text: str, struct_name: str, guard_expr: str, marker: str) -> tuple[str, bool]:
    """Wrap a `struct <name> { ... };` definition in `#if <guard_expr>` if not already guarded."""
    if marker in text:
        return text, False

    pattern = re.compile(rf"(?m)^([ \t]*struct[ \t]+{re.escape(struct_name)}[ \t]*(?:\r?\n[ \t]*)?\{{)")
    out: list[str] = []
    pos = 0
    changed = False
    n = len(text)

    while True:
        m = pattern.search(text, pos)
        if not m:
            out.append(text[pos:])
            break

        # Skip matches that sit inside block comments
        prefix_text = text[: m.start()]
        last_open = prefix_text.rfind("/*")
        last_close = prefix_text.rfind("*/")
        if last_open > last_close:
            out.append(text[pos : m.end()])
            pos = m.end()
            continue

        # Find matching closing brace for the struct body
        brace_idx = text.find("{", m.start())
        depth = 0
        j = brace_idx
        while j < n:
            ch = text[j]
            if ch == "/" and j + 1 < n and text[j + 1] == "*":
                end_c = text.find("*/", j + 2)
                j = n if end_c == -1 else end_c + 2
                continue
            if ch == "/" and j + 1 < n and text[j + 1] == "/":
                end_l = text.find("\n", j + 2)
                j = n if end_l == -1 else end_l + 1
                continue
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    j += 1
                    break
            j += 1

        if depth != 0:
            out.append(text[pos : m.end()])
            pos = m.end()
            continue

        # Advance past optional whitespace and trailing `;`
        k = j
        while k < n and text[k] in " \t\r\n":
            k += 1
        if k < n and text[k] == ";":
            k += 1
            end_def = k
            if end_def < n and text[end_def] == "\r":
                end_def += 1
            if end_def < n and text[end_def] == "\n":
                end_def += 1
            block = text[m.start() : end_def]
            if not block.endswith("\n"):
                block += "\n"
            out.append(text[pos : m.start()])
            out.append(
                f"#if {guard_expr} /* {marker} */\n"
                + block
                + f"#endif /* {marker} */\n"
            )
            pos = end_def
            changed = True
        else:
            out.append(text[pos : m.end()])
            pos = m.end()

    return "".join(out), changed


def _guard_schily_futimens(text: str) -> str:
    """Ensure libschily/futimens.c fallback does not collide when HAVE_FUTIMENS is defined."""
    if "ANDROID_FUTIMENS_GUARD" in text or "HAVE_FUTIMENS" in text:
        return text
    if not re.search(r"\bfutimens\s*\(", text):
        return text

    lines = text.splitlines(keepends=True)
    if_depth = 0
    in_block_comment = False
    last_depth0_include_idx: int | None = None

    for idx, line in enumerate(lines):
        stripped = line.lstrip()
        if not in_block_comment and stripped.startswith("#"):
            directive = re.match(r"#\s*([A-Za-z_]+)", stripped)
            if directive:
                kw = directive.group(1)
                if kw in ("if", "ifdef", "ifndef"):
                    if_depth += 1
                elif kw == "endif" and if_depth > 0:
                    if_depth -= 1
                elif kw == "include" and if_depth == 0:
                    last_depth0_include_idx = idx
        pos = 0
        while pos < len(line):
            if in_block_comment:
                end = line.find("*/", pos)
                if end == -1:
                    break
                in_block_comment = False
                pos = end + 2
            else:
                start = line.find("/*", pos)
                line_comment = line.find("//", pos)
                if line_comment != -1 and (start == -1 or line_comment < start):
                    break
                if start == -1:
                    break
                end = line.find("*/", start + 2)
                if end == -1:
                    in_block_comment = True
                    break
                pos = end + 2

    if last_depth0_include_idx is None:
        return text

    head = "".join(lines[: last_depth0_include_idx + 1])
    tail = "".join(lines[last_depth0_include_idx + 1 :])
    if head and not head.endswith("\n"):
        head += "\n"
    if tail and not tail.endswith("\n"):
        tail += "\n"
    return (
        head
        + "#ifndef HAVE_FUTIMENS /* ANDROID_FUTIMENS_GUARD */\n"
        + tail
        + "#endif /* ANDROID_FUTIMENS_GUARD */\n"
    )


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

    # Guard libschily/stdio/openfd.c when schilyio.h already defines _openfd as a macro
    openfd = src_dir / "libschily" / "stdio" / "openfd.c"
    if openfd.exists():
        of_orig = openfd.read_text(encoding="utf-8", errors="replace")
        of_new = _guard_schily_openfd(of_orig)
        if of_new != of_orig:
            write_if_changed(openfd, of_new)
            print(f"Guarded _openfd definition in {openfd}")

    # Guard struct timezone and struct timespec fallback definitions in include/schily/time.h
    # against Android Bionic (<linux/time.h> _UAPI_LINUX_TIME_H, <bits/timespec.h> _STRUCT_TIMESPEC)
    # and desktop Linux glibc (__timespec_defined) without breaking legacy platforms.
    schily_time = src_dir / "include" / "schily" / "time.h"
    if schily_time.exists():
        st_orig = schily_time.read_text(encoding="utf-8", errors="replace")
        st_new, tz_changed = _guard_struct_def(
            st_orig,
            "timezone",
            "!defined(HAVE_STRUCT_TIMEZONE) && !defined(_UAPI_LINUX_TIME_H) && !defined(__DEFINED_struct_timezone)",
            "ANDROID_TIMEZONE_GUARD",
        )
        st_new, ts_changed = _guard_struct_def(
            st_new,
            "timespec",
            "!defined(HAVE_STRUCT_TIMESPEC) && !defined(_STRUCT_TIMESPEC) && !defined(__timespec_defined)",
            "ANDROID_TIMESPEC_GUARD",
        )
        if tz_changed or ts_changed:
            write_if_changed(schily_time, st_new)
            print(
                f"Guarded struct defs in {schily_time} "
                f"(timezone={tz_changed}, timespec={ts_changed})"
            )

    # Guard fallback struct rusage definition in include/schily/resource.h using
    # the CMake-probed HAVE_STRUCT_RUSAGE feature macro (no guessed OS header guards).
    schily_resource = src_dir / "include" / "schily" / "resource.h"
    if schily_resource.exists():
        sr_orig = schily_resource.read_text(encoding="utf-8", errors="replace")
        if "ANDROID_RUSAGE_GUARD" not in sr_orig:
            sr_new, ru_changed = _guard_struct_def(
                sr_orig,
                "rusage",
                "!defined(HAVE_STRUCT_RUSAGE)",
                "ANDROID_RUSAGE_GUARD",
            )
            if not ru_changed:
                raise RuntimeError(
                    f"Expected 'struct rusage {{ ... }};' definition not found or could not be guarded in {schily_resource}"
                )
            write_if_changed(schily_resource, sr_new)
            print(f"Guarded struct rusage fallback in {schily_resource}")

    # Ensure libschily/futimens.c fallback is skipped when HAVE_FUTIMENS is defined
    futimens_c = src_dir / "libschily" / "futimens.c"
    if futimens_c.exists():
        fu_orig = futimens_c.read_text(encoding="utf-8", errors="replace")
        fu_new = _guard_schily_futimens(fu_orig)
        if fu_new != fu_orig:
            write_if_changed(futimens_c, fu_new)
            print(f"Guarded fallback futimens() in {futimens_c}")

    # Ensure libschily/fconv.c -> cvt.c -> strtod.c always sees HUGE_VAL from <math.h>
    fconv = src_dir / "libschily" / "fconv.c"
    if fconv.exists():
        fc_orig = fconv.read_text(encoding="utf-8", errors="replace")
        if "ANDROID_MATH_H_PATCH" not in fc_orig:
            fc_new = re.sub(
                r'^(#\s*include\s+[<"]schily/mconfig\.h[>"].*\n)',
                r"\1#include <math.h> /* ANDROID_MATH_H_PATCH */\n",
                fc_orig,
                count=1,
                flags=re.MULTILINE,
            )
            if fc_new == fc_orig:
                fc_new = "/* ANDROID_MATH_H_PATCH */\n#include <math.h>\n" + fc_orig
            write_if_changed(fconv, fc_new)
            print(f"Ensured <math.h> is included in {fconv}")

    # Guard libport.h basename/dirname declarations against bionic <string.h> / <libgen.h>
    libport = src_dir / "include" / "schily" / "libport.h"
    if libport.exists():
        lp = libport.read_text(encoding="utf-8", errors="replace")
        orig_lp = lp
        if "ANDROID_BASENAME_GUARD" not in lp:
            lp = re.sub(
                r"^([ \t]*extern[ \t]+char[ \t]+\*basename[ \t]+__PR\s*\(\([^)]*\)\)\s*;)",
                r"#if !defined(HAVE_BASENAME) && !defined(basename) /* ANDROID_BASENAME_GUARD */\n\1\n#endif",
                lp,
                flags=re.MULTILINE,
            )
        if "ANDROID_DIRNAME_GUARD" not in lp:
            lp = re.sub(
                r"^([ \t]*extern[ \t]+char[ \t]+\*dirname[ \t]+__PR\s*\(\([^)]*\)\)\s*;)",
                r"#if !defined(HAVE_DIRNAME) && !defined(dirname) /* ANDROID_DIRNAME_GUARD */\n\1\n#endif",
                lp,
                flags=re.MULTILINE,
            )
        if lp != orig_lp:
            write_if_changed(libport, lp)
            print(f"Guarded basename/dirname declarations in {libport}")

    # Rename legacy 1/2-arg Schily getline to schily_getline so it does not collide with bionic <stdio.h>
    scan_dirs = [
        "include",
        "libschily",
        "libfind",
        "libhfs_iso",
        "libunls",
        "libdeflt",
        "libsiconv",
        "libfile",
        "mkisofs",
    ]
    renamed_total = 0
    renamed_files = 0
    for dname in scan_dirs:
        d = src_dir / dname
        if not d.exists():
            continue
        for fpath in sorted(d.rglob("*")):
            if fpath.suffix not in (".c", ".h") or not fpath.is_file():
                continue
            orig = fpath.read_text(encoding="utf-8", errors="replace")
            if "getline" not in orig:
                continue
            updated, cnt = _rename_schily_getline(orig)
            if cnt > 0 and updated != orig:
                write_if_changed(fpath, updated)
                renamed_total += cnt
                renamed_files += 1
    if renamed_total:
        print(f"Renamed {renamed_total} Schily getline occurrence(s) across {renamed_files} file(s)")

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
