package io.github.androiddesktop

import android.content.Context
import android.util.Base64


import java.io.File
import java.security.SecureRandom


class RemotePairingStore(context: Context) {
    data class AuthenticatedClient(val clientId: String)

    private val lock = Any()
    private val directory = File(context.noBackupFilesDir, "remote-desktop")
    private val identityFile = File(directory, "device-id.txt")
        private val pairingsFile = File(directory, "paired-clients.json")
    private val deviceIdValue: String
    private var stateJson = RemotePairingNative.pairingStateEmpty()

    init {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("cannot create remote pairing directory")
        }
        deviceIdValue = loadOrCreateDeviceId()
        stateJson = loadPairings()
    }


    val deviceId: String
        get() = deviceIdValue

        fun pairedClientCount(): Int = synchronized(lock) {
        RemotePairingNative.pairingStateCount(stateJson)
    }

    fun pair(clientId: String, accessToken: String) {
        synchronized(lock) {
            stateJson = RemotePairingNative.pairingStatePair(stateJson, clientId, accessToken)
            persistPairingsLocked()
        }
    }

    fun authenticate(accessToken: String): AuthenticatedClient? = synchronized(lock) {
        RemotePairingNative.pairingStateAuthenticate(stateJson, accessToken)
            .takeIf { it.isNotEmpty() }
            ?.let(::AuthenticatedClient)
    }


    private fun loadOrCreateDeviceId(): String {
        if (identityFile.exists()) {
                        val existing = identityFile.readText(Charsets.UTF_8).trim()
            require(RemotePairingNative.validDeviceId(existing)) { "invalid persisted remote device id" }
            return existing
        }
        val bytes = ByteArray(18)
        SecureRandom().nextBytes(bytes)
                val created = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        identityFile.writeText(created, Charsets.UTF_8)
        return created
    }

        private fun loadPairings(): String {
        if (!pairingsFile.exists()) return RemotePairingNative.pairingStateEmpty()
        return RemotePairingNative.pairingStateNormalize(pairingsFile.readText(Charsets.UTF_8))
    }

    private fun persistPairingsLocked() {
        val temporary = File(directory, "paired-clients.json.tmp")
        temporary.writeText(stateJson, Charsets.UTF_8)
        if (pairingsFile.exists() && !pairingsFile.delete()) {
            throw IllegalStateException("cannot replace remote pairing store")
        }
        if (!temporary.renameTo(pairingsFile)) {
            throw IllegalStateException("cannot commit remote pairing store")
        }
    }

}
