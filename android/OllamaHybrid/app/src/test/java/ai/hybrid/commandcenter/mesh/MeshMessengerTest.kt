package ai.hybrid.commandcenter.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class MeshMessengerTest {
    @Test
    fun messageIsRecipientEncryptedAndOnlyTheIntendedIdentityCanOpenIt() {
        val alice = SoftwareIdentity.generate("Alice")
        val bob = SoftwareIdentity.generate("Bob")
        val plaintext = "Проверяем приватное сообщение NEXUS"
        val envelope = MeshMessageEnvelope.seal(
            alice, bob.fingerprint, bob.messagePublicKey(), MeshMessengerIds.direct(alice.fingerprint, bob.fingerprint),
            null, setOf(alice.fingerprint, bob.fingerprint), plaintext, 1234
        )

        assertFalse(envelope.toJson().toString().contains(plaintext))
        assertEquals(plaintext, envelope.open(bob, alice.certificate, alice.messagePublicKey()))
        assertFalse(runCatching { envelope.open(SoftwareIdentity.generate("Mallory"), alice.certificate, alice.messagePublicKey()) }.isSuccess)
    }

    @Test
    fun signatureDetectsCiphertextChanges() {
        val alice = SoftwareIdentity.generate("Alice")
        val bob = SoftwareIdentity.generate("Bob")
        val envelope = MeshMessageEnvelope.seal(
            alice, bob.fingerprint, bob.messagePublicKey(), MeshMessengerIds.direct(alice.fingerprint, bob.fingerprint),
            null, setOf(alice.fingerprint, bob.fingerprint), "original", 1234
        )

        val changed = envelope.copy(ciphertext = envelope.ciphertext.dropLast(4) + "AAAA")
        assertFalse(runCatching { changed.open(bob, alice.certificate, alice.messagePublicKey()) }.isSuccess)
    }

    @Test
    fun onlyGroupCreatorCanCreateAValidSignedManifest() {
        val alice = SoftwareIdentity.generate("Alice")
        val bob = SoftwareIdentity.generate("Bob")
        val group = MeshGroup.create(alice, "Council", setOf(alice.fingerprint, bob.fingerprint), 1234)

        assertTrue(group.verify(alice.certificate))
        assertFalse(group.verify(bob.certificate))
        assertEquals(group, MeshGroup.parse(group.toJson()))
        assertFalse(group.copy(members = setOf(bob.fingerprint)).verify(alice.certificate))
    }

    @Test
    fun messageAndGroupParsersRejectDuplicateOrIncompleteMembership() {
        val alice = SoftwareIdentity.generate("Alice")
        val bob = SoftwareIdentity.generate("Bob")
        val envelope = MeshMessageEnvelope.seal(
            alice, bob.fingerprint, bob.messagePublicKey(), MeshMessengerIds.direct(alice.fingerprint, bob.fingerprint),
            null, setOf(alice.fingerprint, bob.fingerprint), "hello", 1234
        )
        val duplicateMembers = JSONObject(envelope.toJson().toString())
            .put("members", JSONArray().put(alice.fingerprint).put(alice.fingerprint))
        assertFalse(runCatching { MeshMessageEnvelope.parse(duplicateMembers) }.isSuccess)

        val group = MeshGroup.create(alice, "Council", setOf(alice.fingerprint, bob.fingerprint), 1234)
        val malformedGroup = JSONObject(group.toJson().toString())
            .put("members", JSONArray().put(alice.fingerprint).put(alice.fingerprint))
        assertFalse(runCatching { MeshGroup.parse(malformedGroup) }.isSuccess)
    }
}
