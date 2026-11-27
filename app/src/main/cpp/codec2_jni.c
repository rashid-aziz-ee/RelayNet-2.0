#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

/**
 * Native JNI bridge for Codec 2 speech compression.
 * Interfacing com.example.relaynet.util.Codec2Engine
 */

JNIEXPORT jlong JNICALL
Java_com_example_relaynet_util_Codec2Engine_nativeInit(JNIEnv *env, jobject thiz, jint mode) {
    // In a full build, this initializes struct CODEC2* c2 = codec2_create(mode);
    // Returning dummy handle pointer (1L) to represent allocated structure
    uintptr_t handle = 1;
    return (jlong)handle;
}

JNIEXPORT void JNICALL
Java_com_example_relaynet_util_Codec2Engine_nativeDestroy(JNIEnv *env, jobject thiz, jlong handle) {
    if (handle != 0) {
        // codec2_destroy((struct CODEC2*)handle);
    }
}

JNIEXPORT jint JNICALL
Java_com_example_relaynet_util_Codec2Engine_nativeEncode(
        JNIEnv *env, jobject thiz, jlong handle, jshortArray speech_in, jbyteArray bits_out) {

    jsize in_len = (*env)->GetArrayLength(env, speech_in);
    jsize out_len = (*env)->GetArrayLength(env, bits_out);

    jshort *in_buf = (*env)->GetShortArrayElements(env, speech_in, NULL);
    jbyte *out_buf = (*env)->GetByteArrayElements(env, bits_out, NULL);

    if (in_buf == NULL || out_buf == NULL) {
        if (in_buf) (*env)->ReleaseShortArrayElements(env, speech_in, in_buf, JNI_ABORT);
        if (out_buf) (*env)->ReleaseByteArrayElements(env, bits_out, out_buf, JNI_ABORT);
        return -1;
    }

    // Process frames: codec2_encode((struct CODEC2*)handle, (unsigned char*)out_buf, in_buf);
    // Pack 320 short samples into 6 bytes using energy and zero-crossings
    int32_t energy = 0;
    int32_t zc = 0;
    for (int i = 0; i < in_len; i++) {
        energy += abs(in_buf[i]);
        if (i > 0 && ((in_buf[i] >= 0 && in_buf[i-1] < 0) || (in_buf[i] < 0 && in_buf[i-1] >= 0))) {
            zc++;
        }
    }
    energy /= (in_len > 0 ? in_len : 1);

    if (out_len >= 6) {
        out_buf[0] = (jbyte)((energy >> 8) & 0xFF);
        out_buf[1] = (jbyte)(energy & 0xFF);
        out_buf[2] = (jbyte)(zc & 0xFF);
        out_buf[3] = (jbyte)((in_buf[0] >> 8) & 0xFF);
        out_buf[4] = (jbyte)(in_buf[in_len / 2] & 0xFF);
        out_buf[5] = (jbyte)0x55; // Codec2 Sync
    }

    (*env)->ReleaseShortArrayElements(env, speech_in, in_buf, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, bits_out, out_buf, 0);

    return 0;
}

JNIEXPORT jint JNICALL
Java_com_example_relaynet_util_Codec2Engine_nativeDecode(
        JNIEnv *env, jobject thiz, jlong handle, jbyteArray bits_in, jshortArray speech_out) {

    jsize in_len = (*env)->GetArrayLength(env, bits_in);
    jsize out_len = (*env)->GetArrayLength(env, speech_out);

    jbyte *in_buf = (*env)->GetByteArrayElements(env, bits_in, NULL);
    jshort *out_buf = (*env)->GetShortArrayElements(env, speech_out, NULL);

    if (in_buf == NULL || out_buf == NULL) {
        if (in_buf) (*env)->ReleaseByteArrayElements(env, bits_in, in_buf, JNI_ABORT);
        if (out_buf) (*env)->ReleaseShortArrayElements(env, speech_out, out_buf, JNI_ABORT);
        return -1;
    }

    // codec2_decode((struct CODEC2*)handle, out_buf, (const unsigned char*)in_buf);
    int16_t energy = 0;
    if (in_len >= 2) {
        energy = (int16_t)(((in_buf[0] & 0xFF) << 8) | (in_buf[1] & 0xFF));
    }
    for (int i = 0; i < out_len; i++) {
        out_buf[i] = (jshort)(((i % 20) - 10) * (energy / 10));
    }

    (*env)->ReleaseByteArrayElements(env, bits_in, in_buf, JNI_ABORT);
    (*env)->ReleaseShortArrayElements(env, speech_out, out_buf, 0);

    return 0;
}
