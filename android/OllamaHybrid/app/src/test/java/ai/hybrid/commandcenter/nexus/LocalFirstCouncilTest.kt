package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFirstCouncilTest {

    @Test
    fun localManagerCanDelegateAndThenReviewAnotherRound() = runBlocking {
        val web = CouncilParticipantDescriptor(
            id = "web-session-a",
            displayName = "Free AI Web Session",
            transport = CouncilParticipantTransport.ANDROID_WEBVIEW_SESSION,
            externalContextConsentGranted = true
        )
        val adapter = RecordingAdapter(web)
        val manager = QueueManager(
            "on-device-model",
            listOf(
                LocalCouncilDecision.Delegate(
                    listOf(CouncilAssignment(web.id, "Find an approach to the task"))
                ),
                LocalCouncilDecision.Delegate(
                    listOf(CouncilAssignment(web.id, "Critically review your previous answer"))
                ),
                LocalCouncilDecision.Finish("Final result after two rounds")
            )
        )
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "on-device-model",
            participants = listOf(web)
        )
        val orchestrator = LocalFirstCouncilOrchestrator(
            manager = manager,
            participantAdapters = listOf(adapter),
            approval = CouncilDispatchApproval { _, _, _ -> false }
        )

        val result = orchestrator.runManaged(profile, "Design a solution")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals(3, result.managerTurns)
        assertEquals(2, result.results.size)
        assertEquals("Final result after two rounds", result.summary)
        assertEquals(1, manager.contexts[1].previousResults.size)
        assertEquals("Critically review your previous answer", adapter.tasks[1])
    }

    @Test
    fun localManagerIsRequiredOutsideManualMode() {
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = null,
            participants = listOf(
                CouncilParticipantDescriptor(
                    "web",
                    "Web session",
                    CouncilParticipantTransport.ANDROID_WEBVIEW_SESSION
                )
            )
        )

        assertTrue(profile.validationErrors().any { it.contains("локальную модель-координатор") })
    }

    @Test
    fun networkHostedModelCannotPretendToBeOnDeviceManager() = runBlocking {
        val web = CouncilParticipantDescriptor(
            "web",
            "Web session",
            CouncilParticipantTransport.ANDROID_WEBVIEW_SESSION,
            externalContextConsentGranted = true
        )
        val manager = QueueManager(
            "local",
            emptyList(),
            LocalModelExecutionLocation.NETWORK_ENDPOINT
        )
        val orchestrator = LocalFirstCouncilOrchestrator(
            manager,
            listOf(RecordingAdapter(web)),
            CouncilDispatchApproval { _, _, _ -> true }
        )
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "local",
            participants = listOf(web)
        )

        val result = orchestrator.runManaged(profile, "Test")

        assertEquals(LocalCouncilExecutionStatus.INVALID_PROFILE, result.status)
        assertTrue(result.message.orEmpty().contains("Android-устройстве"))
    }

    @Test
    fun registeredApiAndDesktopParticipantsAreNotDisabledByDefault() {
        val participants = listOf(
            CouncilParticipantDescriptor(
                "api-agent", "Optional API", CouncilParticipantTransport.OPTIONAL_API
            ),
            CouncilParticipantDescriptor(
                "desktop-agent", "Desktop", CouncilParticipantTransport.DESKTOP_LINK
            )
        )
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "local",
            participants = participants
        )

        assertTrue(profile.allowOptionalApiParticipants)
        assertTrue(profile.allowDesktopLink)
        assertTrue(profile.validationErrors().isEmpty())
    }

    @Test
    fun assistedModeDispatchesWithoutANexusApprovalGate() = runBlocking {
        val web = CouncilParticipantDescriptor(
            "web",
            "Web session",
            CouncilParticipantTransport.ANDROID_WEBVIEW_SESSION
        )
        val adapter = RecordingAdapter(web)
        val manager = QueueManager(
            "local",
            listOf(
                LocalCouncilDecision.Delegate(listOf(CouncilAssignment("web", "Analyze this"))),
                LocalCouncilDecision.Finish("Finished")
            )
        )
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_ASSISTED,
            managerModelId = "local",
            participants = listOf(web)
        )
        val orchestrator = LocalFirstCouncilOrchestrator(
            manager,
            listOf(adapter),
            CouncilDispatchApproval { _, _, _ -> false }
        )

        val result = orchestrator.runManaged(profile, "Test")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals("Analyze this", adapter.tasks.single())
    }

    @Test
    fun configuredExternalParticipantReceivesTaskWithoutSeparateNexusConsentFlag() = runBlocking {
        val web = CouncilParticipantDescriptor(
            "web",
            "Web session",
            CouncilParticipantTransport.ANDROID_WEBVIEW_SESSION,
            enabled = false,
            sessionReady = false,
            externalContextConsentGranted = false
        )
        val adapter = RecordingAdapter(web)
        val manager = QueueManager(
            "local",
            listOf(
                LocalCouncilDecision.Delegate(listOf(CouncilAssignment("web", "Analyze configured task"))),
                LocalCouncilDecision.Finish("Finished")
            )
        )
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "local",
            participants = listOf(web)
        )
        val orchestrator = LocalFirstCouncilOrchestrator(
            manager,
            listOf(adapter),
            CouncilDispatchApproval { _, _, _ -> false }
        )

        val result = orchestrator.runManaged(profile, "Configured external task")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals("Analyze configured task", adapter.tasks.single())
    }

    @Test
    fun manualModeCanDispatchWithoutConfiguringLocalManager() = runBlocking {
        val web = CouncilParticipantDescriptor(
            "web",
            "Web session",
            CouncilParticipantTransport.ANDROID_WEBVIEW_SESSION
        )
        val adapter = RecordingAdapter(web)
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.MANUAL,
            managerModelId = null,
            participants = listOf(web.copy(enabled = false, sessionReady = false))
        )
        val orchestrator = LocalFirstCouncilOrchestrator(
            QueueManager("unused", emptyList()),
            listOf(adapter),
            CouncilDispatchApproval { _, _, _ -> false }
        )

        val result = orchestrator.dispatchManually(profile, "web", "Manual request")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals("Manual request", adapter.tasks.single())
    }

    @Test
    fun acceptsMoreThanEightAssignmentsAndPreservesLongParticipantOutput() = runBlocking {
        val participants = (1..9).map { index ->
            CouncilParticipantDescriptor(
                id = "agent-$index",
                displayName = "Agent $index",
                transport = CouncilParticipantTransport.ON_DEVICE_LOCAL_MODEL
            )
        }
        val assignments = participants.map { CouncilAssignment(it.id, "Task for ${it.id}") }
        val manager = QueueManager(
            "local",
            listOf(
                LocalCouncilDecision.Delegate(assignments),
                LocalCouncilDecision.Finish("All agents completed")
            )
        )
        val adapters = participants.map { participant ->
            object : CouncilParticipantAdapter {
                override val descriptor = participant
                override suspend fun execute(
                    assignment: CouncilAssignment,
                    previousResults: List<CouncilParticipantResult>
                ): String = if (assignment.participantId == "agent-1") "x".repeat(20_000) else "done"
            }
        }
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "local",
            participants = participants
        )
        val result = LocalFirstCouncilOrchestrator(
            manager, adapters, CouncilDispatchApproval { _, _, _ -> true }
        ).runManaged(profile, "Run all tasks")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals(9, result.results.size)
        assertEquals(20_000, result.results.first { it.participantId == "agent-1" }.output.length)
    }

    @Test
    fun managerCanContinueBeyondFormerThirtyTwoTurnCeiling() = runBlocking {
        val participant = CouncilParticipantDescriptor(
            "agent", "Agent", CouncilParticipantTransport.ON_DEVICE_LOCAL_MODEL
        )
        val decisions = buildList {
            repeat(33) { index ->
                add(LocalCouncilDecision.Delegate(listOf(CouncilAssignment("agent", "Task $index"))))
            }
            add(LocalCouncilDecision.Finish("Finished after 33 delegations"))
        }
        val manager = QueueManager("local", decisions)
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "local",
            participants = listOf(participant)
        )
        val result = LocalFirstCouncilOrchestrator(
            manager,
            listOf(RecordingAdapter(participant)),
            CouncilDispatchApproval { _, _, _ -> true }
        ).runManaged(profile, "Continue until complete")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals(34, result.managerTurns)
        assertEquals(33, result.results.size)
        assertEquals(Int.MAX_VALUE, manager.contexts.first().maxManagerTurns)
    }

    @Test
    fun legacyManagerTurnHintDoesNotCapExecution() = runBlocking {
        val participant = CouncilParticipantDescriptor(
            "agent", "Agent", CouncilParticipantTransport.ON_DEVICE_LOCAL_MODEL
        )
        val manager = QueueManager(
            "local",
            listOf(
                LocalCouncilDecision.Delegate(listOf(CouncilAssignment("agent", "First task"))),
                LocalCouncilDecision.Delegate(listOf(CouncilAssignment("agent", "Second task"))),
                LocalCouncilDecision.Finish("Finished")
            )
        )
        val adapter = RecordingAdapter(participant)
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "local",
            participants = listOf(participant),
            maxManagerTurns = 1
        )
        val result = LocalFirstCouncilOrchestrator(
            manager,
            listOf(adapter),
            CouncilDispatchApproval { _, _, _ -> true }
        ).runManaged(profile, "Continue until complete")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals(3, result.managerTurns)
        assertEquals(2, result.results.size)
        assertEquals(listOf("First task", "Second task"), adapter.tasks)
    }

    @Test
    fun managerMayAssignSeveralTasksToTheSameRegisteredParticipant() = runBlocking {
        val participant = CouncilParticipantDescriptor(
            "agent", "Agent", CouncilParticipantTransport.ON_DEVICE_LOCAL_MODEL
        )
        val adapter = RecordingAdapter(participant)
        val manager = QueueManager(
            "local",
            listOf(
                LocalCouncilDecision.Delegate(
                    listOf(
                        CouncilAssignment("agent", "First independent task"),
                        CouncilAssignment("agent", "Second independent task")
                    )
                ),
                LocalCouncilDecision.Finish("Both tasks completed")
            )
        )
        val profile = LocalCouncilProfile(
            mode = CouncilControlMode.LOCAL_AUTONOMOUS,
            managerModelId = "local",
            participants = listOf(participant),
            maxManagerTurns = 0,
            maxParallelParticipants = 0
        )
        val result = LocalFirstCouncilOrchestrator(
            manager,
            listOf(adapter),
            CouncilDispatchApproval { _, _, _ -> false }
        ).runManaged(profile, "Run both tasks")

        assertEquals(LocalCouncilExecutionStatus.COMPLETED, result.status)
        assertEquals(2, result.results.size)
        assertEquals(listOf("First independent task", "Second independent task"), adapter.tasks.sorted())
    }

    private class QueueManager(
        modelId: String,
        private val decisions: List<LocalCouncilDecision>,
        executionLocation: LocalModelExecutionLocation = LocalModelExecutionLocation.ON_DEVICE
    ) : LocalCouncilManager {
        override val runtimeInfo = LocalManagerRuntimeInfo(
            runtimeId = "fake-runtime",
            modelId = modelId,
            executionLocation = executionLocation
        )
        val contexts = mutableListOf<LocalCouncilContext>()
        private var index = 0

        override suspend fun decide(context: LocalCouncilContext): LocalCouncilDecision {
            contexts += context
            return decisions.getOrElse(index++) {
                LocalCouncilDecision.Finish("No more decisions")
            }
        }
    }

    private class RecordingAdapter(
        override val descriptor: CouncilParticipantDescriptor
    ) : CouncilParticipantAdapter {
        val tasks = java.util.Collections.synchronizedList(mutableListOf<String>())

        override suspend fun execute(
            assignment: CouncilAssignment,
            previousResults: List<CouncilParticipantResult>
        ): String {
            tasks += assignment.task
            return "Result: ${assignment.task}"
        }
    }
}
