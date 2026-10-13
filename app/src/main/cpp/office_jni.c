#define LOK_USE_UNSTABLE_API
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <LibreOfficeKit/LibreOfficeKit.h>

/* Matches the official Java Kit handle. LOK calls stay on NativeOfficeEngine's worker. */
static LibreOfficeKitDocument *document_handle(JNIEnv *env, jobject document) {
    jclass type = (*env)->GetObjectClass(env, document);
    jfieldID field = (*env)->GetFieldID(env, type, "handle", "Ljava/nio/ByteBuffer;");
    jobject buffer = (*env)->GetObjectField(env, document, field);
    LibreOfficeKitDocument *handle = (*env)->GetDirectBufferAddress(env, buffer);
    (*env)->DeleteLocalRef(env, buffer);
    (*env)->DeleteLocalRef(env, type);
    return handle;
}

JNIEXPORT jboolean JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_paste(
    JNIEnv *env, jclass type, jobject document, jstring mime, jbyteArray bytes) {
    (void) type;
    LibreOfficeKitDocument *handle = document_handle(env, document);
    const char *mime_type = (*env)->GetStringUTFChars(env, mime, NULL);
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    size_t length = (size_t) (*env)->GetArrayLength(env, bytes);
    int result = handle->pClass->paste(handle, mime_type, (const char *) data, length);
    (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, mime, mime_type);
    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_selection(
    JNIEnv *env, jclass type, jobject document) {
    (void) type;
    LibreOfficeKitDocument *handle = document_handle(env, document);
    char *text = handle->pClass->getTextSelection(handle, "text/plain;charset=utf-8", NULL);
    const char *selected = text ? text : "";
    size_t length = strlen(selected);
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize) length);
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize) length, (const jbyte *) selected);
    free(text);
    return bytes;
}
