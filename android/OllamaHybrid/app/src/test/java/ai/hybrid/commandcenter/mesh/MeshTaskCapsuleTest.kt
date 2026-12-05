package ai.hybrid.commandcenter.mesh

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshTaskCapsuleTest {
    @Test
    fun capsuleSignatureBindsTypedInputLeaseExecutorAndFence() {
        val requester = SoftwareIdentity.generate("Requester")
        val executor = SoftwareIdentity.generate("Executor")
        val now = 10_000L
        val capsule = MeshTaskCapsule.issue(
            requester, "task-1", executor.fingerprint, MeshOp.INFERENCE_RUN,
            JSONObject().put("prompt", "summarize").put("system", "safe"), now, now + 60_000,
            attempt = 1, maxAttempts = 2, fencingToken = "fence-token-00000001"
        )

        val parsed = MeshTaskCapsule.parse(JSONObject(capsule.toJson().toString()))
        assertTrue(parsed.verify(requester.certificate, executor.fingerprint, now + 1))
        assertFalse(parsed.verify(executor.certificate, executor.fingerprint, now + 1))
        assertFalse(parsed.verify(requester.certificate, "0".repeat(64), now + 1))
        assertFalse(parsed.verify(requester.certificate, executor.fingerprint, now + 60_001))
        assertFalse(parsed.copy(attempt = 2).verify(requester.certificate, executor.fingerprint, now + 1))
    }

    @Test
    fun logicalRequestDigestSurvivesExecutorRetryWhileFenceChanges() {
        val requester = SoftwareIdentity.generate("Requester")
        val firstExecutor = SoftwareIdentity.generate("First executor")
        val secondExecutor = SoftwareIdentity.generate("Second executor")
        val params = JSONObject().put("prompt", "same logical input")
        val first = MeshTaskCapsule.issue(
            requester, "logical-task", firstExecutor.fingerprint, MeshOp.INFERENCE_RUN,
            params, 30_000, 90_000, attempt = 1, maxAttempts = 2, fencingToken = "fence-token-attempt-1"
        )
        val retry = MeshTaskCapsule.issue(
            requester, "logical-task", secondExecutor.fingerprint, MeshOp.INFERENCE_RUN,
            JSONObject(params.toString()), 30_100, 90_100, attempt = 2, maxAttempts = 2, fencingToken = "fence-token-attempt-2"
        )
        assertEquals(first.requestDigest(), retry.requestDigest())
        assertNotEquals(first.fencingToken, retry.fencingToken)
        assertTrue(retry.verify(requester.certificate, secondExecutor.fingerprint, 30_101))
    }

    @Test
    fun signedProgressAndResultAreBoundToCapsuleAndOutputDigest() {
        val requester = SoftwareIdentity.generate("Requester")
        val executor = SoftwareIdentity.generate("Executor")
        val capsule = MeshTaskCapsule.issue(
            requester, "task-2", executor.fingerprint, MeshOp.RUNTIME_BENCHMARK,
            JSONObject(), 20_000, 80_000, attempt = 2, maxAttempts = 3, fencingToken = "fence-token-00000002"
        )
        val checkpoint = MeshTaskCheckpoint.issue(executor, capsule, 1, 21_000, "Подготовка выполнена")
        assertTrue(MeshTaskCheckpoint.parse(checkpoint.toJson()).verify(executor.certificate, capsule))
        assertFalse(checkpoint.copy(note = "Подмена checkpoint").verify(executor.certificate, capsule))

        // A fast status call can finish before the executor's wall clock catches the requester.
        val skewedCheckpoint = MeshTaskCheckpoint.issue(executor, capsule, 2, 19_750, "Проверка состояния")
        assertTrue(skewedCheckpoint.verify(executor.certificate, capsule))

        val output = "benchmark=42"
        val proof = MeshTaskResultProof.issue(executor, capsule, output, 22_000)
        assertTrue(MeshTaskResultProof.parse(proof.toJson()).verify(executor.certificate, capsule, output))
        val skewedProof = MeshTaskResultProof.issue(executor, capsule, "status", 19_750)
        assertTrue(skewedProof.verify(executor.certificate, capsule, "status"))
        runCatching {
            MeshTaskResultProof.issue(executor, capsule, "too far before issue", capsule.issuedAtMs - MeshTaskCapsule.CLOCK_SKEW_TOLERANCE_MS - 1)
        }.onSuccess { throw AssertionError("result proof accepted an executor timestamp outside the clock-skew bound") }
        assertFalse(proof.verify(executor.certificate, capsule, output + "-changed"))
        assertFalse(proof.verify(requester.certificate, capsule, output))
    }
}
