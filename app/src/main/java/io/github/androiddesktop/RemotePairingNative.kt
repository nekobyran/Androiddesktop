package io.github.androiddesktop

/** JNI boundary for Androiddesktop's SPAKE2 server handshake. */
object RemotePairingNative {
    init {
        System.loadLibrary("androiddesktop_pairing_jni")
    }

    @JvmStatic
    external fun serverExchange(
        code: String,
        clientId: String,
        deviceId: String,
        clientMessage: String,
        certificateSha256: String,
    ): String
}
