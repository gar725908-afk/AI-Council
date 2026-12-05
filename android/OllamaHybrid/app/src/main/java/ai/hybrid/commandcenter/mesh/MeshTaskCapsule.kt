package ai.hybrid.commandcenter.mesh

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID

/** Signed, bounded request envelope for one typed Mesh operation. It carries no executable code. */
data class MeshTaskCapsule(
    val id: String,
    val requesterFingerprint: String,
    val executorFingerprint: String,
    val op: MeshOp,
    val params: JSONObject,
    val issuedAtMs: Long,
    val leaseUntilMs: Long,
    val attempt: Int,
    val maxAttempts: Int,
    val fencingToken: String,
    val signature: String
) {
    fun canonical(): ByteArray = listOf(
        DOMAIN, id, requesterFingerprint, executorFingerprint, op.wire, canonicalJson(params),
        issuedAtMs.toString(), leaseUntilMs.toString(), attempt.toString(), maxAttempts.toString(), fencingToken
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    fun toJson(): JSONObject = JSONObject()
        .put("v", VERSION).put("id", id).put("requester", requesterFingerprint).put("executor", executorFingerprint)
        .put("op", op.wire).put("params", params).put("issued", issuedAtMs).put("lease", leaseUntilMs)
        .put("attempt", attempt).put("maxAttempts", maxAttempts).put("fence", fencingToken).put("signature", signature)

    fun matchesInput(expectedOp: MeshOp, expectedParams: JSONObject): Boolean =
        op == expectedOp && canonicalJson(params) == canonicalJson(expectedParams)

    /** Stable across executor retries; binds idempotency to the requester and typed logical input. */
    fun requestDigest(): String = sha256(listOf(
        "NEXUS-TASK-REQUEST-v1", id, requesterFingerprint, op.wire, canonicalJson(params)
    ).joinToString("\n"))

    fun verify(requesterCertificate: X509Certificate, expectedExecutor: String, nowMs: Long): Boolean = runCatching {
        validate()
        require(MeshFingerprint.of(requesterCertificate) == requesterFingerprint)
        require(expectedExecutor == executorFingerprint)
        require(issuedAtMs <= nowMs + CLOCK_SKEW_TOLERANCE_MS && leaseUntilMs > nowMs)
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(requesterCertificate.publicKey)
            update(canonical())
            verify(Base64.getDecoder().decode(signature))
        }
    }.getOrDefault(false)

    private fun validate() {
        require(id.length in 1..40 && id.none(Char::isISOControl))
        require(requesterFingerprint.matches(FINGERPRINT) && executorFingerprint.matches(FINGERPRINT))
        require(canonicalJson(params).length <= MAX_PARAMS_CHARS)
        require(issuedAtMs > 0 && leaseUntilMs > issuedAtMs && leaseUntilMs - issuedAtMs <= MAX_LEASE_MS)
        require(maxAttempts in 1..MAX_ATTEMPTS && attempt in 1..maxAttempts)
        require(fencingToken.length in 16..64 && fencingToken.none(Char::isISOControl))
        require(signature.length <= MAX_SIGNATURE_CHARS)
    }

    companion object {
        const val VERSION = 1
        const val MAX_ATTEMPTS = 3
        const val MAX_LEASE_MS = 60 * 60 * 1_000L
        const val MAX_PARAMS_CHARS = 32_768
        const val MAX_SIGNATURE_CHARS = 256
        const val CLOCK_SKEW_TOLERANCE_MS = 30_000L
        private const val DOMAIN = "NEXUS-TASK-CAPSULE-v1"
        private val FINGERPRINT = Regex("[0-9a-f]{64}")

        fun issue(
            identity: MeshIdentity,
            id: String,
            executorFingerprint: String,
            op: MeshOp,
            params: JSONObject,
            issuedAtMs: Long,
            leaseUntilMs: Long,
            attempt: Int = 1,
            maxAttempts: Int = 1,
            fencingToken: String = UUID.randomUUID().toString()
        ): MeshTaskCapsule {
            val unsigned = MeshTaskCapsule(
                id, identity.fingerprint, executorFingerprint, op, JSONObject(params.toString()),
                issuedAtMs, leaseUntilMs, attempt, maxAttempts, fencingToken, ""
            )
            unsigned.validate()
            return unsigned.copy(signature = Base64.getEncoder().encodeToString(identity.sign(unsigned.canonical())))
        }

        fun parse(json: JSONObject): MeshTaskCapsule {
            require(json.getInt("v") == VERSION) { "Версия Task Capsule не поддерживается." }
            val op = MeshOp.byWire(json.getString("op")) ?: throw IllegalArgumentException("Операция Task Capsule не разрешена.")
            val capsule = MeshTaskCapsule(
                id = json.getString("id"), requesterFingerprint = json.getString("requester"),
                executorFingerprint = json.getString("executor"), op = op, params = json.getJSONObject("params"),
                issuedAtMs = json.getLong("issued"), leaseUntilMs = json.getLong("lease"),
                attempt = json.getInt("attempt"), maxAttempts = json.getInt("maxAttempts"),
                fencingToken = json.getString("fence"), signature = json.getString("signature")
            )
            capsule.validate()
            return capsule
        }
    }
}

/** Signed progress checkpoint. It records observable progress, not opaque model-internal state. */
data class MeshTaskCheckpoint(
    val taskId: String,
    val attempt: Int,
    val fencingToken: String,
    val sequence: Int,
    val createdAtMs: Long,
    val note: String,
    val signature: String
) {
    fun canonical(): ByteArray = listOf(
        "NEXUS-TASK-CHECKPOINT-v1", taskId, attempt.toString(), fencingToken, sequence.toString(),
        createdAtMs.toString(), note
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    fun toJson(): JSONObject = JSONObject().put("id", taskId).put("attempt", attempt).put("fence", fencingToken)
        .put("sequence", sequence).put("created", createdAtMs).put("note", note).put("signature", signature)

    fun verify(certificate: X509Certificate, capsule: MeshTaskCapsule): Boolean = runCatching {
        require(taskId == capsule.id && attempt == capsule.attempt && fencingToken == capsule.fencingToken)
        require(sequence > 0 && note.length <= 200 && note.isNotBlank())
        require(capsule.acceptsExecutorTimestamp(createdAtMs))
        require(MeshFingerprint.of(certificate) == capsule.executorFingerprint)
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(certificate.publicKey)
            update(canonical())
            verify(Base64.getDecoder().decode(signature))
        }
    }.getOrDefault(false)

    companion object {
        fun issue(identity: MeshIdentity, capsule: MeshTaskCapsule, sequence: Int, createdAtMs: Long, note: String): MeshTaskCheckpoint {
            val cleanNote = note.replace(Regex("[\\p{Cntrl}]"), " ").trim().take(200)
            val unsigned = MeshTaskCheckpoint(capsule.id, capsule.attempt, capsule.fencingToken, sequence, createdAtMs, cleanNote, "")
            require(unsigned.sequence > 0 && unsigned.note.isNotBlank() && capsule.acceptsExecutorTimestamp(createdAtMs))
            require(identity.fingerprint == capsule.executorFingerprint)
            return unsigned.copy(signature = Base64.getEncoder().encodeToString(identity.sign(unsigned.canonical())))
        }

        fun parse(json: JSONObject): MeshTaskCheckpoint = MeshTaskCheckpoint(
            json.getString("id"), json.getInt("attempt"), json.getString("fence"), json.getInt("sequence"),
            json.getLong("created"), json.getString("note"), json.getString("signature")
        ).also { require(it.note.length <= 200 && it.signature.length <= MeshTaskCapsule.MAX_SIGNATURE_CHARS) }
    }
}

/** Verifiable digest and executor signature for a capsule result. */
data class MeshTaskResultProof(
    val taskId: String,
    val attempt: Int,
    val fencingToken: String,
    val executorFingerprint: String,
    val completedAtMs: Long,
    val outputSha256: String,
    val signature: String
) {
    fun canonical(): ByteArray = listOf(
        "NEXUS-TASK-RESULT-v1", taskId, attempt.toString(), fencingToken, executorFingerprint,
        completedAtMs.toString(), outputSha256
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    fun toJson(): JSONObject = JSONObject().put("id", taskId).put("attempt", attempt).put("fence", fencingToken)
        .put("executor", executorFingerprint).put("completed", completedAtMs).put("sha256", outputSha256).put("signature", signature)

    fun verify(certificate: X509Certificate, capsule: MeshTaskCapsule, output: String): Boolean = runCatching {
        require(taskId == capsule.id && attempt == capsule.attempt && fencingToken == capsule.fencingToken)
        require(executorFingerprint == capsule.executorFingerprint && MeshFingerprint.of(certificate) == executorFingerprint)
        require(capsule.acceptsExecutorTimestamp(completedAtMs))
        require(outputSha256 == sha256(output))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(certificate.publicKey)
            update(canonical())
            verify(Base64.getDecoder().decode(signature))
        }
    }.getOrDefault(false)

    companion object {
        fun issue(identity: MeshIdentity, capsule: MeshTaskCapsule, output: String, completedAtMs: Long): MeshTaskResultProof {
            require(identity.fingerprint == capsule.executorFingerprint && capsule.acceptsExecutorTimestamp(completedAtMs))
            val unsigned = MeshTaskResultProof(capsule.id, capsule.attempt, capsule.fencingToken, identity.fingerprint,
                completedAtMs, sha256(output), "")
            return unsigned.copy(signature = Base64.getEncoder().encodeToString(identity.sign(unsigned.canonical())))
        }

        fun parse(json: JSONObject): MeshTaskResultProof = MeshTaskResultProof(
            json.getString("id"), json.getInt("attempt"), json.getString("fence"), json.getString("executor"),
            json.getLong("completed"), json.getString("sha256"), json.getString("signature")
        ).also {
            require(it.outputSha256.matches(Regex("[0-9a-f]{64}")) && it.signature.length <= MeshTaskCapsule.MAX_SIGNATURE_CHARS)
        }
    }
}

/** Executors can have a small wall-clock offset; their signed lease timestamps allow bounded skew. */
private fun MeshTaskCapsule.acceptsExecutorTimestamp(timestampMs: Long): Boolean {
    val tolerance = MeshTaskCapsule.CLOCK_SKEW_TOLERANCE_MS
    val lowerBound = if (issuedAtMs > tolerance) issuedAtMs - tolerance else 0L
    val upperBound = if (leaseUntilMs > Long.MAX_VALUE - tolerance) Long.MAX_VALUE else leaseUntilMs + tolerance
    return timestampMs in lowerBound..upperBound
}

private fun canonicalJson(value: Any?, depth: Int = 0): String {
    require(depth <= MAX_JSON_DEPTH) { "Task Capsule params слишком глубоко вложены." }
    return when {
        value == null || value === JSONObject.NULL -> "null"
        value is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { key ->
            "${jsonString(key)}:${canonicalJson(value.get(key), depth + 1)}"
        }
        value is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it), depth + 1) }
        value is String -> jsonString(value)
        value is Number -> value.toString()
        value is Boolean -> value.toString()
        else -> throw IllegalArgumentException("Task Capsule содержит неподдерживаемый тип params.")
    }
}

private fun jsonString(value: String): String = JSONArray().put(value).toString().let { it.substring(1, it.length - 1) }

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }

private const val MAX_JSON_DEPTH = 16
