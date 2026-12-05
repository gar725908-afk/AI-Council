package ai.hybrid.commandcenter.mesh

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Local owner's explicit opt-in for holding opaque replicas for trusted peers. */
data class MeshOmniMemPolicy(val enabled: Boolean, val quotaBytes: Long) {
    init { require(quotaBytes >= 0 && quotaBytes <= MAX_QUOTA_BYTES && (!enabled || quotaBytes > 0)) }
    companion object {
        const val MAX_QUOTA_BYTES = 2L * 1024 * 1024 * 1024
        val DISABLED = MeshOmniMemPolicy(false, 0)
    }
}

/** Persisted owner choice. A new install always starts with storage sharing disabled. */
class MeshOmniMemPolicyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("nexus_omnimem_policy", Context.MODE_PRIVATE)

    @Synchronized fun load(): MeshOmniMemPolicy {
        if (!prefs.getBoolean("enabled", false)) return MeshOmniMemPolicy.DISABLED
        val quota = prefs.getLong("quota", 0).coerceIn(1, MeshOmniMemPolicy.MAX_QUOTA_BYTES)
        return MeshOmniMemPolicy(enabled = true, quotaBytes = quota)
    }

    /** Called only by an explicit owner action in Mesh settings. */
    @Synchronized fun set(enabled: Boolean, quotaBytes: Long) {
        require(quotaBytes >= 0 && quotaBytes <= MeshOmniMemPolicy.MAX_QUOTA_BYTES && (!enabled || quotaBytes > 0))
        prefs.edit().putBoolean("enabled", enabled).putLong("quota", quotaBytes).apply()
    }
}

/** Wraps object data keys with a device-local, non-exportable Android Keystore key. */
interface MeshDataKeyProtector {
    fun wrap(objectId: String, dataKey: ByteArray): ByteArray
    fun unwrap(objectId: String, wrapped: ByteArray): ByteArray
}

class AndroidMeshDataKeyProtector(context: Context) : MeshDataKeyProtector {
    @Suppress("unused") private val app = context.applicationContext

    override fun wrap(objectId: String, dataKey: ByteArray): ByteArray = crypt(Cipher.ENCRYPT_MODE, objectId, dataKey, null)
    override fun unwrap(objectId: String, wrapped: ByteArray): ByteArray {
        require(wrapped.size in 29..256) { "Повреждён локальный ключ объекта." }
        val iv = wrapped.copyOfRange(0, 12)
        return crypt(Cipher.DECRYPT_MODE, objectId, wrapped.copyOfRange(12, wrapped.size), iv)
    }

    private fun crypt(mode: Int, id: String, input: ByteArray, iv: ByteArray?): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = key()
        if (mode == Cipher.ENCRYPT_MODE) cipher.init(mode, key) else cipher.init(mode, key, GCMParameterSpec(128, requireNotNull(iv)))
        cipher.updateAAD(("nexus-omnimem-key-v1:" + id).toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(input)
        return if (mode == Cipher.ENCRYPT_MODE) cipher.iv + encrypted else encrypted
    }

    @Synchronized
    private fun key(): SecretKey {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(KEY_ALIAS)) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generator.generateKey()
        }
        return store.getKey(KEY_ALIAS, null) as SecretKey
    }

    companion object { private const val KEY_ALIAS = "nexus-omnimem-local-wrap-v1" }
}

/** Signed, immutable description of encrypted chunks. It contains no decryption key. */
data class MeshOmniMemManifest(
    val objectId: String,
    val ownerFingerprint: String,
    val createdAtMs: Long,
    val contentType: String,
    val plainSize: Long,
    val chunkSize: Int,
    val chunkHashes: List<String>
) {
    fun canonicalBytes(): ByteArray = buildString {
        append('{').append("\"schema\":").append(SCHEMA).append(',')
        append("\"id\":").append(JSONObject.quote(objectId)).append(',')
        append("\"owner\":").append(JSONObject.quote(ownerFingerprint)).append(',')
        append("\"created\":").append(createdAtMs).append(',')
        append("\"type\":").append(JSONObject.quote(contentType)).append(',')
        append("\"size\":").append(plainSize).append(',')
        append("\"chunkSize\":").append(chunkSize).append(',')
        append("\"chunks\":[").append(chunkHashes.joinToString(",") { JSONObject.quote(it) }).append("]}")
    }.toByteArray(Charsets.UTF_8)

    fun toJson(signature: ByteArray): JSONObject = JSONObject(String(canonicalBytes(), Charsets.UTF_8))
        .put("signature", Base64.getEncoder().encodeToString(signature))

    fun verify(owner: X509Certificate, signature: ByteArray): Boolean {
        if (MeshFingerprint.of(owner) != ownerFingerprint) return false
        return runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(owner.publicKey); update(canonicalBytes()); verify(signature)
            }
        }.getOrDefault(false)
    }

    companion object {
        const val SCHEMA = 1
        const val CHUNK_BYTES = 32 * 1024
        const val MAX_OBJECT_BYTES = 64L * 1024 * 1024
        const val MAX_CHUNKS = 2_048

        fun parse(json: JSONObject): Pair<MeshOmniMemManifest, ByteArray> {
            require(json.toString().length <= 180_000) { "Манифест OMNIMEM слишком большой." }
            require(json.optInt("schema", -1) == SCHEMA) { "Неизвестная схема OMNIMEM." }
            val chunks = json.optJSONArray("chunks") ?: throw IllegalArgumentException("Нет списка чанков OMNIMEM.")
            require(chunks.length() in 1..MAX_CHUNKS)
            val manifest = MeshOmniMemManifest(
                objectId = json.getString("id"), ownerFingerprint = json.getString("owner"),
                createdAtMs = json.getLong("created"), contentType = json.getString("type"),
                plainSize = json.getLong("size"), chunkSize = json.getInt("chunkSize"),
                chunkHashes = (0 until chunks.length()).map { chunks.getString(it) }
            )
            require(manifest.objectId.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")))
            require(manifest.ownerFingerprint.matches(Regex("[0-9a-f]{64}")))
            require(manifest.plainSize in 0..MAX_OBJECT_BYTES)
            require(manifest.contentType.length in 1..120 && manifest.contentType.none { Character.isISOControl(it) })
            require(manifest.chunkSize == CHUNK_BYTES)
            val expectedCount = maxOf(1, ((manifest.plainSize + manifest.chunkSize - 1) / manifest.chunkSize).toInt())
            require(manifest.chunkHashes.size == expectedCount)
            require(manifest.chunkHashes.all { it.matches(Regex("[0-9a-f]{64}")) })
            val signature = Base64.getDecoder().decode(json.getString("signature"))
            require(signature.size in 64..80)
            return manifest to signature
        }
    }
}

data class MeshOmniMemObject(val manifest: MeshOmniMemManifest, val signature: ByteArray, val complete: Boolean)
data class MeshOmniMemReplicaResult(
    val ok: Boolean,
    val objectId: String,
    val chunksSent: Int,
    val error: String?,
    val millis: Long,
    val queued: Boolean = false
)
data class MeshOmniMemRecoveryResult(val ok: Boolean, val objectId: String, val chunksRestored: Int, val error: String?, val millis: Long)

/** Durable retry metadata contains no object bytes, content key, or private key. */
data class MeshOmniMemTransferRequest(val peerFingerprint: String, val objectId: String, val queuedAtMs: Long) {
    init {
        require(peerFingerprint.matches(Regex("[0-9a-f]{64}")))
        require(objectId.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")))
        require(queuedAtMs > 0)
    }
}

object MeshOmniMemTransferCodec {
    const val MAX_QUEUE_ENTRIES = 128

    fun encode(transfers: List<MeshOmniMemTransferRequest>): String = JSONArray().also { array ->
        transfers.forEach { request ->
            array.put(JSONObject().put("peer", request.peerFingerprint).put("object", request.objectId).put("queued", request.queuedAtMs))
        }
    }.toString()

    fun decode(raw: String?): List<MeshOmniMemTransferRequest> = runCatching {
        val array = JSONArray(raw ?: "[]")
        (0 until array.length()).mapNotNull { index ->
            runCatching {
                val value = array.getJSONObject(index)
                MeshOmniMemTransferRequest(value.getString("peer"), value.getString("object"), value.getLong("queued"))
            }.getOrNull()
        }.distinctBy { it.peerFingerprint to it.objectId }.takeLast(MAX_QUEUE_ENTRIES)
    }.getOrDefault(emptyList())
}

/**
 * Content-addressed chunk vault. Plaintext is encrypted before it reaches disk;
 * replicas contain only signed metadata and AES-GCM ciphertext. Key envelopes
 * remain local, wrapped by Android Keystore, and are never included in a replica.
 */
class MeshOmniMemFileStore(
    private val root: File,
    private val localFingerprint: String,
    private val keyProtector: MeshDataKeyProtector,
    private val quotaBytes: () -> Long
) {
    private val objectsDir = File(root, "objects")
    private val chunksDir = File(root, "chunks")
    private val random = SecureRandom()

    init { objectsDir.mkdirs(); chunksDir.mkdirs() }

    @Synchronized
    fun put(owner: MeshIdentity, plain: ByteArray, contentType: String = "application/octet-stream", nowMs: Long = System.currentTimeMillis()): MeshOmniMemManifest {
        require(owner.fingerprint == localFingerprint) { "Локальный vault принимает новые объекты только от этого узла." }
        require(plain.size.toLong() <= MeshOmniMemManifest.MAX_OBJECT_BYTES) { "Файл превышает лимит OMNIMEM (64 MiB)." }
        require(contentType.length in 1..120 && contentType.none { it.isISOControl() })
        val id = UUID.randomUUID().toString()
        val dataKey = ByteArray(32).also(random::nextBytes)
        val staged = ArrayList<Pair<String, ByteArray>>()
        try {
            val count = maxOf(1, (plain.size + MeshOmniMemManifest.CHUNK_BYTES - 1) / MeshOmniMemManifest.CHUNK_BYTES)
            for (index in 0 until count) {
                val start = index * MeshOmniMemManifest.CHUNK_BYTES
                val end = minOf(plain.size, start + MeshOmniMemManifest.CHUNK_BYTES)
                val clear = plain.copyOfRange(start, end)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dataKey, "AES"))
                cipher.updateAAD(chunkAad(id, index))
                val encrypted = cipher.iv + cipher.doFinal(clear)
                staged += sha256(encrypted) to encrypted
            }
            val manifest = MeshOmniMemManifest(
                id, localFingerprint, nowMs, contentType, plain.size.toLong(), MeshOmniMemManifest.CHUNK_BYTES, staged.map { it.first }
            )
            val signature = owner.sign(manifest.canonicalBytes())
            val wrappedKey = keyProtector.wrap(id, dataKey)
            reserveAndWrite(MeshOmniMemObject(manifest, signature, complete = false), wrappedKey, staged)
            return manifest
        } finally { dataKey.fill(0); staged.forEach { it.second.fill(0) } }
    }

    @Synchronized
    fun read(objectId: String, owner: X509Certificate): ByteArray {
        val entry = load(objectId) ?: throw IllegalArgumentException("Объект OMNIMEM не найден.")
        require(entry.complete && entry.manifest.ownerFingerprint == localFingerprint) { "Нет полной локальной копии ключа и объекта." }
        require(entry.manifest.verify(owner, entry.signature)) { "Подпись манифеста OMNIMEM недействительна." }
        val wrapped = entry.wrappedKey ?: throw IllegalStateException("Локальный ключ объекта отсутствует.")
        val key = keyProtector.unwrap(objectId, wrapped)
        try {
            val out = ByteArrayOutputStream(entry.manifest.plainSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            entry.manifest.chunkHashes.forEachIndexed { index, hash ->
                val encrypted = chunkFile(hash).readBytes()
                require(sha256(encrypted) == hash) { "Контрольная сумма чанка OMNIMEM не совпала." }
                require(encrypted.size >= 28) { "Зашифрованный чанк OMNIMEM обрезан." }
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
                cipher.updateAAD(chunkAad(objectId, index))
                out.write(cipher.doFinal(encrypted.copyOfRange(12, encrypted.size)))
            }
            return out.toByteArray().also { require(it.size.toLong() == entry.manifest.plainSize) }
        } finally { key.fill(0) }
    }

    /** Stores a verified owner's replica without any decryption key. Consent/quota are checked by caller per request. */
    @Synchronized
    fun importReplica(
        manifest: MeshOmniMemManifest,
        signature: ByteArray,
        owner: X509Certificate,
        index: Int,
        encryptedChunk: ByteArray,
        policy: MeshOmniMemPolicy
    ) {
        beginReplica(manifest, signature, owner, policy)
        putReplicaChunk(manifest.objectId, owner, index, encryptedChunk, policy)
    }

    @Synchronized
    fun beginReplica(manifest: MeshOmniMemManifest, signature: ByteArray, owner: X509Certificate, policy: MeshOmniMemPolicy) {
        require(policy.enabled && policy.quotaBytes > 0) { "Владелец узла не разрешил OMNIMEM." }
        require(manifest.verify(owner, signature)) { "Подпись владельца OMNIMEM недействительна." }
        val old = load(manifest.objectId)
        require(old == null || (old.manifest.canonicalBytes().contentEquals(manifest.canonicalBytes()) && old.signature.contentEquals(signature))) {
            "ID объекта OMNIMEM уже связан с другим манифестом."
        }
        val metaReserve = if (old == null) manifest.canonicalBytes().size + signature.size + 512L else 0L
        val fullReplicaEstimate = manifest.plainSize + 28L * manifest.chunkHashes.size + metaReserve
        require(fullReplicaEstimate <= policy.quotaBytes) { "Объект превышает выделенную квоту OMNIMEM." }
        require(usedBytes() + metaReserve <= policy.quotaBytes) { "Квота OMNIMEM исчерпана." }
        writeObject(manifest, signature, old?.wrappedKey, complete = old?.complete == true)
    }

    @Synchronized
    fun putReplicaChunk(objectId: String, owner: X509Certificate, index: Int, encryptedChunk: ByteArray, policy: MeshOmniMemPolicy) {
        require(policy.enabled && policy.quotaBytes > 0) { "Владелец узла не разрешил OMNIMEM." }
        val old = load(objectId) ?: throw IllegalArgumentException("Сначала передайте подписанный manifest OMNIMEM.")
        val manifest = old.manifest
        require(manifest.verify(owner, old.signature)) { "Подпись владельца OMNIMEM недействительна." }
        require(index in manifest.chunkHashes.indices && encryptedChunk.size <= manifest.chunkSize + 28)
        require(sha256(encryptedChunk) == manifest.chunkHashes[index]) { "Чанк не соответствует подписанному манифесту." }
        val missingFutureBytes = manifest.chunkHashes.indices.filter { it != index && !chunkFile(manifest.chunkHashes[it]).exists() }
            .sumOf { chunkPlainLength(manifest, it) + 28L }
        val thisChunkDelta = if (chunkFile(manifest.chunkHashes[index]).exists()) 0L else encryptedChunk.size.toLong()
        val eventualUsage = usedBytes() + missingFutureBytes + thisChunkDelta
        require(eventualUsage <= policy.quotaBytes) { "Квота OMNIMEM исчерпана." }
        writeChunk(manifest.chunkHashes[index], encryptedChunk)
        writeObject(manifest, old.signature, wrappedKey = old.wrappedKey, complete = allChunksPresent(manifest))
    }

    @Synchronized
    fun encryptedChunk(objectId: String, index: Int): ByteArray {
        val entry = load(objectId) ?: throw IllegalArgumentException("Объект OMNIMEM не найден.")
        require(entry.complete && index in entry.manifest.chunkHashes.indices) { "Запрошенный чанк OMNIMEM недоступен." }
        return chunkFile(entry.manifest.chunkHashes[index]).readBytes()
            .also { require(sha256(it) == entry.manifest.chunkHashes[index]) { "Повреждённый чанк OMNIMEM." } }
    }

    /** Owner metadata and its device-local wrapped key remain available while individual chunks are missing. */
    @Synchronized
    fun ownedObjectForRecovery(objectId: String, owner: X509Certificate): MeshOmniMemObject? = load(objectId)?.also {
        require(it.manifest.ownerFingerprint == localFingerprint && it.wrappedKey != null) { "Восстанавливать можно только собственный объект с локальным ключом." }
        require(it.manifest.verify(owner, it.signature)) { "Подпись локального манифеста OMNIMEM недействительна." }
    }?.publicObject()

    @Synchronized
    fun missingOwnedChunkIndices(objectId: String, owner: X509Certificate): List<Int> {
        val entry = load(objectId) ?: throw IllegalArgumentException("Объект OMNIMEM не найден.")
        require(entry.manifest.ownerFingerprint == localFingerprint && entry.wrappedKey != null) { "Восстанавливать можно только собственный объект с локальным ключом." }
        require(entry.manifest.verify(owner, entry.signature)) { "Подпись локального манифеста OMNIMEM недействительна." }
        return entry.manifest.chunkHashes.indices.filterNot { index -> hasVerifiedChunk(entry.manifest, index) }
    }

    /** A replica only serves complete ciphertext to the identity that signed its manifest. */
    @Synchronized
    fun replicaForOwner(objectId: String, requesterFingerprint: String): MeshOmniMemObject? = load(objectId)?.takeIf {
        it.complete && it.wrappedKey == null && it.manifest.ownerFingerprint == requesterFingerprint
    }?.publicObject()

    /** Stores a recovered ciphertext chunk after checking both the owner signature and signed digest. */
    @Synchronized
    fun restoreOwnedChunk(objectId: String, owner: X509Certificate, index: Int, encryptedChunk: ByteArray) {
        val entry = load(objectId) ?: throw IllegalArgumentException("Объект OMNIMEM не найден.")
        require(entry.manifest.ownerFingerprint == localFingerprint && entry.wrappedKey != null) { "Восстанавливать можно только собственный объект с локальным ключом." }
        require(entry.manifest.verify(owner, entry.signature)) { "Подпись локального манифеста OMNIMEM недействительна." }
        require(index in entry.manifest.chunkHashes.indices && encryptedChunk.size <= entry.manifest.chunkSize + 28)
        require(sha256(encryptedChunk) == entry.manifest.chunkHashes[index]) { "Восстановленный чанк не соответствует подписанному манифесту." }
        val target = chunkFile(entry.manifest.chunkHashes[index])
        val additionalBytes = if (target.isFile) 0L else encryptedChunk.size.toLong()
        require(usedBytes() + additionalBytes <= quotaBytes()) { "Локальная квота OMNIMEM не позволяет восстановить чанк." }
        writeChunk(entry.manifest.chunkHashes[index], encryptedChunk)
        writeObject(entry.manifest, entry.signature, entry.wrappedKey, complete = allChunksPresent(entry.manifest))
    }

    @Synchronized
    fun objectForReplication(objectId: String): MeshOmniMemObject? = load(objectId)?.takeIf { it.complete }?.let {
        require(it.manifest.ownerFingerprint == localFingerprint && it.wrappedKey != null) { "Разрешена репликация только принадлежащего этому узлу объекта." }
        it.publicObject()
    }

    @Synchronized
    fun deleteOwned(owner: MeshIdentity, objectId: String): Boolean {
        require(owner.fingerprint == localFingerprint)
        val entry = load(objectId) ?: return false
        require(entry.manifest.ownerFingerprint == localFingerprint && entry.wrappedKey != null) { "Удалять можно только свой исходный объект." }
        objectFile(objectId).delete()
        collectUnreferencedChunks()
        return true
    }

    @Synchronized
    fun deleteReplica(ownerFingerprint: String, objectId: String): Boolean {
        val entry = load(objectId) ?: return false
        require(entry.manifest.ownerFingerprint == ownerFingerprint && entry.wrappedKey == null) { "Реплика удаляется только по запросу её подписавшего владельца." }
        objectFile(objectId).delete()
        collectUnreferencedChunks()
        return true
    }

    @Synchronized
    fun list(): List<MeshOmniMemObject> = objectsDir.listFiles { f -> f.isFile && f.extension == "json" }
        .orEmpty().mapNotNull { load(it.nameWithoutExtension)?.publicObject() }.sortedBy { it.manifest.createdAtMs }

    @Synchronized
    fun usedBytes(): Long = (objectsDir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L) +
        (chunksDir.walkTopDown().filter { it.isFile }.sumOf { it.length() })

    private data class Entry(val manifest: MeshOmniMemManifest, val signature: ByteArray, val wrappedKey: ByteArray?, val complete: Boolean) {
        fun publicObject() = MeshOmniMemObject(manifest, signature, complete)
    }

    private fun reserveAndWrite(entry: MeshOmniMemObject, wrappedKey: ByteArray, chunks: List<Pair<String, ByteArray>>) {
        val additional = chunks.filterNot { chunkFile(it.first).exists() }.sumOf { it.second.size.toLong() } + wrappedKey.size + entry.manifest.canonicalBytes().size + entry.signature.size + 512
        require(additional <= quotaBytes()) { "Объект не помещается в квоту OMNIMEM." }
        require(usedBytes() + additional <= quotaBytes()) { "Квота OMNIMEM исчерпана." }
        chunks.forEach { (hash, bytes) -> writeChunk(hash, bytes) }
        writeObject(entry.manifest, entry.signature, wrappedKey, complete = true)
    }

    private fun writeChunk(hash: String, bytes: ByteArray) {
        val file = chunkFile(hash)
        if (file.exists()) {
            if (runCatching { sha256(file.readBytes()) == hash }.getOrDefault(false)) return
        }
        file.parentFile?.mkdirs()
        atomicWrite(file, bytes)
    }

    private fun writeObject(manifest: MeshOmniMemManifest, signature: ByteArray, wrappedKey: ByteArray?, complete: Boolean) {
        val json = JSONObject().put("manifest", JSONObject(String(manifest.canonicalBytes(), Charsets.UTF_8)))
            .put("signature", Base64.getEncoder().encodeToString(signature)).put("complete", complete)
        if (wrappedKey != null) json.put("wrappedKey", Base64.getEncoder().encodeToString(wrappedKey))
        atomicWrite(objectFile(manifest.objectId), json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun load(id: String): Entry? {
        if (!id.matches(Regex("[0-9a-f-]{36}"))) return null
        val file = objectFile(id)
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val unsigned = json.getJSONObject("manifest")
            val signature = Base64.getDecoder().decode(json.getString("signature"))
            val signed = JSONObject(unsigned.toString()).put("signature", Base64.getEncoder().encodeToString(signature))
            val (manifest, _) = MeshOmniMemManifest.parse(signed)
            require(manifest.objectId == id)
            val complete = json.optBoolean("complete") && allChunksPresent(manifest)
            Entry(manifest, signature, json.optString("wrappedKey").takeIf { it.isNotBlank() }?.let { Base64.getDecoder().decode(it) }, complete)
        }.getOrNull()
    }

    private fun allChunksPresent(manifest: MeshOmniMemManifest): Boolean = manifest.chunkHashes.all { hash ->
        val file = chunkFile(hash)
        file.isFile && runCatching { sha256(file.readBytes()) == hash }.getOrDefault(false)
    }

    private fun hasVerifiedChunk(manifest: MeshOmniMemManifest, index: Int): Boolean =
        chunkFile(manifest.chunkHashes[index]).let { file ->
            file.isFile && runCatching { sha256(file.readBytes()) == manifest.chunkHashes[index] }.getOrDefault(false)
        }

    private fun collectUnreferencedChunks() {
        val referenced = objectsDir.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty()
            .mapNotNull { load(it.nameWithoutExtension) }.flatMap { it.manifest.chunkHashes }.toSet()
        chunksDir.walkTopDown().filter { it.isFile && it.name !in referenced }.forEach { it.delete() }
        chunksDir.walkTopDown().filter { it.isDirectory && it != chunksDir }.sortedByDescending { it.path.length }.forEach { if (it.list().isNullOrEmpty()) it.delete() }
    }

    private fun objectFile(id: String) = File(objectsDir, "$id.json")
    private fun chunkFile(hash: String) = File(File(chunksDir, hash.take(2)), hash)

    private fun chunkPlainLength(manifest: MeshOmniMemManifest, index: Int): Long =
        if (manifest.plainSize == 0L) 0L else minOf(manifest.chunkSize.toLong(), manifest.plainSize - index.toLong() * manifest.chunkSize)

    private fun atomicWrite(file: File, data: ByteArray) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { it.write(data); it.fd.sync() }
        if (!temp.renameTo(file)) {
            if (!file.exists() || !file.delete() || !temp.renameTo(file)) {
                temp.delete()
                throw java.io.IOException("Не удалось записать объект OMNIMEM атомарно.")
            }
        }
    }

    private fun chunkAad(id: String, index: Int) = "nexus-omnimem-v1:$id:$index".toByteArray(Charsets.UTF_8)

    companion object {
        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
