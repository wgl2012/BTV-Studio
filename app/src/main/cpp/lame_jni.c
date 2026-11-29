#include <jni.h>
#include "lame/lame.h"
#include "lame/config.h"

#define UNUSED(x) (void)(x)

static lame_global_flags *gfp = NULL;

JNIEXPORT jint JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeInit(JNIEnv *env, jobject thiz, jint sampleRate, jint channels, jint bitrate) {
    UNUSED(env);
    UNUSED(thiz);
    if (gfp != NULL) {
        lame_close(gfp);
        gfp = NULL;
    }
    gfp = lame_init();
    if (gfp == NULL) return 0;
    lame_set_in_samplerate(gfp, sampleRate);
    lame_set_out_samplerate(gfp, sampleRate);
    lame_set_num_channels(gfp, channels);
    lame_set_mode(gfp, channels == 1 ? MONO : STEREO);
    lame_set_brate(gfp, bitrate);
    lame_set_quality(gfp, 2);
    lame_set_VBR(gfp, vbr_off);
    if (lame_init_params(gfp) < 0) {
        lame_close(gfp);
        gfp = NULL;
        return 0;
    }
    return 1;
}

JNIEXPORT jint JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeEncode(JNIEnv *env, jobject thiz, jshortArray pcm, jint frames, jbyteArray out) {
    UNUSED(thiz);
    if (gfp == NULL || pcm == NULL || out == NULL) return -1;
    jshort *pcmPtr = (*env)->GetShortArrayElements(env, pcm, NULL);
    jbyte *outPtr = (*env)->GetByteArrayElements(env, out, NULL);
    if (pcmPtr == NULL || outPtr == NULL) return -2;
    int written;
    if (lame_get_num_channels(gfp) == 1) {
        written = lame_encode_buffer(gfp, pcmPtr, NULL, frames, (unsigned char *) outPtr, (*env)->GetArrayLength(env, out));
    } else {
        written = lame_encode_buffer_interleaved(gfp, pcmPtr, frames, (unsigned char *) outPtr, (*env)->GetArrayLength(env, out));
    }
    (*env)->ReleaseShortArrayElements(env, pcm, pcmPtr, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, out, outPtr, 0);
    return written;
}

JNIEXPORT jint JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeFlush(JNIEnv *env, jobject thiz, jbyteArray out) {
    UNUSED(thiz);
    if (gfp == NULL || out == NULL) return -1;
    jbyte *outPtr = (*env)->GetByteArrayElements(env, out, NULL);
    if (outPtr == NULL) return -2;
    int written = lame_encode_flush(gfp, (unsigned char *) outPtr, (*env)->GetArrayLength(env, out));
    (*env)->ReleaseByteArrayElements(env, out, outPtr, 0);
    return written;
}

JNIEXPORT void JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeClose(JNIEnv *env, jobject thiz) {
    UNUSED(env);
    UNUSED(thiz);
    if (gfp != NULL) {
        lame_close(gfp);
        gfp = NULL;
    }
}
