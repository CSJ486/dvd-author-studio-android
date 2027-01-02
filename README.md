# DVD Video/Audio Author

An on-device Android **DVD-Video**, **DVD-Audio**, and **hybrid disc authoring** application (`com.csj486.dvdauthorstudio`, version `1.1.0_5`), built with Kotlin, classic Android XML Views & Material 1 styling (`#3F51B5` Indigo / `#303F9F` Dark Indigo / `#FF4081` Pink), and a C++17 `libdvdcore` JNI engine driving native `ffmpeg`, `ffprobe`, `dvdauthor`, `spumux`, `dvda-author`, and `mkisofs` binaries.

> **License:** GNU General Public License v3.0 or later (`GPL-3.0-or-later`) — see [`LICENSE`](./LICENSE) and [`THIRD_PARTY_NOTICES.md`](./THIRD_PARTY_NOTICES.md).

---

## Table of Contents

- [Features](#features)
- [Requirements & Tech Stack](#requirements--tech-stack)
- [Project Structure](#project-structure)
- [Building & Testing](#building--testing)
- [GitHub Actions CI](#github-actions-ci)
- [Using a Fork](#using-a-fork)
- [Contributing](#contributing)
- [Reporting Bugs & Errors](#reporting-bugs--errors)
- [Security & Signing Notes](#security--signing-notes)
- [Troubleshooting](#troubleshooting)
- [License & Third-Party Notices](#license--third-party-notices)

---

## Features

1. **DVD Manager** — `.dvdproject` JSON save/open/SAF export, disc modes (`DVD-Video`, `DVD-Audio`, `Hybrid`), `DVD-5` / `DVD-9` / custom capacity presets, SAF workspace linking, tracked asset health checks & relinking, validation reports, and build history.
2. **DVD-Video Author** — Tabbed `Titles` / `Menu` / `Settings` / `Build` workflow:
   - Multi-file SAF import for up to 99 titles per titleset (consecutive matching titles automatically share a `<titleset>` with valid titleset-local and VMGM global `jump title N;` navigation).
   - Smart `.VOB` / `.MPEG` / `.MPG` handling: keeps compliant MPEG-2 streams via remux copy (no re-encode) and automatically transcodes MPEG-1 sources to DVD-compliant MPEG-2.
   - NTSC (`720×480 @ 29.97`) and PAL (`720×576 @ 25`), `4:3` / `16:9`, 1-pass/2-pass VBR & CBR, interlacing & resolution profiles, fit modes, AC-3 / MP2 / LPCM / DTS audio options, and `dvdauthor.xml` generation.
   - Automatic ISO overwrite prompt with **Replace**, **Rename** (e.g., `dvdfiles(1).iso`), and **Cancel** options.
   - Automatic stream timestamp repair retry for backwards/overlapping PTS (including LPCM to 48 kHz AC-3 fallback) while skipping re-mux retries on XML navigation errors.
3. **DVD-Audio Author** — Group/track management (up to 9 groups, 99 tracks per group), WAV/FLAC/AIFF/PCM compliance checks (`44.1–192 kHz`, `16/24-bit`, `<= 9.6 Mbps`), MLP encoding with optional automatic bitrate fallback and stereo downmix companion group, and `dvda-author` export.
4. **Chapters & Timeline** — Floating `+` button to add video titles or chapter markers directly, horizontal thumbnail filmstrip, `HH:MM:SS.mmm` editing, interval generator, FFmpeg scene-cut detection, and timestamp import/export.
5. **Subtitles** — Auto-detect import for `.srt`, text-based `.sub` (MicroDVD / SubViewer / MPL2 — *not* graphic VobSub `.idx`/`.sub` pairs), `.ssa`, `.ass`, `.txt`, `.aqt`, and `.jss`/`.js`:
   - Persistent **Target Video Title** selector with live per-title track counts and title reassignment in **Edit Subtitle Track**.
   - Custom `.ttf`/`.otf` font import, styling & wrapping controls, live safe-area preview, cue editor, sync offset, SRT export, and `spumux` XML generation.
6. **Menus & Photo Slideshow** — Interactive menu preview (`4:3` / `16:9`), classic templates, button creation/linking, motion background toggle, and photo slideshow authoring with background audio.
7. **Media Converter** — Format conversion with TV standard, bitrate, deinterlace, audio normalization, and FFmpeg command execution.
8. **Diagnostics & Build Queue** — Foreground service progress notification, rolling stderr capture preserving fatal errors across warning floods, structured `Cause:` / `Fix:` dialogs with **Copy Details** and **Save Log (SAF)**, cancellation, checkpoint resume/retry, and Classic Light / Dark themes.

---

## Requirements & Tech Stack

| Component | Version / Detail |
| --- | --- |
| Application ID | `com.csj486.dvdauthorstudio` |
| Current Version | `1.1.0_5` (`versionCode = 5`) |
| Min / Target / Compile SDK | `minSdk = 23`, `targetSdk = 26`, `compileSdk = 30` |
| JDK | Java 17 (Temurin recommended) |
| Native Build | C++17, Android NDK `28.2.13676358`, CMake `3.22.1` |
| Supported ABIs | `armeabi-v7a`, `arm64-v8a`, `x86_64` |
| Native CLI Tools | `ffmpeg`, `ffprobe`, `dvdauthor`, `spumux`, `dvda-author`, `mkisofs` |

---

## Project Structure

```text
.
├── .github/
│   ├── ISSUE_TEMPLATE/          # Bug, error, feature, codec, docs & help templates
│   └── workflows/
│       └── build.yml            # Android Native & APK CI workflow
├── app/
│   ├── build.gradle.kts         # App config, NDK/CMake setup & signingConfigs
│   └── src/
│       ├── main/
│       │   ├── cpp/             # libdvdcore C++17 JNI sources, CMakeLists & C++ tests
│       │   ├── java/com/example/
│       │   │   ├── data/        # Storage, SAF, subtitle parser, JSON codec, renderers
│       │   │   ├── domain/      # Models, validators, formatters
│       │   │   ├── nativebridge/# DvdCore JNI/JVM fallback & ToolRunner
│       │   │   ├── service/     # AuthoringPipeline, BuildDiagnostics, AuthoringService
│       │   │   └── ui/          # Activities, Fragments & UI helpers
│       │   └── res/             # XML layouts, styles, strings & drawables
│       └── test/java/com/example/ # JUnit & Robolectric unit tests
├── native/                      # Native cross-compile helper scripts/resources
├── LICENSE                      # GPL-3.0-or-later license text
├── SOURCE_BUILD_INSTRUCTIONS.md # Detailed NDK / SDK cross-compilation notes
└── THIRD_PARTY_NOTICES.md       # Upstream tool & library attribution/licenses
```

---

## Building & Testing

See [`SOURCE_BUILD_INSTRUCTIONS.md`](./SOURCE_BUILD_INSTRUCTIONS.md) for full NDK cross-compilation details (including `ffmpeg`, `dvdauthor`, `spumux`, `dvda-author`, and `mkisofs` setup).

### Build Debug APK

```bash
./gradlew :app:assembleDebug
```

### Run Unit Tests

Run targeted JVM/Robolectric tests locally:

```bash
./gradlew :app:testDebugUnitTest \
  --tests "com.example.DvdCoreTest" \
  --tests "com.example.BuildDiagnosticsTest" \
  --console=plain
```

Or run the full unit test suite:

```bash
./gradlew :app:testDebugUnitTest --console=plain
```

---

## GitHub Actions CI

The repository includes `.github/workflows/build.yml` (**Android Native & APK CI**), which runs on:
- `push` to `main` / `master` or tags matching `v*`
- `pull_request` targeting `main` / `master`
- Manual `workflow_dispatch` runs from the **Actions** tab

It provisions JDK 17, Android SDK 30, NDK `28.2`, CMake `3.22.1`, and native build tools to cross-compile PIE binaries for `arm64-v8a`, `armeabi-v7a`, and `x86_64`, then builds the APK.

---

## Using a Fork

If you want to customize the app, build your own APKs with GitHub Actions, or prepare a pull request, follow these steps:

### 1. Fork & Clone

1. Click **Fork** at the top right of the repository on GitHub.
2. Clone your fork locally (replace `<your-username>` and `<repo-name>`):

```bash
git clone https://github.com/<your-username>/<repo-name>.git
cd <repo-name>
```

3. Add the original repository as `upstream` so you can pull future updates:

```bash
git remote add upstream https://github.com/<original-owner>/<repo-name>.git
git remote -v
```

### 2. Keep Your Fork in Sync

You can click **Sync fork** on GitHub, or sync from the command line:

```bash
git fetch upstream
git checkout main
git merge upstream/main
git push origin main
```

### 3. Work on a Feature or Fix Branch

Always create a branch instead of committing directly to `main`:

```bash
git checkout -b fix/short-descriptive-name
```

### 4. Notes for Independent Fork Builds

- **GitHub Actions:** After forking, open your fork's **Actions** tab and enable workflows. You can trigger **Android Native & APK CI** manually via **Run workflow** (`workflow_dispatch`).
- **Release Signing:** Do **not** commit keystores or passwords. Supply them via environment variables / GitHub Actions Secrets:
  - `KEYSTORE_PATH` (defaults to `my-upload-key.jks` at repo root if unset)
  - `STORE_PASSWORD`
  - `KEY_PASSWORD`
  - Key alias: `upload`
- **Custom Package Name (Optional):** If distributing a modified fork alongside the original app on the same device, change `applicationId` in `app/build.gradle.kts` (keep `namespace = "com.example"` unchanged so generated `R` classes and source folders continue to work).
- **License Compliance (GPL-3.0):** Because this project is licensed under `GPL-3.0-or-later`, any distributed fork or modified APK must keep the license, copyright notices, and corresponding source code available under the same GPL-3.0-or-later terms.

---

## Contributing

Contributions — bug fixes, subtitle/codec compatibility improvements, documentation updates, and translations — are welcome!

### Pull Request Workflow

1. **Search first** — Check open issues and pull requests to avoid duplicating work.
2. **Fork & branch** — Follow [Using a Fork](#using-a-fork) and create a focused branch (e.g., `fix/subtitles-title-selector` or `feat/iso-prompt`).
3. **Keep native & JVM layers in sync** — When modifying core behavior in `app/src/main/cpp/` (such as `dvd_xml.cpp` or `dvd_presets.cpp`), mirror the same change in the JVM fallback inside `app/src/main/java/com/example/nativebridge/DvdCore.kt`.
4. **Follow project conventions:**
   - Use Kotlin with traditional Android XML Views (no Jetpack Compose / Material 3 migration unless explicitly agreed).
   - Keep edits scoped to the issue; avoid unrelated formatting churn.
   - Surface actionable errors (`Cause:` + `Fix:`) via `BuildDiagnostics` / `DiagnosticMessage` and `UiHelpers.showErrorDialog`.
   - Preserve existing `signingConfigs`, `debug.keystore`, and SDK versions (`compileSdk = 30`, `minSdk = 23`, `targetSdk = 26`).
   - Do not commit secrets, keystores, `.env` values, or generated build outputs.
5. **Verify before pushing:**
   - Add or update unit tests under `app/src/test/java/com/example/` (and `app/src/main/cpp/tests/` for C++ changes).
   - Run `./gradlew :app:testDebugUnitTest --console=plain` and `./gradlew :app:assembleDebug` (or let CI verify on your PR).
6. **Commit & open a Pull Request:**

```bash
git add <changed-files>
git commit -m "fix: short summary of change"
git push origin fix/short-descriptive-name
```

Then open a Pull Request against `main` including:
- What changed and why
- Steps to reproduce / verify (include screenshots for UI changes)
- Test/build results and affected Android version or device ABI (if relevant)

---

## Reporting Bugs & Errors

Use the templates in [`.github/ISSUE_TEMPLATE/`](./.github/ISSUE_TEMPLATE/):
- **Bug Report** (`bug_report.yml`) — General app bugs or UI issues
- **Error Report** (`error_report.yml`) — Failed builds, crashes, or tool exit errors
- **Feature Request** (`feature_request.yml`) — New authoring features or enhancements
- **Codec Compatibility** (`codec_compatibility.md`) — Input/output video, audio, or subtitle format issues
- **Documentation / Other** (`docs_other.md`) & **Question / Help** (`question_help.md`)

When reporting a build error, tap **Copy Details** in the error dialog or use **Save Log (SAF)** and attach the relevant log excerpt (remove any private filenames or personal paths if desired).

---

## Security & Signing Notes

- All media probing, transcoding, subtitle rendering, authoring, and ISO creation run **locally on-device** using bundled native libraries and Android Storage Access Framework (`SAF`) permissions.
- No analytics, trackers, or hardcoded API keys are shipped.
- Never commit private keystores (`*.jks`, `*.keystore` outside template defaults), passwords, or personal signing credentials to GitHub. Configure signing credentials through CI Secrets or local environment variables.
- If you discover a security vulnerability, please avoid posting sensitive exploit details in a public issue — describe the concern minimally or use private maintainer contact channels if enabled on the repository.

---

## Troubleshooting

- **Build fails with `dvdauthor` navigation jump errors:** Confirm multi-titleset discs use global `jump title N;` commands in `<vmgm>` and titleset-local jumps inside each `<titleset>` (fixed in the latest `dvd_xml.cpp` / `DvdCore.kt`).
- **Build fails with `Audio pts ... moves backwards` (LPCM):** Switch audio to **AC-3 (48 kHz)** or let the built-in auto-repair retry re-mux the stream to AC-3.
- **Subtitle import says graphic VobSub is unsupported:** Text-based `.sub` (MicroDVD / SubViewer / MPL2) is supported; binary VobSub `.idx`/`.sub` image pairs are not supported.
- **Storage permission or SAF write failures:** Re-select the source file or output folder via SAF so Android re-grants persistable URI permissions, and ensure free storage is at least `3×` the target disc size.
- **Gradle / SDK issues in a fork:** Make sure JDK 17, Android SDK 30, NDK `28.2.13676358`, and CMake `3.22.1` are installed (matching `.github/workflows/build.yml`).

---

## License & Third-Party Notices

This project is licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** — see [`LICENSE`](./LICENSE).

Upstream native tools and open-source libraries (FFmpeg, dvdauthor, spumux, dvda-author, mkisofs, AndroidX, etc.) retain their respective licenses and attributions documented in [`THIRD_PARTY_NOTICES.md`](./THIRD_PARTY_NOTICES.md).
