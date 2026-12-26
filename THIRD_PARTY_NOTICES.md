# Third-Party Open-Source Notices

DVD Author Studio integrates or prepares build configurations for the following upstream open-source projects:

| Component | Upstream Repository | License | Notes |
| --- | --- | --- | --- |
| **dvda-author** | https://github.com/fabnicol/dvda-author | GPL-3.0 | DVD-Audio authoring (`AUDIO_TS`, groups, PCM/WAV/FLAC/AIFF). MLP encoding/decoding is experimental. |
| **dvdauthor / spumux** | https://github.com/ldo/dvdauthor | GPL-2.0+ | DVD-Video authoring (`VIDEO_TS`, IFO/BUP/VOB, menus, subpictures). |
| **FFmpeg** | https://ffmpeg.org/ | LGPL-2.1+ (optional GPL) | Transcoding, MPEG-2/AC-3/LPCM encoding, filtering, resampling. Configure without `--enable-gpl` for LGPL-only builds. |
| **AndroidX Core / Fragment / RecyclerView / DrawerLayout / ConstraintLayout** | Google Maven | Apache-2.0 | Traditional Android UI view support libraries. |

## Licensing Compliance Note
Combining GPL-3.0 (`dvda-author`) with GPL-2.0-only components is not permissible without compatibility review. Verify exact upstream license headers (`GPL-2.0-or-later` vs `GPL-2.0-only`) before distributing a combined APK containing linked native binaries.
