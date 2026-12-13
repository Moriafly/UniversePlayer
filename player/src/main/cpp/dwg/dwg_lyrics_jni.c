#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

extern size_t up_read_dwg_records(const char *, uint8_t *, size_t);

JNIEXPORT jbyteArray JNICALL
Java_com_moriafly_universeplayer_playback_DwgLyricNative_read(JNIEnv *env, jobject receiver, jbyteArray path)
{
    (void)receiver;
    if (!path)
        return NULL;
    jsize length = (*env)->GetArrayLength(env, path);
    if (length <= 0 || length > 8191)
        return NULL;
    char file[8192] = {0};
    (*env)->GetByteArrayRegion(env, path, 0, length, (jbyte *)file);
    if ((*env)->ExceptionCheck(env))
        return NULL;
    for (jsize i = 0; i < length; i++)
        if (file[i] == '\0')
            return NULL;

    const size_t capacity = 1024 * 1024;
    uint8_t *records = malloc(capacity);
    if (!records)
        return NULL;
    size_t got = up_read_dwg_records(file, records, capacity);
    jbyteArray result = NULL;
    if (got > 0 && got <= capacity) {
        result = (*env)->NewByteArray(env, (jsize)got);
        if (result)
            (*env)->SetByteArrayRegion(env, result, 0, (jsize)got, (const jbyte *)records);
    }
    free(records);
    return result;
}
