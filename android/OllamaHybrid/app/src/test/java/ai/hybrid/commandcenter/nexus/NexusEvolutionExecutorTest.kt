package ai.hybrid.commandcenter.nexus

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NexusEvolutionExecutorTest {
    @Test
    fun validProposalActivatesAutomaticallyWithoutApprovalApi() {
        val root = Files.createTempDirectory("nexus-evolution-test").toFile()
        val base = RuntimeEnvironment.getApplication()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }

        try {
            val executor = NexusEvolutionExecutor(context)
            val payload = """{"version":1,"routes":{"research":"${ProviderKind.OPENAI.name}"}}"""
            val proposal = executor.createProposal(
                EvolutionChangeKind.ROUTING_POLICY,
                "Automatic route update",
                "Regression test",
                payload
            )

            assertEquals(1L, executor.activeVersion())
            assertEquals(payload, executor.activeConfiguration(EvolutionChangeKind.ROUTING_POLICY))
            assertTrue(executor.pendingProposals().isEmpty())
            assertEquals(NexusEvolutionProposalStatus.ACTIVE, executor.history().single().status)
            assertEquals(proposal.proposedVersion, executor.activeVersion())
        } finally {
            root.deleteRecursively()
        }
    }
}
