package io.github.androiddesktop

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.security.auth.x500.X500Principal

class RemoteTlsIdentity {
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val sslContext: SSLContext

    val certificateSha256: String

    init {
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            createIdentity()
        }
        val certificate = keyStore.getCertificate(KEY_ALIAS) as? X509Certificate
            ?: throw IllegalStateException("remote TLS certificate is unavailable")
        certificateSha256 = MessageDigest.getInstance("SHA-256")
            .digest(certificate.encoded)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, null)
        }.keyManagers
        sslContext = SSLContext.getInstance("TLS").apply {
            init(keyManagers, null, SecureRandom())
        }
    }

    fun createServerSocket(port: Int): SSLServerSocket {
        require(port in 0..65535) { "invalid TLS server port=$port" }
        val socket = sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket
        socket.reuseAddress = true
        socket.needClientAuth = false
        socket.enabledProtocols = socket.supportedProtocols
            .filter { it == "TLSv1.3" || it == "TLSv1.2" }
            .toTypedArray()
        socket.bind(InetSocketAddress(port))
        return socket
    }

    private fun createIdentity() {
        val now = System.currentTimeMillis()
        val serial = BigInteger(160, SecureRandom()).abs().add(BigInteger.ONE)
        val specification = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
            .setCertificateSubject(X500Principal("CN=Androiddesktop Remote"))
            .setCertificateSerialNumber(serial)
            .setCertificateNotBefore(Date(now - ONE_DAY_MS))
            .setCertificateNotAfter(Date(now + TEN_YEARS_MS))
            .setUserAuthenticationRequired(false)
            .build()

        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).apply {
            initialize(specification)
        }.generateKeyPair()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "androiddesktop.remote.tls.v1"
        const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
        const val TEN_YEARS_MS = 3650L * ONE_DAY_MS
    }
}
