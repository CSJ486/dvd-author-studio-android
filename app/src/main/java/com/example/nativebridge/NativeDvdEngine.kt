package com.example.nativebridge

import android.os.Build

/**
 * JNI bridge matching app/src/main/cpp/native_bridge.cpp (libdvdbridge.so)
 * plus prebuilt FFmpeg shared libraries packaged in jniLibs.
 */
object NativeDvdEngine {

    val isNativeLoaded: Boolean
    val loadStatusMessage: String

    init {
        var loaded = false
        var msg = ""
        try {
            // Load FFmpeg dependencies in topological order when bundled
            listOf("avutil", "swresample", "swscale", "avcodec", "avformat", "avfilter", "avdevice").forEach { lib ->
                runCatching { System.loadLibrary(lib) }
            }
            // Load native C++ authoring engine modules
            listOf("dvdengine", "dvdconverter", "dvdvideo", "dvdaudio", "dvdmenu", "dvdmanager").forEach { lib ->
                runCatching { System.loadLibrary(lib) }
            }
            System.loadLibrary("dvdbridge")
            loaded = true
            msg = "Native C++17 engines & FFmpeg loaded (${getPrimaryAbi()})"
        } catch (e: UnsatisfiedLinkError) {
            msg = "Native NDK libraries not bundled in this build (build via GitHub Actions or Android Studio NDK)"
        } catch (t: Throwable) {
            msg = "Native bridge unavailable: ${t.message}"
        }
        isNativeLoaded = loaded
        loadStatusMessage = msg
    }

    fun getPrimaryAbi(): String = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"

    fun getSupportedAbis(): String = Build.SUPPORTED_ABIS.joinToString(", ")

    fun getEngineInfo(): String {
        return if (isNativeLoaded) {
            runCatching { nativeGetEngineInfo() }.getOrElse { "libdvdbridge.so loaded (info call failed: ${it.message})" }
        } else {
            "Engine: Kotlin Authoring / Validator + SAF Mode\n" +
                "Native C++ Libraries: Not bundled in this APK\n" +
                "Device ABIs: ${getSupportedAbis()}"
        }
    }

    fun getFfmpegVersionInfo(): String {
        return if (isNativeLoaded) {
            runCatching { nativeGetFfmpegVersion() }.getOrElse { "Unknown" }
        } else {
            "FFmpeg native libs not bundled (compile with .github/scripts/build_all_native.sh)"
        }
    }

    fun initialize(): Boolean {
        return if (isNativeLoaded) {
            runCatching { nativeInitEngine() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun generateFoldersNative(dvdAuthorXml: String, outputDir: String): Boolean {
        if (!isNativeLoaded) return false
        return runCatching { nativeGenerateDvdFolders(dvdAuthorXml, outputDir) == 0 }.getOrDefault(false)
    }

    fun cancelActiveOperation() {
        if (isNativeLoaded) {
            runCatching { nativeCancelOperation() }
        }
    }

    fun getLastError(): String {
        return if (isNativeLoaded) {
            runCatching { nativeGetLastError() }.getOrDefault("")
        } else {
            ""
        }
    }

    fun validateDirectoryNative(path: String): String {
        return if (isNativeLoaded) {
            runCatching { nativeValidateOutput(path) }.getOrElse { "Validation error: ${it.message}" }
        } else {
            "Kotlin structural validator active"
        }
    }

    private external fun nativeInitEngine(): Boolean
    private external fun nativeGetEngineInfo(): String
    private external fun nativeGetFfmpegVersion(): String
    private external fun nativeProbeMedia(path: String): String
    private external fun nativeAddVideoFile(projectId: String, path: String): Boolean
    private external fun nativeAddAudioFile(projectId: String, path: String): Boolean
    private external fun nativeRemoveMediaFile(projectId: String, mediaId: String): Boolean
    private external fun nativeCreateProject(name: String, mode: Int): String
    private external fun nativeCreateTitle(projectId: String, titleName: String): String
    private external fun nativeCreateAudioGroup(projectId: String, groupNumber: Int): Boolean
    private external fun nativeAddChapter(titleId: String, name: String, timestampMs: Long): Boolean
    private external fun nativeCreateMenu(projectId: String, xmlSpec: String): Boolean
    private external fun nativeConvertMedia(inputPath: String, outputPath: String, optionsJson: String): Int
    private external fun nativeGenerateDvdFolders(projectJson: String, outputDir: String): Int
    private external fun nativeGenerateIso(sourceDir: String, outputIsoPath: String, volumeLabel: String): Int
    private external fun nativeValidateOutput(targetPath: String): String
    private external fun nativeGetProgressPercent(): Int
    private external fun nativeCancelOperation()
    private external fun nativeGetLastError(): String
}
