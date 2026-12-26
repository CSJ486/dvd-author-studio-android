# Source Build Instructions (Android Studio & NDK)

## Current Cloud Build Container Notes
The cloud build environment compiles the native Android Views + XML **DVD Author Studio** APK with:
- Classic Android Material Design 1 (`@android:style/Theme.Material.Light.NoActionBar` & dark variant)
- Kotlin + traditional Android XML layouts, `FragmentActivity`, `Toolbar`, `DrawerLayout`, `RecyclerView`, `Spinner`, `ProgressBar`, `SeekBar`, `CheckBox`, `RadioButton`, `Switch`, `EditText`, and circular pink FAB
- Storage Access Framework (`OpenDocument`, `OpenMultipleDocuments`, `CreateDocument`)
- JSON `.dvdproject` persistence & `MediaMetadataRetriever` media probing
- Genuine DVD-Video / DVD-Audio / Chapter / Subtitle validation engine
- `dvdauthor.xml`, `spumux.xml`, `dvda-author` CLI, and `ffmpeg` CLI script generator
- Real ISO-9660 volume writer (`CD001` PVD at sector 16) and structural validator
- Foreground `AuthoringService` with Android 8.0+ notification channel

Because this cloud container does not include Android NDK, CMake, or SDK platform API 30 (`android-30`), the APK in this environment uses the container's preinstalled Android SDK (`compileSdk = 37`) and ships the C++/JNI/CMake source files and NDK build scripts ready for local Android Studio or CI compilation.

## Enabling Full Native FFmpeg / dvdauthor / dvda-author Build
1. Install Android NDK r26+ and CMake 3.18.1+ in Android Studio SDK Manager.
2. Run `native_scripts/build_ffmpeg_android.sh` pointing `ANDROID_NDK_HOME` and `FFMPEG_SRC` to your local copies.
3. Cross-compile `dvdauthor` (`spumux`) and `dvda-author` for `arm64-v8a` and `armeabi-v7a` and place outputs under `app/src/main/cpp/`.
4. Uncomment `externalNativeBuild` in `app/build.gradle.kts` pointing to `src/main/cpp/CMakeLists.txt`.
5. If building strictly against legacy API 23/26/30 locally, install `platforms;android-30` and use AGP 7.0.x with JDK 11 and pinned AndroidX versions compatible with compileSdk 30.
