#include <jni.h>
#include <stdlib.h>

// In jni_android.go.
extern void *hearthCall(void *in, int inLen, int *outLen);

// dev.hearth.casaos.data.TailnetNative.call(ByteArray): ByteArray
JNIEXPORT jbyteArray JNICALL
Java_dev_hearth_casaos_data_TailnetNative_call(JNIEnv *env, jobject self, jbyteArray request) {
    (void) self;
    jsize len = (*env)->GetArrayLength(env, request);
    void *in = malloc(len > 0 ? (size_t) len : 1);
    if (in == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, request, 0, len, in);

    int outLen = 0;
    void *out = hearthCall(in, len, &outLen);
    free(in);

    jbyteArray answer = (*env)->NewByteArray(env, outLen);
    if (answer != NULL) (*env)->SetByteArrayRegion(env, answer, 0, outLen, out);
    free(out);
    return answer;
}
