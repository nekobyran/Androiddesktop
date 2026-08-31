package io.github.androiddesktop

import android.content.Context
import android.util.Base64

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom


class RemotePairingStore(context: Context) {
    data class AuthenticatedClient(val clientId: String)

    private val lock = Any()
    private val directory = File(context.noBackupFilesDir, "remote-desktop")
    private val identityFile = File(directory, "device-id.txt")
    private val pairingsFile = File(directory, "paired-clients.json")
    private val deviceIdValue: String
    private val clients = linkedMapOf<String, String>()

    init {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("cannot create remote pairing directory")
        }
        deviceIdValue = loadOrCreateDeviceId()
        loadPairings()
    }

    val deviceId: String
        get() = deviceIdValue

    fun pairedClientCount(): Int = synchronized(lock) { clients.size }

    fun pair(clientId: String, accessToken: String) {
        require(CLIENT_ID_PATTERN.matches(clientId)) { "invalid remote client id" }
        require(ACCESS_TOKEN_PATTERN.matches(accessToken)) { "invalid remote access token" }
        synchronized(lock) {
            clients[clientId] = tokenHash(accessToken)
            persistPairingsLocked()
        }
    }

    fun authenticate(accessToken: String): AuthenticatedClient? {
        if (!ACCESS_TOKEN_PATTERN.matches(accessToken)) return null
        val suppliedHash = tokenHash(accessToken).toByteArray(Charsets.US_ASCII)
        return synchronized(lock) {
            clients.entries.firstOrNull { (_, storedHash) ->
                MessageDigest.isEqual(
                    storedHash.toByteArray(Charsets.US_ASCII),
                    suppliedHash,
                )
            }?.let { AuthenticatedClient(it.key) }
        }
    }

    private fun loadOrCreateDeviceId(): String {
        if (identityFile.exists()) {
            val existing = identityFile.readText(Charsets.UTF_8).trim()
            require(DEVICE_ID_PATTERN.matches(existing)) { "invalid persisted remote device id" }
            return existing
        }
        val bytes = ByteArray(18)
        SecureRandom().nextBytes(bytes)
                val created = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        identityFile.writeText(created, Charsets.UTF_8)
        return created
    }

    private fun loadPairings() {
        if (!pairingsFile.exists()) return
        val root = JSONObject(pairingsFile.readText(Charsets.UTF_8))
        val schema = root.getInt("schema")
        require(schema == SCHEMA_VERSION) { "unsupported remote pairing schema=$schema" }
        val array = root.getJSONArray("clients")
        synchronized(lock) {
            clients.clear()
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val clientId = item.getString("clientId")
                val hash = item.getString("tokenSha256")
                require(CLIENT_ID_PATTERN.matches(clientId)) { "invalid persisted remote client id" }
                require(TOKEN_HASH_PATTERN.matches(hash)) { "invalid persisted remote token hash" }
                clients[clientId] = hash
            }
        }
    }

    private fun persistPairingsLocked() {
        val array = JSONArray()
        clients.forEach { (clientId, hash) ->
            array.put(
                JSONObject()
                    .put("clientId", clientId)
                    .put("tokenSha256", hash),
            )
        }
        val root = JSONObject()
            .put("schema", SCHEMA_VERSION)
            .put("clients", array)
        val temporary = File(directory, "paired-clients.json.tmp")
        temporary.writeText(root.toString(), Charsets.UTF_8)
        if (pairingsFile.exists() && !pairingsFile.delete()) {
            throw IllegalStateException("cannot replace remote pairing store")
        }
        if (!temporary.renameTo(pairingsFile)) {
            throw IllegalStateException("cannot commit remote pairing store")
        }
    }

    private fun tokenHash(accessToken: String): String = MessageDigest.getInstance("SHA-256")
        .digest(accessToken.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        private const val SCHEMA_VERSION = 1
        private val DEVICE_ID_PATTERN = Regex("[A-Za-z0-9_-]{20,64}")
        private val CLIENT_ID_PATTERN = Regex("[A-Za-z0-9_-]{16,80}")
        private val ACCESS_TOKEN_PATTERN = Regex("[A-Za-z0-9_-]{40,64}")
        private val TOKEN_HASH_PATTERN = Regex("[a-f0-9]{64}")
    }
}
