package io.github.androiddesktop

import ai.ainavol.sdk.EmbeddedAgentNative

/**
 * Thin Android entry point for the shared Ainavol Agent core.
 *
 * The SDK owns composition, permissions, generation/rollback and the Agent
 * driver. hegimi supplies the model loop package, tools, approvals, credentials
 * and platform actions through the versioned plugin contract. This wrapper only
 * exposes the JNI ABI version and a guarded open/close pair; it deliberately does
 * not duplicate Agent policy in Kotlin.
 */
internal object AinavolEmbeddedAgentSdk {
    const val ABI_VERSION: Int = EmbeddedAgentNative.ABI_VERSION

    fun runtimeVersion(): Int = EmbeddedAgentNative.nativeVersion()

    fun open(): Long = EmbeddedAgentNative.nativeOpen(ABI_VERSION)

    fun openAgentProfile(): Long = EmbeddedAgentNative.nativeOpenAgentProfile(ABI_VERSION)

    fun close(host: Long) {
        if (host != 0L) EmbeddedAgentNative.nativeClose(host)
    }
}
