package ai.hybrid.commandcenter.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MeshCapabilityManifestTest {
    @Test
    fun signedManifestBindsIdentityConsentLimitsAndOperations() {
        val identity = SoftwareIdentity.generate("Phone A")
        val consented = MeshPolicy.of(MeshProfile.BALANCED).copy(consentVersion = MeshPolicy.CONSENT_VERSION)
        val signed = MeshCapabilityManifest.issue(identity, consented, 1_000_000)

        val verified = MeshCapabilityManifest.verify(signed.manifest.toJson(), signed.signature, identity.certificate, 1_000_001)
        assertEquals(identity.fingerprint, verified!!.fingerprint)
        assertEquals(identity.deviceId, verified.nodeId)
        assertEquals(MeshProtocol.VERSION, verified.protocolVersion)
        assertEquals(1, verified.consentRevision)
        assertEquals(setOf("compute", "node_api"), verified.services)
        assertEquals(MeshOp.DEFAULT_GRANTS, verified.operations)
        assertEquals(2, verified.maxConcurrent)
    }

    @Test
    fun alteredManifestExpiredManifestAndWrongSigningKeyAreRejected() {
        val owner = SoftwareIdentity.generate("Owner")
        val other = SoftwareIdentity.generate("Other")
        val consented = MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION)
        val signed = MeshCapabilityManifest.issue(owner, consented, 1_000_000)

        val altered = signed.manifest.toJson().put("maxConcurrent", 1)
        expectInvalid { MeshCapabilityManifest.verify(altered, signed.signature, owner.certificate, 1_000_001) }
        expectInvalid { MeshCapabilityManifest.verify(signed.manifest.toJson(), signed.signature, other.certificate, 1_000_001) }
        expectInvalid {
            MeshCapabilityManifest.verify(
                signed.manifest.toJson(), signed.signature, owner.certificate,
                signed.manifest.expiresAtMs + 1
            )
        }
    }

    @Test
    fun aProfileWithoutCurrentOwnerConsentPublishesNoComputeCapability() {
        val identity = SoftwareIdentity.generate()
        val policy = MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = 0)
        val signed = MeshCapabilityManifest.issue(identity, policy, 1_000_000)

        val verified = MeshCapabilityManifest.verify(signed.manifest.toJson(), signed.signature, identity.certificate, 1_000_001)
        assertEquals(setOf("node_api"), verified!!.services)
        assertEquals(setOf(MeshOp.NODE_STATUS), verified.operations)
        assertEquals(0, verified.maxConcurrent)
        assertTrue(policy.evaluate(MeshOp.INFERENCE_RUN, 10, MeshPolicy.DeviceState(80, true, true, 0, 0)) is MeshPolicy.Verdict.Deny)
    }

    @Test
    fun storageCapabilityIsSignedOnlyWithExplicitOwnerOptInAndQuota() {
        val identity = SoftwareIdentity.generate("Storage owner")
        val compute = MeshPolicy.of(MeshProfile.OFF)
        val optedIn = MeshOmniMemPolicy(enabled = true, quotaBytes = 256L * 1024 * 1024)
        val signed = MeshCapabilityManifest.issue(identity, compute, 1_000_000, optedIn)
        val verified = MeshCapabilityManifest.verify(signed.manifest.toJson(), signed.signature, identity.certificate, 1_000_001)
        assertEquals(setOf("node_api", "storage"), verified!!.services)
        assertEquals(optedIn.quotaBytes, verified.storageQuotaBytes)

        val altered = signed.manifest.copy(storageQuotaBytes = 0)
        expectInvalid { MeshCapabilityManifest.verify(altered.toJson(), signed.signature, identity.certificate, 1_000_001) }
        val disabled = MeshCapabilityManifest.issue(identity, compute, 1_000_000)
        assertFalse(disabled.manifest.services.contains("storage"))
        assertEquals(0, disabled.manifest.storageQuotaBytes)
    }

    @Test
    fun absentExtensionIsDistinguishedFromAnInvalidSignature() {
        val identity = SoftwareIdentity.generate()
        assertNull(MeshCapabilityManifest.verify(null, null, identity.certificate, 1_000_000))
        expectInvalid { MeshCapabilityManifest.verify(null, "invalid", identity.certificate, 1_000_000) }
    }

    @Test
    fun essRejectsExpiredUnconsentedUnderProvisionedAndOverheatedExecutors() {
        val identity = SoftwareIdentity.generate()
        val signed = MeshCapabilityManifest.issue(
            identity, MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION), 1_000_000
        )
        val base = SessionInfo(
            fingerprint = identity.fingerprint, deviceId = identity.deviceId, name = "test", address = "127.0.0.1:1",
            outgoing = true, tls = "TLSv1.3", since = 0, capabilities = org.json.JSONObject()
                .put("cores", 8).put("ramFreeMb", 4_096).put("battery", 80).put("charging", true).put("thermal", 0)
                .put("onWifi", true).put("acceptsTasks", true).put("profile", MeshProfile.PERFORMANCE.name)
                .put("runningTasks", 0).put("core", "model"),
            manifest = signed.manifest
        )
        assertEquals(identity.fingerprint, MeshEss.select(listOf(base), MeshOp.INFERENCE_RUN, 10, 1_000_001)?.fingerprint)
        assertNull(MeshEss.select(listOf(base.copy(manifest = base.manifest!!.copy(expiresAtMs = 1_000_000))), MeshOp.INFERENCE_RUN, 10, 1_000_001))
        assertNull(MeshEss.select(listOf(base.copy(manifest = base.manifest!!.copy(consentRevision = 0))), MeshOp.INFERENCE_RUN, 10, 1_000_001))
        assertNull(MeshEss.select(listOf(base.copy(capabilities = base.capabilities!!.put("thermal", 3))), MeshOp.INFERENCE_RUN, 10, 1_000_001))
        assertNull(MeshEss.select(listOf(base.copy(capabilities = base.capabilities!!.put("ramFreeMb", 128))), MeshOp.INFERENCE_RUN, 10, 1_000_001))
    }

    private fun expectInvalid(block: () -> Unit) {
        try {
            block()
            fail("Invalid manifest was accepted")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
