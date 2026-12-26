# DVD Author Studio

A native Android DVD-Video, DVD-Audio, and hybrid disc authoring application styled with **Classic Android Material Design 1** (`#3F51B5` Indigo / `#303F9F` Dark Indigo / `#FF4081` Pink) using traditional Kotlin Activities, Fragments, Android XML layouts, and Views (no Jetpack Compose, no Material 3, no WebView).

## Features
1. **Home** — Active project summary, disc capacity meter, quick authoring shortcuts, native engine status, and recent `.dvdproject` list.
2. **DVD-Video** — Tabbed `TITLES` / `VIDEO` / `AUDIO` workflow supporting SAF multi-file import, NTSC (720×480 @ 29.97) & PAL (720×576 @ 25), 4:3 / 16:9, bitrate/GOP/scan/scaling presets, AC-3/LPCM/MP2/DTS settings, and `dvdauthor.xml` preview.
3. **DVD-Audio** — Album/artist metadata, group/track organization with Add/Remove/Up/Down reordering, WAV/FLAC/AIFF/PCM validation (44.1–192 kHz, 16/24-bit, channel limits), experimental MLP toggle, and `dvda-author` CLI export.
4. **Chapters** — Per-title `HH:MM:SS.mmm` chapter editor, rename/remove, auto-chapter interval generator, and SAF timestamp import/export.
5. **Menus** — Live interactive menu preview canvas (4:3 / 16:9), classic templates, button creation/linking, and motion background flag.
6. **Subtitles** — Real SRT parser via SAF, manual cue builder, language selector, vertical margin SeekBar, and `spumux` XML preview.
7. **Converter** — Input/output format selector, TV standard, bitrate, deinterlace, audio normalization, and generated native FFmpeg command preview.
8. **DVD Manager** — `.dvdproject` JSON save/open/SAF export, disc mode (`DVD-Video`, `DVD-Audio`, `Hybrid`), DVD-5/DVD-9/Custom capacity presets, `VIDEO_TS`/`AUDIO_TS` tree preview, validation report, Folder & ISO builders.
9. **Build Queue** — Real-time progress bar, elapsed time, warnings/diagnostics, cancel button, foreground service notification, and build history.
10. **Settings** — Classic Light / Dark Theme toggle, output & temp directory storage usage, temp cleanup, FFmpeg/native engine status, CPU ABI info, and open-source notices.

See `SOURCE_BUILD_INSTRUCTIONS.md` and `THIRD_PARTY_NOTICES.md` for NDK cross-compilation and licensing details.
