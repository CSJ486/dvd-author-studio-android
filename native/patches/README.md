# Native Cross-Compilation Patches & API 23 Compatibility Shims

This directory contains minimal, surgical fixes required to cross-compile the
upstream authoring tools for Android API 23 (`arm64-v8a` and `x86_64`) with
Android NDK `28.2.13676358` and static third-party dependencies:

1. **`compat/` (`libandroid_compat.a`)**
   - `iconv.h` / `android_compat.c`: POSIX `iconv_open`, `iconv`, `iconv_close`
     supporting `UTF-8`, `US-ASCII`, `ISO-8859-1`, `UTF-16BE`/`LE` (Bionic added
     `<iconv.h>` functions at API 28).
   - `langinfo.h` / `android_compat.c`: `nl_langinfo(CODESET)` returning
     `"UTF-8"` (added at API 26).
   - `glob.h` / `android_compat.c`: `glob()` / `globfree()` built atop
     `opendir()` + `fnmatch()` (added at API 28).
   - `android_api23_shims.h`: maps `fseeko64`/`ftello64` -> `fseeko`/`ftello`
     on LP64 where `off_t` is 64-bit, and `get_current_dir_name()` -> `getcwd(NULL, 0)`.

2. **`apply_patches.py`**
   - **`dvdauthor` (`ldo/dvdauthor` `0.7.2`)**: disables FreeType, Fontconfig,
     FriBidi, and ImageMagick/GraphicsMagick checks in `configure.ac` so
     `dvdauthor` and `spumux` link purely against static `libxml2`, `libpng`,
     and `zlib`; switches XML detection cleanly to cross `pkg-config`.
   - **`dvda-author` (`fabnicol/dvda-author`)**: strips SoX, external menu/lplex
     subprocesses, and legacy FFmpeg (`libavcodec`/`mlp`) dependencies from
     `configure.ac`/`Makefile.am` while keeping static `FLAC` + `libogg`.
   - **`cdrtools` (`3.02`)**: disables GNU/Linux ACL & xattr probes in favor of
     Android API 23 `native/mkisofs_cmake/include/xconfig.h`.
