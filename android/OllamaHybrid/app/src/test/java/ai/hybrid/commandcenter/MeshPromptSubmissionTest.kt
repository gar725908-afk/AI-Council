package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.mesh.MeshTaskOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshPromptSubmissionTest {
    @Test fun passesTheFullDraftToThePeerSelectionOrDirectRoute() = runBlocking {
        val draft = "   " + "текст ".repeat(1_000) + "хвост\n"
        val result = submitMeshPrompt(draft) { params ->
            assertEquals(draft, params.getString("prompt"))
            MeshTaskOutcome(true, "ok", null, 1)
        }
        assertTrue(result.ok)
    }

    @Test fun preservesTheEntireInputWhenThePeerProtocolReportsAnError() = runBlocking {
        val draft = "начало" + "\u0000".repeat(6_000) + "конец"
        val result = submitMeshPrompt(draft) { params ->
            assertEquals(draft, params.getString("prompt"))
            throw IllegalArgumentException("peer error")
        }
        assertFalse(result.ok)
        assertEquals("peer error", result.error)
    }
}
