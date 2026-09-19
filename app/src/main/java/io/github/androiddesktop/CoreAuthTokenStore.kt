package io.github.androiddesktop

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.SecureRandom

class CoreAuthTokenStore(context: Context) {
    private val appContext = context.applicationContext

        fun ensureToken(): String = synchronized(PROCESS_LOCK) {
        val token = readValid(tokenFile())
            ?: readValid(shellTokenFile())?.also { writeAtomically(tokenFile(), it) }
            ?: run {
                val bytes = ByteArray(32)
                SecureRandom().nextBytes(bytes)
                Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE).also {
                    writeAtomically(tokenFile(), it)
                }
            }
        shellTokenFile()?.let { shellFile ->
            if (readValid(shellFile) != token) writeAtomically(shellFile, token)
        }
        token
    }

    fun tokenFile(): File = File(appContext.filesDir, TOKEN_FILE_NAME)

    fun shellTokenFile(): File? =
        appContext.getExternalFilesDir(null)?.let { File(it, TOKEN_FILE_NAME) }

    private fun readValid(file: File?): String? {
        if (file?.isFile != true) return null
        return runCatching { file.readText(Charsets.UTF_8).trim() }
            .getOrNull()
                        ?.takeIf(DesktopCoreNative::adbValidToken)
    }

    private fun writeAtomically(file: File, token: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(token, Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(token, Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        const val TOKEN_FILE_NAME = "androiddesktop-core.token"
        
        private val PROCESS_LOCK = Any()
    }
}
