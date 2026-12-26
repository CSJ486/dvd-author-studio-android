#include <jni.h>
#include <string>
#include "dvd_engine.h"

static dvdstudio::DvdEngine gEngine;

static std::string jstr(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeInitEngine(JNIEnv*, jobject) {
    return gEngine.initialize() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeGetEngineInfo(JNIEnv* env, jobject) {
    return env->NewStringUTF(gEngine.getEngineInfo().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeGetFfmpegVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF(gEngine.getFfmpegVersion().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeProbeMedia(JNIEnv* env, jobject, jstring path) {
    auto res = dvdstudio::probeMediaFile(jstr(env, path));
    if (!res.success) gEngine.setLastError(res.errorMessage);
    return env->NewStringUTF(dvdstudio::buildMetadataJson(res).c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeAddVideoFile(JNIEnv*, jobject, jstring, jstring) {
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeAddAudioFile(JNIEnv*, jobject, jstring, jstring) {
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeRemoveMediaFile(JNIEnv*, jobject, jstring, jstring) {
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeCreateProject(JNIEnv* env, jobject, jstring name, jint) {
    return env->NewStringUTF(("proj_" + jstr(env, name)).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeCreateTitle(JNIEnv* env, jobject, jstring, jstring titleName) {
    return env->NewStringUTF(("title_" + jstr(env, titleName)).c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeCreateAudioGroup(JNIEnv*, jobject, jstring, jint groupNum) {
    return (groupNum >= 1 && groupNum <= 9) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeAddChapter(JNIEnv*, jobject, jstring, jstring, jlong tsMs) {
    return (tsMs >= 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeCreateMenu(JNIEnv* env, jobject, jstring outputDir, jstring xmlSpec) {
    std::string err;
    int r = dvdstudio::generateMenuAsset(jstr(env, outputDir), jstr(env, xmlSpec), err);
    if (r != 0) gEngine.setLastError(err);
    return r == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeConvertMedia(JNIEnv* env, jobject, jstring inPath, jstring outPath, jstring opts) {
    std::string err;
    std::string o = jstr(env, opts);
    bool isPal = (o.find("PAL") != std::string::npos);
    int r = dvdstudio::transcodeToDvdMpeg2(jstr(env, inPath), jstr(env, outPath), isPal, 4500, gEngine.progress(), err);
    if (r != 0) gEngine.setLastError(err);
    return r;
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeGenerateDvdFolders(JNIEnv* env, jobject, jstring xmlOrJson, jstring outputDir) {
    std::string err;
    std::string out = jstr(env, outputDir);
    int r1 = dvdstudio::generateVideoTsStructure(out, jstr(env, xmlOrJson), err);
    int r2 = dvdstudio::generateAudioTsStructure(out, "DVD_AUDIO", 1, 0, err);
    if (r1 != 0 || r2 != 0) {
        gEngine.setLastError(err);
        return -1;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeGenerateIso(JNIEnv* env, jobject, jstring srcDir, jstring outIso, jstring label) {
    std::string err;
    int r = dvdstudio::generateIso9660Image(jstr(env, srcDir), jstr(env, outIso), jstr(env, label), gEngine.progress(), err);
    if (r != 0) gEngine.setLastError(err);
    return r;
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeValidateOutput(JNIEnv* env, jobject, jstring path) {
    return env->NewStringUTF(gEngine.validateOutputPath(jstr(env, path)).c_str());
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeGetProgressPercent(JNIEnv*, jobject) {
    return gEngine.getProgressPercent();
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeCancelOperation(JNIEnv*, jobject) {
    gEngine.cancelOperation();
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeDvdEngine_nativeGetLastError(JNIEnv* env, jobject) {
    return env->NewStringUTF(gEngine.getLastError().c_str());
}

} // extern "C"
