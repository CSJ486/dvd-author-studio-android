# Third-Party Open-Source Notices

DVD Video/Audio Author (Android) is licensed under the **GNU General Public License v3.0 or later (GPL-3.0-or-later)** and packages/links the following open-source components:

| Component | Version / Tag | Upstream Repository | License | Role in App |
|---|---|---|---|---|
| **FFmpeg & ffprobe** | `n8.1.2` | https://github.com/FFmpeg/FFmpeg | GPL-3.0 (`--enable-gpl --enable-version3 --enable-libdav1d`) | Probing, MPEG-2/AC-3/MP2/LPCM/FLAC encoding, slideshow & thumbnails |
| **dav1d** | `1.5.1` | https://code.videolan.org/videolan/dav1d | BSD-2-Clause | Static software AV1 decoder linked into FFmpeg |
| **dvdauthor & spumux** | `0.7.2` | https://github.com/ldo/dvdauthor | GPL-2.0-or-later | DVD-Video `VIDEO_TS` authoring, menus & SPU subpictures |
| **dvda-author** | `master` | https://github.com/fabnicol/dvda-author | GPL-3.0 | DVD-Audio `AUDIO_TS` disc authoring |
| **cdrtools (`mkisofs`)** | `3.02` | https://sourceforge.net/projects/cdrtools/ | GPL-2.0 / CDDL | UDF / ISO-9660 (`-dvd-video`, `-dvd-audio`, `-dvd-hybrid`) image builder |
| **libxml2** | `v2.13.9` | https://gitlab.gnome.org/GNOME/libxml2 | MIT | Static XML parser for `dvdauthor` / `spumux` |
| **libpng** | `v1.6.47` | https://github.com/pnggroup/libpng | libpng | Static PNG decoder for `spumux` button & subtitle bitmaps |
| **FLAC & libogg** | `1.5.0` / `1.3.6` | https://github.com/xiph/flac | BSD-3-Clause | Static lossless codecs linked into `dvda-author` |
| **AndroidX & Material** | SDK 30 pinned | https://developer.android.com/jetpack | Apache-2.0 | UI framework (`appcompat 1.3.1`, `material 1.4.0`, `preference-ktx 1.1.1`) |
