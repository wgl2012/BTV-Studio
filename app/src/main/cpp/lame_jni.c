/* JNI 封装 libmp3lame：PCM -> MP3 */

#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include "lame/lame.h"

#define LOG_TAG "M4SLame"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

JNIEXPORT jlong JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeInit(JNIEnv *env, jclass clazz,
                                                         jint sampleRate, jint channels,
                                                         jint bitrate, jint quality) {
    lame_global_flags *gfp = lame_init();
    if (gfp == NULL) return 0;
    lame_set_in_samplerate(gfp, sampleRate);
    lame_set_num_channels(gfp, channels);
    lame_set_mode(gfp, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_brate(gfp, bitrate);
    lame_set_quality(gfp, quality);
    lame_set_VBR(gfp, vbr_off);
    lame_set_bWriteVbrTag(gfp, 1);
    if (lame_init_params(gfp) < 0) {
        lame_close(gfp);
        return 0;
    }
    return (jlong) (intptr_t) gfp;
}

JNIEXPORT jint JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeEncode(JNIEnv *env, jclass clazz,
                                                           jlong handle, jshortArray pcm,
                                                           jint frames, jbyteArray out) {
    lame_global_flags *gfp = (lame_global_flags *) (intptr_t) handle;
    if (gfp == NULL || pcm == NULL || out == NULL || frames <= 0) return -1;

    jshort *samples = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (samples == NULL) return -1;
    jbyte *outBuf = (*env)->GetByteArrayElements(env, out, NULL);
    if (outBuf == NULL) {
        (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
        return -1;
    }
    jsize outCap = (*env)->GetArrayLength(env, out);

    int written = lame_encode_buffer_interleaved(gfp, (short int *) samples, frames,
                                                (unsigned char *) outBuf, (int) outCap);

    (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, out, outBuf, 0);
    if (written < 0) {
        LOGE("lame_encode_buffer_interleaved failed: %d", written);
        return -1;
    }
    return written;
}

JNIEXPORT jint JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeFlush(JNIEnv *env, jclass clazz,
                                                          jlong handle, jbyteArray out) {
    lame_global_flags *gfp = (lame_global_flags *) (intptr_t) handle;
    if (gfp == NULL || out == NULL) return -1;
    jbyte *outBuf = (*env)->GetByteArrayElements(env, out, NULL);
    if (outBuf == NULL) return -1;
    jsize outCap = (*env)->GetArrayLength(env, out);
    int written = lame_encode_flush(gfp, (unsigned char *) outBuf, (int) outCap);
    (*env)->ReleaseByteArrayElements(env, out, outBuf, 0);
    return written < 0 ? 0 : written;
}

JNIEXPORT void JNICALL
Java_com_enderstudio_btvstudio_core_Mp3Encoder_nativeClose(JNIEnv *env, jclass clazz, jlong handle) {
    lame_global_flags *gfp = (lame_global_flags *) (intptr_t) handle;
    if (gfp != NULL) {
        lame_close(gfp);
    }
}
