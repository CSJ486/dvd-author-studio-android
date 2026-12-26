#include <jni.h>
#include <string>
#include "dvd_engine.h"

static dvdstudio::DvdEngine gEngine;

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
Java_com_example_nativebridge_NativeDvdEngine_nativeValidateOutput(JNIEnv* env, jobject, jstring path) {
    const char* raw = env->GetStringUTFChars(path, nullptr);
    std::string res = gEngine.validateOutputPath(raw ? raw : "");
    if (raw) env->ReleaseStringUTFChars(path, raw);
    return env->NewStringUTF(res.c_str());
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
