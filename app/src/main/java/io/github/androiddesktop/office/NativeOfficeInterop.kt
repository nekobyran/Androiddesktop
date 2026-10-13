package io.github.androiddesktop.office

import org.libreoffice.kit.Document

/** Standard UTF-8/binary boundaries; the upstream String paste JNI uses UTF-16 length. */
internal object NativeOfficeInterop {
    init { System.loadLibrary("androiddesktop_office_jni") }
    @JvmStatic external fun paste(document: Document, mimeType: String, bytes: ByteArray): Boolean
    @JvmStatic external fun selection(document: Document): ByteArray
}
