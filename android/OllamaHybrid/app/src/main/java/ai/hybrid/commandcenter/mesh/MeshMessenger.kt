package ai.hybrid.commandcenter.mesh

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.PublicKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A recipient-specific ECDH + AES-GCM envelope. The payload is opaque to transports and relays. */
data class MeshMessageEnvelope(
    val id: String,
    val conversationId: String,
    val groupId: String?,
    val members: List<String>,
    val senderFingerprint: String,
    val recipientFingerprint: String,
    val createdAtMs: Long,
    val senderMessageKey: String,
    val salt: String,
    val nonce: String,
    val ciphertext: String,
    val signature: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("v", VERSION).put("id", id).put("conversation", conversationId).put("group", groupId)
        .put("members", JSONArray(members.sorted())).put("sender", senderFingerprint)
        .put("recipient", recipientFingerprint).put("created", createdAtMs)
        .put("senderKey", senderMessageKey).put("salt", salt).put("nonce", nonce)
        .put("ciphertext", ciphertext).put("signature", signature)

    fun canonical(): ByteArray = listOf(
        VERSION.toString(), id, conversationId, groupId.orEmpty(), members.sorted().joinToString(","),
        senderFingerprint, recipientFingerprint, createdAtMs.toString(), senderMessageKey, salt, nonce, ciphertext
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    fun open(identity: MeshIdentity, senderCertificate: X509Certificate, trustedSenderKey: PublicKey): String {
        require(identity.fingerprint == recipientFingerprint) { "Сообщение предназначено другому узлу." }
        require(MeshFingerprint.of(senderCertificate) == senderFingerprint) { "Ключ подписи сообщения не совпадает с отправителем." }
        require(Base64.getEncoder().encodeToString(trustedSenderKey.encoded) == senderMessageKey) {
            "Ключ шифрования отправителя не совпадает с сопряжённым узлом."
        }
        val verified = Signature.getInstance("SHA256withECDSA").run {
            initVerify(senderCertificate.publicKey)
            update(canonical())
            verify(Base64.getDecoder().decode(signature))
        }
        require(verified) { "Подпись сообщения неверна." }
        val shared = identity.deriveMessageSecret(trustedSenderKey)
        val key = hkdf(shared, Base64.getDecoder().decode(salt), INFO)
        shared.fill(0)
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, Base64.getDecoder().decode(nonce)))
                updateAAD(header().toByteArray(StandardCharsets.UTF_8))
                String(doFinal(Base64.getDecoder().decode(ciphertext)), StandardCharsets.UTF_8)
            }
        } finally {
            key.fill(0)
        }
    }

    private fun header() = listOf(VERSION.toString(), id, conversationId, groupId.orEmpty(), members.sorted().joinToString(","),
        senderFingerprint, recipientFingerprint, createdAtMs.toString()).joinToString("\n")

    companion object {
        const val VERSION = 1
        const val MAX_TEXT_CHARS = 4_000
        private const val INFO = "NEXUS Mesh Messenger v1"

        fun seal(
            identity: MeshIdentity,
            recipientFingerprint: String,
            recipientKey: PublicKey,
            conversationId: String,
            groupId: String?,
            members: Collection<String>,
            text: String,
            createdAtMs: Long,
            id: String = java.util.UUID.randomUUID().toString()
        ): MeshMessageEnvelope {
            require(text.isNotBlank() && text.length <= MAX_TEXT_CHARS) { "Сообщение должно содержать 1–$MAX_TEXT_CHARS символов." }
            val sortedMembers = members.distinct().sorted()
            val salt = java.security.SecureRandom().generateSeed(16)
            val nonce = java.security.SecureRandom().generateSeed(12)
            val shared = identity.deriveMessageSecret(recipientKey)
            val key = hkdf(shared, salt, INFO)
            shared.fill(0)
            val shell = MeshMessageEnvelope(
                id, conversationId, groupId, sortedMembers, identity.fingerprint, recipientFingerprint,
                createdAtMs, Base64.getEncoder().encodeToString(identity.messagePublicKey().encoded),
                Base64.getEncoder().encodeToString(salt), Base64.getEncoder().encodeToString(nonce), "", ""
            )
            val encrypted = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(shell.header().toByteArray(StandardCharsets.UTF_8))
                doFinal(text.toByteArray(StandardCharsets.UTF_8))
            }
            key.fill(0)
            val unsigned = shell.copy(ciphertext = Base64.getEncoder().encodeToString(encrypted))
            val signature = Base64.getEncoder().encodeToString(identity.sign(unsigned.canonical()))
            return unsigned.copy(signature = signature)
        }

        fun parse(json: JSONObject): MeshMessageEnvelope {
            require(json.getInt("v") == VERSION) { "Версия сообщения не поддерживается." }
            val memberArray = json.optJSONArray("members") ?: JSONArray()
            val members = (0 until memberArray.length()).map { memberArray.getString(it) }
            val envelope = MeshMessageEnvelope(
                id = json.getString("id"), conversationId = json.getString("conversation"),
                groupId = json.optString("group").takeIf { it.isNotBlank() && it != "null" }, members = members,
                senderFingerprint = json.getString("sender"), recipientFingerprint = json.getString("recipient"),
                createdAtMs = json.getLong("created"), senderMessageKey = json.getString("senderKey"),
                salt = json.getString("salt"), nonce = json.getString("nonce"), ciphertext = json.getString("ciphertext"),
                signature = json.getString("signature")
            )
            require(envelope.id.length <= 64 && envelope.conversationId.length <= 160) { "Размер метаданных сообщения превышен." }
            require(envelope.members.size in 2..32 && envelope.members.distinct().size == envelope.members.size) { "Список участников повреждён." }
            require((listOf(envelope.id, envelope.conversationId, envelope.senderFingerprint, envelope.recipientFingerprint) +
                listOfNotNull(envelope.groupId) + envelope.members).all { it.isNotBlank() && it.none(Char::isISOControl) }) {
                "Метаданные сообщения содержат недопустимые символы."
            }
            require(envelope.groupId == null || envelope.groupId.length <= 64) { "Идентификатор группы сообщения слишком велик." }
            require(envelope.senderFingerprint in envelope.members && envelope.recipientFingerprint in envelope.members) {
                "Отправитель или получатель отсутствует в списке участников."
            }
            require(envelope.senderMessageKey.length <= 512 && envelope.signature.length <= 256) { "Ключ или подпись сообщения слишком велики." }
            require(Base64.getDecoder().decode(envelope.ciphertext).size <= MAX_TEXT_CHARS * 4) { "Размер зашифрованного сообщения превышен." }
            require(Base64.getDecoder().decode(envelope.salt).size == 16 && Base64.getDecoder().decode(envelope.nonce).size == 12) {
                "Параметры шифрования сообщения повреждены."
            }
            return envelope
        }

        private fun hkdf(secret: ByteArray, salt: ByteArray, info: String): ByteArray {
            val extract = Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(salt, "HmacSHA256"))
                doFinal(secret)
            }
            return Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(extract, "HmacSHA256"))
                doFinal(info.toByteArray(StandardCharsets.UTF_8) + byteArrayOf(1))
            }.also { extract.fill(0) }
        }
    }
}

enum class MeshMessageStatus { RECEIVED, LOCAL, SENT, QUEUED }

data class MeshStoredMessage(val envelope: MeshMessageEnvelope, val status: MeshMessageStatus, val updatedAtMs: Long)

data class MeshMessageSendResult(val messageId: String, val delivered: Int, val queued: Int, val error: String? = null) {
    val accepted: Boolean get() = delivered + queued > 0
}

data class MeshGroup(
    val id: String,
    val name: String,
    val creatorFingerprint: String,
    val members: Set<String>,
    val revision: Int,
    val createdAtMs: Long,
    val signature: String
) {
    val conversationId: String get() = "group:$id"

    fun canonical(): ByteArray = listOf(
        "NEXUS-MESH-GROUP-v1", id, name, creatorFingerprint, revision.toString(), createdAtMs.toString(),
        members.sorted().joinToString(",")
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    fun toJson(): JSONObject = JSONObject()
        .put("v", 1).put("id", id).put("name", name).put("creator", creatorFingerprint)
        .put("members", JSONArray(members.sorted())).put("revision", revision)
        .put("created", createdAtMs).put("signature", signature)

    fun verify(certificate: X509Certificate): Boolean = runCatching {
        require(MeshFingerprint.of(certificate) == creatorFingerprint)
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(certificate.publicKey)
            update(canonical())
            verify(Base64.getDecoder().decode(signature))
        }
    }.getOrDefault(false)

    companion object {
        fun create(identity: MeshIdentity, name: String, members: Set<String>, nowMs: Long): MeshGroup {
            val cleanName = name.replace(Regex("[\\p{Cntrl}]"), " ").trim().take(64)
            require(cleanName.isNotBlank()) { "Укажи название группы." }
            require(members.size in 2..32 && identity.fingerprint in members) { "В группе должны быть владелец и ещё от 1 до 31 участника." }
            require(members.all { it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl) }) { "Идентификатор участника группы повреждён." }
            val unsigned = MeshGroup(java.util.UUID.randomUUID().toString(), cleanName, identity.fingerprint,
                members.toSortedSet(), 1, nowMs, "")
            return unsigned.copy(signature = Base64.getEncoder().encodeToString(identity.sign(unsigned.canonical())))
        }

        fun parse(json: JSONObject): MeshGroup {
            require(json.getInt("v") == 1) { "Версия группы не поддерживается." }
            val members = json.getJSONArray("members")
            val parsedMembers = (0 until members.length()).map { members.getString(it) }
            require(parsedMembers.size in 2..32 && parsedMembers.distinct().size == parsedMembers.size) { "Список участников группы повреждён." }
            val id = json.getString("id")
            val name = json.getString("name")
            val creator = json.getString("creator")
            val revision = json.getInt("revision")
            require(id.length in 1..64 && name.length in 1..64 && name.none(Char::isISOControl) && creator.length in 1..128) {
                "Метаданные группы повреждены."
            }
            require(revision > 0 && (parsedMembers + creator).all { it.isNotBlank() && it.none(Char::isISOControl) }) {
                "Версия или участники группы повреждены."
            }
            require(creator in parsedMembers && json.getLong("created") > 0 && json.getString("signature").length <= 256) {
                "Подписант или временные данные группы повреждены."
            }
            return MeshGroup(
                id, name, creator, parsedMembers.toSet(), revision, json.getLong("created"), json.getString("signature")
            )
        }
    }
}

object MeshMessengerIds {
    fun direct(a: String, b: String): String = "direct:" + listOf(a, b).sorted().joinToString(":")
}
