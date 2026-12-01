package io.github.androiddesktop

/** JNI boundary for Androiddesktop's SPAKE2 server handshake. */
object RemotePairingNative {
    init {
        System.loadLibrary("androiddesktop_pairing_jni")
    }

        @JvmStatic
    external fun validClientId(value: String): Boolean

    @JvmStatic
    external fun validDeviceId(value: String): Boolean

    @JvmStatic
    external fun validAccessToken(value: String): Boolean

    @JvmStatic
    external fun validTokenHash(value: String): Boolean

    @JvmStatic
    external fun validMessage(value: String): Boolean

    @JvmStatic
    external fun tokenHash(accessToken: String): String

        @JvmStatic
    external fun accessTokenMatches(storedHash: String, accessToken: String): Boolean

    @JvmStatic
    external fun pairingStateEmpty(): String

    @JvmStatic
    external fun pairingStateNormalize(stateJson: String): String

    @JvmStatic
    external fun pairingStatePair(stateJson: String, clientId: String, accessToken: String): String

    @JvmStatic
    external fun pairingStateAuthenticate(stateJson: String, accessToken: String): String

    @JvmStatic
    external fun pairingStateCount(stateJson: String): Int

    @JvmStatic
    external fun verifyProof(expected: String, actual: String): Boolean


    @JvmStatic
    external fun serverExchange(
        code: String,
        clientId: String,
        deviceId: String,
        clientMessage: String,
        certificateSha256: String,
    ): String
}
