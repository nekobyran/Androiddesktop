package io.github.androiddesktop

import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.ainavol.sdk.EmbeddedAgentNative
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AinavolEmbeddedAgentSdkTest {
    @Test
    fun jniV1LoadsAndOpensTheSharedHost() {
        assertEquals(1, AinavolEmbeddedAgentSdk.ABI_VERSION)
        assertEquals(1, AinavolEmbeddedAgentSdk.runtimeVersion())
        val host = AinavolEmbeddedAgentSdk.open()
        assertNotEquals(0L, host)
        AinavolEmbeddedAgentSdk.close(host)
        val agentHost = AinavolEmbeddedAgentSdk.openAgentProfile()
        assertNotEquals(0L, agentHost)
        val spec = HegimiAinavolTurn.buildSpec(
            "gpt-4o-mini",
            "https://api.openai.com/v1/responses",
            "hello",
        )
        val disclosure = JSONObject(
            String(EmbeddedAgentNative.nativePrepare(agentHost, spec, null), Charsets.UTF_8),
        )
        assertTrue(disclosure.getLong("ticket") > 0L)
        AinavolEmbeddedAgentSdk.close(agentHost)
    }
}
