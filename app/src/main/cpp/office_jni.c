#define LOK_USE_UNSTABLE_API
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <LibreOfficeKit/LibreOfficeKit.h>

/* Matches the official Java Kit handle. LOK calls stay on NativeOfficeEngine's worker. */
static void *native_handle(JNIEnv *env, jobject document) {
    jclass type = (*env)->GetObjectClass(env, document);
    jfieldID field = (*env)->GetFieldID(env, type, "handle", "Ljava/nio/ByteBuffer;");
    jobject buffer = (*env)->GetObjectField(env, document, field);
    void *handle = (*env)->GetDirectBufferAddress(env, buffer);
    (*env)->DeleteLocalRef(env, buffer);
    (*env)->DeleteLocalRef(env, type);
    return handle;
}

static char *utf8_text(JNIEnv *env, jbyteArray bytes) {
    jsize length = (*env)->GetArrayLength(env, bytes);
    char *text = malloc((size_t) length + 1);
    (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *) text);
    text[length] = '\0';
    return text;
}

JNIEXPORT jboolean JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_paste(
    JNIEnv *env, jclass type, jobject document, jstring mime, jbyteArray bytes) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    const char *mime_type = (*env)->GetStringUTFChars(env, mime, NULL);
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    size_t length = (size_t) (*env)->GetArrayLength(env, bytes);
    int result = handle->pClass->paste(handle, mime_type, (const char *) data, length);
    (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, mime, mime_type);
    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_selection(
    JNIEnv *env, jclass type, jobject document, jstring mime) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    const char *mime_type = (*env)->GetStringUTFChars(env, mime, NULL);
    char *text = handle->pClass->getTextSelection(handle, mime_type, NULL);
    (*env)->ReleaseStringUTFChars(env, mime, mime_type);
    const char *selected = text ? text : "";
    size_t length = strlen(selected);
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize) length);
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize) length, (const jbyte *) selected);
    free(text);
    return bytes;
}

JNIEXPORT jboolean JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_saveAs(
    JNIEnv *env, jclass type, jobject document, jstring url, jstring format, jbyteArray options) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    const char *target = (*env)->GetStringUTFChars(env, url, NULL);
    const char *file_format = (*env)->GetStringUTFChars(env, format, NULL);
    char *filter_options = utf8_text(env, options);
    int result = handle->pClass->saveAs(handle, target, file_format, filter_options);
    free(filter_options);
    (*env)->ReleaseStringUTFChars(env, format, file_format);
    (*env)->ReleaseStringUTFChars(env, url, target);
    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_setReadOnly(
    JNIEnv *env, jclass type, jobject document, jint view_id, jboolean read_only) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    handle->pClass->setViewReadOnly(handle, view_id, read_only == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_password(
    JNIEnv *env, jclass type, jobject office, jbyteArray url, jbyteArray password) {
    (void) type;
    LibreOfficeKit *handle = native_handle(env, office);
    char *target = utf8_text(env, url);
    char *value = password ? utf8_text(env, password) : NULL;
    handle->pClass->setDocumentPassword(handle, target, value);
    free(value);
    free(target);
}

JNIEXPORT void JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_command(
    JNIEnv *env, jclass type, jobject document, jstring command, jbyteArray arguments) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    const char *name = (*env)->GetStringUTFChars(env, command, NULL);
    char *json = utf8_text(env, arguments);
    handle->pClass->postUnoCommand(handle, name, json, true);
    free(json);
    (*env)->ReleaseStringUTFChars(env, command, name);
}

JNIEXPORT jbyteArray JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_commandValues(
    JNIEnv *env, jclass type, jobject document, jstring command) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    const char *name = (*env)->GetStringUTFChars(env, command, NULL);
    char *json = handle->pClass->getCommandValues(handle, name);
    (*env)->ReleaseStringUTFChars(env, command, name);
    if (!json) return (*env)->NewByteArray(env, 0);
    size_t length = strlen(json);
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize) length);
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize) length, (const jbyte *) json);
    free(json);
    return bytes;
}

JNIEXPORT jint JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_viewId(
    JNIEnv *env, jclass type, jobject document) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    return handle->pClass->getView(handle);
}

JNIEXPORT void JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_activate(
    JNIEnv *env, jclass type, jobject document, jint view_id) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    handle->pClass->setView(handle, view_id);
}

JNIEXPORT jintArray JNICALL Java_io_github_androiddesktop_office_NativeOfficeInterop_viewState(
    JNIEnv *env, jclass type, jobject document) {
    (void) type;
    LibreOfficeKitDocument *handle = native_handle(env, document);
    int count = handle->pClass->getViewsCount(handle);
    int *state = calloc((size_t) count + 4, sizeof(int));
    state[0] = handle->pClass->getView(handle);
    state[1] = count;
    state[2] = handle->pClass->getPart(handle);
    state[3] = handle->pClass->getEditMode(handle);
    if (count > 0) handle->pClass->getViewIds(handle, state + 4, (size_t) count);
    jintArray result = (*env)->NewIntArray(env, count + 4);
    (*env)->SetIntArrayRegion(env, result, 0, count + 4, (const jint *) state);
    free(state);
    return result;
}
