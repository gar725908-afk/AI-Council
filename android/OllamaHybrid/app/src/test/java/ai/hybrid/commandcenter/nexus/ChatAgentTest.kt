package ai.hybrid.commandcenter.nexus

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatAgentTest {
    @Test
    fun keepsDmitriAsDefaultAndResolvesAlinaBySavedVoiceId() {
        assertEquals(ChatAgent.DMITRI, ChatAgent.forVoice(null))
        assertEquals(ChatAgent.ALINA, ChatAgent.forVoice("nexus.voice.alina"))
        assertNotEquals(ChatAgent.DMITRI.assetFolder, ChatAgent.ALINA.assetFolder)
        assertNotEquals(ChatAgent.DMITRI.cacheFolder, ChatAgent.ALINA.cacheFolder)
        assertNull(ChatAgent.forVoice("ru-ru-x-ruc-local"))
    }

    @Test
    fun savesAndRestoresVoiceSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val voice = VoiceOutput(context)
        try {
            voice.selectVoice(ChatAgent.ALINA.voiceId)
            val restored = VoiceOutput(context)
            try {
                assertEquals(ChatAgent.ALINA, ChatAgent.forVoice(restored.selectedVoice))
                restored.selectVoice(ChatAgent.DMITRI.voiceId)
                assertEquals(ChatAgent.DMITRI, ChatAgent.forVoice(restored.selectedVoice))
            } finally {
                restored.shutdown()
            }
        } finally {
            voice.shutdown()
        }
    }
}
