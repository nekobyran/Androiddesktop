package io.github.androiddesktop

/** JNI boundary for Androiddesktop's SPAKE2 server handshake and pairing guard policy. */
object RemotePairingNative {
    init {
        System.loadLibrary("androiddesktop_pairing_jni")
    }

    /**
     * Returns 0 when an attempt may proceed, a positive retry delay for an existing lock,
     * or a negative retry delay when this call newly triggered a lock and the pairing code
     * should be rotated by the Android lifecycle layer.
     */
    @JvmStatic
    external fun pairingGuardBeginAttempt(nowElapsedMs: Long): Long

    /** Uses the same signed retry-delay contract as [pairingGuardBeginAttempt]. */
    @JvmStatic
    external fun pairingGuardRegisterFailure(nowElapsedMs: Long): Long

    /** Returns whether the Android lifecycle layer should generate a fresh pairing code. */
    @JvmStatic
    external fun pairingGuardRegisterSuccess(): Boolean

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
