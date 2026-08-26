package io.github.androiddesktop

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.SecureRandom

class CoreAuthTokenStore(context: Context) {
    private val appContext = context.applicationContext

    fun ensureToken(): String = synchronized(PROCESS_LOCK) {
        readValid(tokenFile())?.let { return@synchronized it }

        // v0.3.x stored the token in externalFilesDir. Preserve it during migration so an
        // already-running core and the upgraded app keep the same authentication secret.
        readValid(legacyTokenFile())?.let { legacy ->
            writeAtomically(tokenFile(), legacy)
            return@synchronized legacy
        }

        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val token = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
        writeAtomically(tokenFile(), token)
        token
    }

    fun tokenFile(): File = File(appContext.filesDir, TOKEN_FILE_NAME)

    private fun legacyTokenFile(): File? =
        appContext.getExternalFilesDir(null)?.let { File(it, TOKEN_FILE_NAME) }

    private fun readValid(file: File?): String? {
        if (file?.isFile != true) return null
        return runCatching { file.readText(Charsets.UTF_8).trim() }
            .getOrNull()
            ?.takeIf { TOKEN_PATTERN.matches(it) }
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
        private val TOKEN_PATTERN = Regex("[A-Za-z0-9_-]{40,64}")
        private val PROCESS_LOCK = Any()
    }
}
