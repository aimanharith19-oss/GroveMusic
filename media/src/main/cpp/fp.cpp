// GroveMedia: audio fingerprint (Chromaprint) for recognising songs by their sound (AcoustID)
#include <jni.h>
#include <cstdlib>
#include "chromaprint/chromaprint.h"

extern "C" JNIEXPORT jstring JNICALL
Java_com_grove_music_Fingerprint_calc(JNIEnv *env, jclass, jshortArray pcm, jint len, jint rate, jint channels) {
    ChromaprintContext *ctx = chromaprint_new(CHROMAPRINT_ALGORITHM_DEFAULT);
    if (!ctx) return nullptr;
    jstring out = nullptr;
    jshort *data = env->GetShortArrayElements(pcm, nullptr);
    if (chromaprint_start(ctx, rate, channels) && chromaprint_feed(ctx, data, len) && chromaprint_finish(ctx)) {
        char *fp = nullptr;
        if (chromaprint_get_fingerprint(ctx, &fp) && fp) { out = env->NewStringUTF(fp); chromaprint_dealloc(fp); }
    }
    env->ReleaseShortArrayElements(pcm, data, JNI_ABORT);
    chromaprint_free(ctx);
    return out;
}
