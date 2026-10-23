package io.github.androiddesktop.office

import org.libreoffice.kit.Document
import org.libreoffice.kit.Office

/** Standard UTF-8/binary boundaries; the upstream String paste JNI uses UTF-16 length. */
internal object NativeOfficeInterop {
    init { System.loadLibrary("androiddesktop_office_jni") }
    @JvmStatic external fun paste(document: Document, mimeType: String, bytes: ByteArray): Boolean
    @JvmStatic external fun selection(document: Document, mimeType: String): ByteArray
    @JvmStatic external fun saveAs(document: Document, url: String, format: String, options: ByteArray): Boolean
    @JvmStatic external fun setReadOnly(document: Document, viewId: Int, readOnly: Boolean)
    @JvmStatic external fun password(office: Office, url: ByteArray, password: ByteArray?)
    @JvmStatic external fun command(document: Document, name: String, arguments: ByteArray)
    @JvmStatic external fun commandValues(document: Document, command: String): ByteArray
    @JvmStatic external fun viewId(document: Document): Int
    @JvmStatic external fun activate(document: Document, viewId: Int)
    @JvmStatic external fun viewState(document: Document): IntArray
}
