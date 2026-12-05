package ai.hybrid.commandcenter.mesh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MeshOmniMemTest {
    private class TestProtector(key: ByteArray = ByteArray(32).also(SecureRandom()::nextBytes)) : MeshDataKeyProtector {
        private val localKey = key.copyOf()
        override fun wrap(objectId: String, dataKey: ByteArray): ByteArray = crypt(Cipher.ENCRYPT_MODE, objectId, dataKey, null)
        override fun unwrap(objectId: String, wrapped: ByteArray): ByteArray = crypt(
            Cipher.DECRYPT_MODE, objectId, wrapped.copyOfRange(12, wrapped.size), wrapped.copyOfRange(0, 12)
        )
        private fun crypt(mode: Int, id: String, input: ByteArray, iv: ByteArray?): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val key = SecretKeySpec(localKey, "AES")
            if (mode == Cipher.ENCRYPT_MODE) cipher.init(mode, key) else cipher.init(mode, key, GCMParameterSpec(128, requireNotNull(iv)))
            cipher.updateAAD(("test-omnimem-v1:" + id).toByteArray(Charsets.UTF_8))
            val encrypted = cipher.doFinal(input)
            return if (mode == Cipher.ENCRYPT_MODE) cipher.iv + encrypted else encrypted
        }
    }

    private fun tempDir(): File = Files.createTempDirectory("nexus-omnimem-").toFile()

    @Test
    fun localObjectIsChunkedEncryptedSignedAndSurvivesRestart() {
        val owner = SoftwareIdentity.generate("OMNIMEM owner")
        val root = tempDir()
        val protector = TestProtector()
        val store = MeshOmniMemFileStore(root, owner.fingerprint, protector) { 2L * 1024 * 1024 }
        val clear = ByteArray(MeshOmniMemManifest.CHUNK_BYTES * 2 + 137) { (it * 31).toByte() }
        val marker = "OMNIMEM-PLAINTEXT-MUST-NEVER-REACH-DISK".toByteArray()
        marker.copyInto(clear)

        val manifest = store.put(owner, clear, "application/x-nexus-test", nowMs = 60_000)
        val persisted = store.objectForReplication(manifest.objectId)

        assertNotNull(persisted)
        assertTrue(persisted!!.complete)
        assertTrue(manifest.verify(owner.certificate, persisted.signature))
        val ciphertext = manifest.chunkHashes.indices.map { store.encryptedChunk(manifest.objectId, it) }
        assertEquals(3, ciphertext.size)
        ciphertext.forEachIndexed { index, bytes -> assertEquals(manifest.chunkHashes[index], MeshOmniMemFileStore.sha256(bytes)) }
        val files = root.walkTopDown().filter { it.isFile }.toList()
        val diskSnapshot = files.joinToString("") { String(it.readBytes(), Charsets.ISO_8859_1) }
        assertFalse(diskSnapshot.contains(String(marker, Charsets.ISO_8859_1)))

        val reopened = MeshOmniMemFileStore(root, owner.fingerprint, protector) { 2L * 1024 * 1024 }
        assertArrayEquals(clear, reopened.read(manifest.objectId, owner.certificate))
    }

    @Test
    fun replicaStoresOnlyOpaqueCiphertextAndNeedsExplicitStorageConsent() {
        val owner = SoftwareIdentity.generate("Owner")
        val replicaIdentity = SoftwareIdentity.generate("Replica")
        val ownerStore = MeshOmniMemFileStore(tempDir(), owner.fingerprint, TestProtector()) { 2L * 1024 * 1024 }
        val clear = "Never store this plaintext on a peer".toByteArray()
        val manifest = ownerStore.put(owner, clear, "text/plain")
        val replica = MeshOmniMemFileStore(tempDir(), replicaIdentity.fingerprint, TestProtector()) { 2L * 1024 * 1024 }
        val owned = ownerStore.objectForReplication(manifest.objectId)!!
        val chunk = ownerStore.encryptedChunk(manifest.objectId, 0)

        runCatching { replica.importReplica(manifest, owned.signature, owner.certificate, 0, chunk, MeshOmniMemPolicy.DISABLED) }
            .onSuccess { throw AssertionError("replica accepted data without the owner's explicit storage consent") }
        replica.importReplica(manifest, owned.signature, owner.certificate, 0, chunk, MeshOmniMemPolicy(true, 64 * 1024))

        val replicated = replica.list().single()
        assertTrue(replicated.complete)
        assertEquals(owner.fingerprint, replicated.manifest.ownerFingerprint)
        assertEquals(manifest.chunkHashes.single(), MeshOmniMemFileStore.sha256(replica.encryptedChunk(manifest.objectId, 0)))
        runCatching { replica.read(manifest.objectId, owner.certificate) }
            .onSuccess { throw AssertionError("replica unexpectedly acquired the owner's decryption key") }
    }

    @Test
    fun rejectsWrongSignerTamperedChunkAndOverQuotaReplica() {
        val owner = SoftwareIdentity.generate("Owner")
        val other = SoftwareIdentity.generate("Other")
        val store = MeshOmniMemFileStore(tempDir(), owner.fingerprint, TestProtector()) { 2L * 1024 * 1024 }
        val data = ByteArray(1_000) { 7 }
        val manifest = store.put(owner, data)
        val signed = store.objectForReplication(manifest.objectId)!!
        val replica = MeshOmniMemFileStore(tempDir(), other.fingerprint, TestProtector()) { 2L * 1024 * 1024 }
        val encrypted = store.encryptedChunk(manifest.objectId, 0)

        assertFalse(manifest.verify(other.certificate, signed.signature))
        runCatching { replica.importReplica(manifest, signed.signature, other.certificate, 0, encrypted, MeshOmniMemPolicy(true, 64 * 1024)) }
            .onSuccess { throw AssertionError("replica accepted the wrong owner certificate") }
        runCatching { replica.importReplica(manifest, signed.signature, owner.certificate, 0, encrypted + byteArrayOf(1), MeshOmniMemPolicy(true, 64 * 1024)) }
            .onSuccess { throw AssertionError("replica accepted a chunk whose hash does not match the manifest") }
        runCatching { replica.importReplica(manifest, signed.signature, owner.certificate, 0, encrypted, MeshOmniMemPolicy(true, 512)) }
            .onSuccess { throw AssertionError("replica accepted an object larger than its storage quota") }
    }

    @Test
    fun ownerCanRepairMissingCiphertextButRejectsUnlistedBytes() {
        val owner = SoftwareIdentity.generate("Owner")
        val root = tempDir()
        val store = MeshOmniMemFileStore(root, owner.fingerprint, TestProtector()) { 128 * 1024L }
        val clear = ByteArray(MeshOmniMemManifest.CHUNK_BYTES + 19) { (it * 13).toByte() }
        val manifest = store.put(owner, clear)
        val originalChunks = manifest.chunkHashes.indices.map { store.encryptedChunk(manifest.objectId, it) }
        val secondHash = manifest.chunkHashes[1]
        val missing = File(File(root, "chunks/${secondHash.take(2)}"), secondHash)
        assertTrue(missing.delete())
        assertEquals(listOf(1), store.missingOwnedChunkIndices(manifest.objectId, owner.certificate))

        runCatching { store.restoreOwnedChunk(manifest.objectId, owner.certificate, 1, ByteArray(32)) }
            .onSuccess { throw AssertionError("owner vault accepted a chunk absent from its signed hash list") }
        val signed = store.ownedObjectForRecovery(manifest.objectId, owner.certificate)!!
        assertTrue(signed.manifest.verify(owner.certificate, signed.signature))
        store.restoreOwnedChunk(manifest.objectId, owner.certificate, 1, originalChunks[1])
        assertTrue(store.list().single().complete)
        assertArrayEquals(clear, store.read(manifest.objectId, owner.certificate))
    }

    @Test
    fun ownerDeletionRemovesManifestAndGarbageCollectsChunks() {
        val owner = SoftwareIdentity.generate("Owner")
        val store = MeshOmniMemFileStore(tempDir(), owner.fingerprint, TestProtector()) { 128 * 1024L }
        val objectA = store.put(owner, "same encrypted payload".toByteArray())
        val objectB = store.put(owner, "same encrypted payload".toByteArray())

        assertTrue(store.deleteOwned(owner, objectA.objectId))
        assertEquals(listOf(objectB.objectId), store.list().map { it.manifest.objectId })
        assertTrue(store.deleteOwned(owner, objectB.objectId))
        assertTrue(store.list().isEmpty())
        assertEquals(0, store.usedBytes())
    }
}

internal class MeshOmniMemTestKeyProtector(key: ByteArray = ByteArray(32).also(SecureRandom()::nextBytes)) : MeshDataKeyProtector {
    private val localKey = key.copyOf()
    override fun wrap(objectId: String, dataKey: ByteArray): ByteArray = crypt(Cipher.ENCRYPT_MODE, objectId, dataKey, null)
    override fun unwrap(objectId: String, wrapped: ByteArray): ByteArray = crypt(
        Cipher.DECRYPT_MODE, objectId, wrapped.copyOfRange(12, wrapped.size), wrapped.copyOfRange(0, 12)
    )
    private fun crypt(mode: Int, id: String, input: ByteArray, iv: ByteArray?): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = SecretKeySpec(localKey, "AES")
        if (mode == Cipher.ENCRYPT_MODE) cipher.init(mode, key) else cipher.init(mode, key, GCMParameterSpec(128, requireNotNull(iv)))
        cipher.updateAAD(("mesh-omnimem-test:" + id).toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(input)
        return if (mode == Cipher.ENCRYPT_MODE) cipher.iv + encrypted else encrypted
    }
}
