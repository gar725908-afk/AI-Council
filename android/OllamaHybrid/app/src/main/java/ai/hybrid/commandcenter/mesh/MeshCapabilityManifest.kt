package ai.hybrid.commandcenter.mesh

import org.json.JSONArray
import org.json.JSONObject
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64

/**
 * A short lived, device signed description of services the owner has enabled.
 * It is advisory for routing; peer grants and the local policy are still checked
 * immediately before every operation.
 */
data class MeshCapabilityManifest(
    val nodeId: String,
    val fingerprint: String,
    val protocolVersion: Int,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val consentRevision: Int,
    val services: Set<String>,
    val operations: Set<MeshOp>,
    val maxConcurrent: Int,
    val maxPromptChars: Int,
    val maxOutputChars: Int,
    val storageQuotaBytes: Long = 0
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schema", SCHEMA)
        .put("node", nodeId)
        .put("fingerprint", fingerprint)
        .put("protocol", protocolVersion)
        .put("issuedAt", issuedAtMs)
        .put("expiresAt", expiresAtMs)
        .put("consentRevision", consentRevision)
        .put("services", JSONArray(services.sorted()))
        .put("operations", JSONArray(operations.map { it.wire }.sorted()))
        .put("maxConcurrent", maxConcurrent)
        .put("maxPromptChars", maxPromptChars)
        .put("maxOutputChars", maxOutputChars)
        .put("storageQuotaBytes", storageQuotaBytes)

    /** Canonical bytes: field order and array order are fixed for signature verification. */
    fun signingBytes(): ByteArray = buildString {
        append('{')
        append("\"schema\":").append(SCHEMA).append(',')
        append("\"node\":").append(JSONObject.quote(nodeId)).append(',')
        append("\"fingerprint\":").append(JSONObject.quote(fingerprint)).append(',')
        append("\"protocol\":").append(protocolVersion).append(',')
        append("\"issuedAt\":").append(issuedAtMs).append(',')
        append("\"expiresAt\":").append(expiresAtMs).append(',')
        append("\"consentRevision\":").append(consentRevision).append(',')
        append("\"services\":[").append(services.sorted().joinToString(",") { JSONObject.quote(it) }).append("],")
        append("\"operations\":[").append(operations.map { it.wire }.sorted().joinToString(",") { JSONObject.quote(it) }).append("],")
        append("\"maxConcurrent\":").append(maxConcurrent).append(',')
        append("\"maxPromptChars\":").append(maxPromptChars).append(',')
        append("\"maxOutputChars\":").append(maxOutputChars).append(',')
        append("\"storageQuotaBytes\":").append(storageQuotaBytes)
        append('}')
    }.toByteArray(Charsets.UTF_8)

    data class Signed(val manifest: MeshCapabilityManifest, val signature: String)

    companion object {
        const val SCHEMA = 1
        const val MAX_TTL_MS = 15 * 60 * 1000L
        private const val CLOCK_SKEW_MS = 2 * 60 * 1000L
        private val ALLOWED_SERVICES = setOf("node_api", "compute", "storage")

        fun issue(identity: MeshIdentity, policy: MeshPolicy, nowMs: Long, storagePolicy: MeshOmniMemPolicy = MeshOmniMemPolicy.DISABLED): Signed {
            val optedIn = policy.profile != MeshProfile.OFF && policy.consentVersion == MeshPolicy.CONSENT_VERSION
            // Read-only node status is part of the node API and does not grant compute consent.
            val operations = if (optedIn) MeshOp.DEFAULT_GRANTS else setOf(MeshOp.NODE_STATUS)
            val services = buildSet {
                add("node_api")
                if (optedIn) add("compute")
                if (storagePolicy.enabled && storagePolicy.quotaBytes > 0) add("storage")
            }
            val manifest = MeshCapabilityManifest(
                nodeId = identity.deviceId,
                fingerprint = identity.fingerprint,
                protocolVersion = MeshProtocol.VERSION,
                issuedAtMs = nowMs,
                expiresAtMs = nowMs + MAX_TTL_MS,
                consentRevision = if (optedIn) policy.consentVersion else 0,
                services = services,
                operations = operations,
                maxConcurrent = if (optedIn) policy.maxConcurrent else 0,
                maxPromptChars = if (optedIn) policy.maxPromptChars else 0,
                maxOutputChars = if (optedIn) policy.maxOutputChars else 0,
                storageQuotaBytes = if ("storage" in services) storagePolicy.quotaBytes else 0
            )
            val signature = Base64.getEncoder().encodeToString(identity.sign(manifest.signingBytes()))
            return Signed(manifest, signature)
        }

        /** Returns null only for an absent legacy extension; a present invalid signature is rejected. */
        fun verify(
            json: JSONObject?,
            signatureText: String?,
            peer: X509Certificate,
            nowMs: Long
        ): MeshCapabilityManifest? {
            if (json == null && signatureText.isNullOrBlank()) return null
            require(json != null && !signatureText.isNullOrBlank()) { "Подпись capability manifest неполная." }
            require(json.toString().length <= 4_096) { "Capability manifest слишком большой." }
            val manifest = parse(json)
            require(manifest.fingerprint == MeshFingerprint.of(peer)) { "Capability manifest подписан другим ключом." }
            require(manifest.nodeId == MeshFingerprint.deviceId(manifest.fingerprint)) { "ID capability manifest не соответствует ключу." }
            require(manifest.protocolVersion == MeshProtocol.VERSION) { "Версия Mesh API в capability manifest не совпадает." }
            require(manifest.issuedAtMs <= nowMs + CLOCK_SKEW_MS) { "Capability manifest создан в будущем." }
            require(manifest.expiresAtMs > nowMs) { "Срок capability manifest истёк." }
            require(manifest.expiresAtMs > manifest.issuedAtMs && manifest.expiresAtMs - manifest.issuedAtMs <= MAX_TTL_MS) {
                "Неверный срок capability manifest."
            }
            require(manifest.consentRevision in 0..MeshPolicy.CONSENT_VERSION) { "Неизвестная версия согласия узла." }
            require(manifest.services.isNotEmpty() && manifest.services.all { it in ALLOWED_SERVICES }) { "Неизвестная capability service." }
            require(manifest.operations.all { it in MeshOp.DEFAULT_GRANTS }) { "Запрещённая capability operation." }
            require("node_api" in manifest.services) { "В manifest отсутствует собственный Node API." }
            val hasComputeOperations = manifest.operations.any { it != MeshOp.NODE_STATUS }
            require(("compute" in manifest.services) == hasComputeOperations) { "Состав compute capabilities противоречив." }
            require(manifest.maxConcurrent in 0..8 && manifest.maxPromptChars in 0..32_000 && manifest.maxOutputChars in 0..64_000) {
                "Capability limits выходят за допустимые границы."
            }
            require(manifest.storageQuotaBytes in 0..MeshOmniMemPolicy.MAX_QUOTA_BYTES) { "Квота OMNIMEM выходит за допустимые границы." }
            require(("storage" in manifest.services) == (manifest.storageQuotaBytes > 0)) { "Сервис OMNIMEM должен публиковать подписанную квоту." }
            if (manifest.consentRevision == 0) {
                require(manifest.operations == setOf(MeshOp.NODE_STATUS) && manifest.maxConcurrent == 0) { "Узел объявил вычисления без согласия владельца." }
            }
            val signature = runCatching { Base64.getDecoder().decode(signatureText) }
                .getOrElse { throw IllegalArgumentException("Подпись capability manifest повреждена.") }
            require(signature.size in 64..80) { "Неверный размер подписи capability manifest." }
            val valid = Signature.getInstance("SHA256withECDSA").run {
                initVerify(peer.publicKey)
                update(manifest.signingBytes())
                verify(signature)
            }
            require(valid) { "Подпись capability manifest не прошла проверку." }
            return manifest
        }

        private fun parse(json: JSONObject): MeshCapabilityManifest {
            require(json.optInt("schema", -1) == SCHEMA) { "Неизвестная схема capability manifest." }
            fun array(key: String): List<String> {
                val value = json.optJSONArray(key) ?: throw IllegalArgumentException("Нет массива «$key» в capability manifest.")
                require(value.length() <= 16) { "Слишком много capability значений." }
                return (0 until value.length()).map { value.getString(it) }
            }
            val services = array("services")
            val operations = array("operations").map { wire ->
                MeshOp.byWire(wire) ?: throw IllegalArgumentException("Неизвестная capability operation.")
            }
            require(services.size == services.toSet().size && operations.size == operations.toSet().size) { "Повтор capability значения." }
            return MeshCapabilityManifest(
                nodeId = json.getString("node"),
                fingerprint = json.getString("fingerprint"),
                protocolVersion = json.getInt("protocol"),
                issuedAtMs = json.getLong("issuedAt"),
                expiresAtMs = json.getLong("expiresAt"),
                consentRevision = json.getInt("consentRevision"),
                services = services.toSet(),
                operations = operations.toSet(),
                maxConcurrent = json.getInt("maxConcurrent"),
                maxPromptChars = json.getInt("maxPromptChars"),
                maxOutputChars = json.getInt("maxOutputChars"),
                storageQuotaBytes = json.optLong("storageQuotaBytes", 0)
            ).also { require(it.fingerprint.matches(Regex("[0-9a-f]{64}"))) { "Неверный fingerprint capability manifest." } }
        }
    }
}
