package ai.hybrid.commandcenter.nexus

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.UUID

enum class NexusEvolutionProposalStatus { PENDING, ACTIVE, REJECTED, SUPERSEDED }

data class NexusEvolutionRecord(
    val proposal: EvolutionProposal,
    val payload: String,
    val status: NexusEvolutionProposalStatus
)

/**
 * Applies versioned configuration payloads automatically after schema, parent-version,
 * and SHA-256 integrity validation. This executor does not compile/run code, change Android
 * permissions, call tools, or mutate model weights.
 */
class NexusEvolutionExecutor(context: Context) {
    private val root = File(context.applicationContext.filesDir, "nexus-evolution")
    private val proposalsDir = File(root, "proposals")
    private val versionsDir = File(root, "versions")
    private val activeFile = File(root, "active.json")
    private val auditFile = File(root, "audit.jsonl")

    @Volatile private var initialized = false

    @Synchronized
    private fun ensureInitialized() {
        if (initialized) return
        val hadPriorState = activeFile.exists() || auditFile.exists() ||
            proposalsDir.listFiles()?.isNotEmpty() == true ||
            versionsDir.listFiles()?.isNotEmpty() == true
        check(proposalsDir.mkdirs() || proposalsDir.isDirectory) {
            "Не удалось создать каталог предложений Evolution."
        }
        check(versionsDir.mkdirs() || versionsDir.isDirectory) {
            "Не удалось создать каталог версий Evolution."
        }
        if (!activeFile.exists()) {
            check(!hadPriorState) {
                "Указатель активной версии Evolution отсутствует при наличии истории. Автоматическая переинициализация запрещена."
            }
            writeTextAtomic(versionFile(0L), "")
            writeJsonAtomic(activeFile, JSONObject().put("version", 0L))
        }
        initialized = true
    }

    @Synchronized
    fun createProposal(
        kind: EvolutionChangeKind,
        title: String,
        rationale: String,
        payload: String
    ): EvolutionProposal {
        ensureInitialized()
        // Complete any legacy pending records without presenting a second approval queue.
        pendingProposals()

        require(payload.isNotBlank()) { "Пустое содержимое изменения нельзя предложить." }
        require(payload.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES) {
            "Изменение превышает максимально представимый размер содержимого."
        }
        validatePayload(kind, payload)
        val current = activeVersion()
        verifiedVersionPayload(current)
        val nextVersion = maxOf(
            availableVersions().maxOrNull() ?: 0L,
            history().maxOfOrNull { it.proposal.proposedVersion } ?: 0L
        ) + 1L
        val proposal = EvolutionProposal(
            id = UUID.randomUUID().toString(),
            kind = kind,
            title = title.trim(),
            rationale = rationale.trim(),
            beforeVersion = current,
            proposedVersion = nextVersion,
            contentSha256 = sha256(payload),
            createdAtEpochMs = System.currentTimeMillis()
        )
        val validation = proposal.validationErrors()
        require(validation.isEmpty()) { validation.joinToString(" ") }
        saveRecord(NexusEvolutionRecord(proposal, payload, NexusEvolutionProposalStatus.PENDING))
        appendAudit("PROPOSAL_CREATED", proposal.id, current, proposal.proposedVersion, proposal.title)
        autoActivateOrReject(proposal.id).getOrThrow()
        return proposal
    }

    @Synchronized
    fun pendingProposals(): List<NexusEvolutionRecord> {
        ensureInitialized()
        val legacyPending = proposalFiles().mapNotNull { file -> readRecord(file) }
            .filter { it.status == NexusEvolutionProposalStatus.PENDING }
            .sortedBy { it.proposal.createdAtEpochMs }
        legacyPending.forEach { record -> autoActivateOrReject(record.proposal.id) }
        return proposalFiles().mapNotNull { file -> readRecord(file) }
            .filter { it.status == NexusEvolutionProposalStatus.PENDING }
            .sortedBy { it.proposal.createdAtEpochMs }
    }

    @Synchronized
    fun history(): List<NexusEvolutionRecord> {
        ensureInitialized()
        return proposalFiles().mapNotNull { file -> readRecord(file) }
            .sortedByDescending { it.proposal.createdAtEpochMs }
    }

    @Synchronized
    fun activeVersion(): Long {
        ensureInitialized()

        check(activeFile.isFile) { "Evolution active-version pointer is missing." }
        val json = JSONObject(activeFile.readText())
        require(json.keys().asSequence().toSet() == setOf("version")) {
            "Evolution active-version pointer contains unsupported fields."
        }
        val rawVersion = json.opt("version")
        require(rawVersion is Number) { "Evolution active version must be a JSON number." }
        val exactVersion = runCatching {
            BigDecimal(rawVersion.toString()).longValueExact()
        }.getOrElse {
            throw IllegalArgumentException("Evolution active version must be an exact 64-bit integer.")
        }
        require(exactVersion >= 0L) { "Evolution active version must be a non-negative integer." }
        return exactVersion
    }

    @Synchronized
    fun activePayload(): String {
        ensureInitialized()
        return verifiedVersionPayload(activeVersion())
    }

    /**
     * Resolves the most recent configuration of this kind on the active version's parent chain.
     * Changes of other kinds remain active, while rollback excludes all descendants of the target.
     */
    @Synchronized
    fun activeConfiguration(kind: EvolutionChangeKind): String {
        ensureInitialized()

        val activeRecords = history()
            .filter { it.status == NexusEvolutionProposalStatus.ACTIVE }
            .associateBy { it.proposal.proposedVersion }
        var version = activeVersion()
        while (version > 0L) {
            val record = activeRecords[version]
                ?: throw IllegalStateException("Evolution history is missing active version $version.")
            check(record.proposal.beforeVersion in 0 until version) {
                "Evolution history contains an invalid parent link at version $version."
            }
            val verifiedPayload = verifiedVersionPayload(version)
            check(verifiedPayload == record.payload) {
                "Evolution proposal payload does not match archived version $version."
            }
            if (record.proposal.kind == kind) return verifiedPayload
            version = record.proposal.beforeVersion
        }
        return ""
    }

    @Synchronized
    fun activeRecord(): NexusEvolutionRecord? {
        ensureInitialized()

        val active = activeVersion()
        if (active == 0L) return null
        val record = readRecord(proposalFileForVersion(active))
            ?.takeIf { it.status == NexusEvolutionProposalStatus.ACTIVE }
            ?: throw IllegalStateException("Active Evolution version $active has no active proposal record.")
        check(verifiedVersionPayload(active) == record.payload) {
            "Active Evolution record does not match its archived payload."
        }
        return record
    }

    @Synchronized
    fun auditTrail(): List<String> {
        ensureInitialized()
        return auditFile.takeIf { it.isFile }
            ?.readLines(Charsets.UTF_8)
            .orEmpty()
    }

    private fun proposalFileForVersion(version: Long): File {
        val record = proposalFiles().firstOrNull { file ->
            val parsed = readRecord(file)
            parsed?.proposal?.proposedVersion == version
        } ?: throw IllegalStateException("Не найдена запись Evolution для версии " + version)
        return record
    }

    @Synchronized
    fun activateProposal(proposalId: String): Result<EvolutionActivation> =
        runCatching { activatePendingRecord(proposalId) }

    /** Legacy API name retained; activation no longer waits for an app-level approval. */
    @Deprecated("Evolution proposals activate automatically after validation.")
    @Synchronized
    fun approveAndActivate(proposalId: String): Result<EvolutionActivation> =
        activateProposal(proposalId)

    private fun autoActivateOrReject(proposalId: String): Result<EvolutionActivation> {
        val result = activateProposal(proposalId)
        result.exceptionOrNull()?.let { error ->
            val file = runCatching { proposalFile(proposalId) }.getOrNull()
            val record = file?.let(::readRecord)
            if (record?.status == NexusEvolutionProposalStatus.PENDING) {
                saveRecord(record.copy(status = NexusEvolutionProposalStatus.REJECTED))
            }
            val current = runCatching { activeVersion() }.getOrDefault(0L)
            appendAudit(
                "AUTO_ACTIVATION_FAILED",
                proposalId,
                current,
                current,
                error.message ?: error::class.java.simpleName
            )
        }
        return result
    }

    private fun activatePendingRecord(proposalId: String): EvolutionActivation {
        ensureInitialized()

        val file = proposalFile(proposalId)
        val record = readRecord(file) ?: throw IllegalArgumentException("Предложение Evolution не найдено.")
        check(record.status == NexusEvolutionProposalStatus.PENDING) {
            "Предложение уже обработано и не может быть применено повторно."
        }
        val currentVersion = activeVersion()
        verifiedVersionPayload(currentVersion)
        check(record.proposal.beforeVersion == currentVersion) {
            "Предложение устарело: активная версия уже изменилась."
        }
        check(sha256(record.payload) == record.proposal.contentSha256) {
            "Контрольная сумма содержимого предложения не совпадает."
        }
        validatePayload(record.proposal.kind, record.payload)
        val activation = NexusEvolutionPolicy.activate(record.proposal).getOrThrow()
        writeTextAtomic(versionFile(activation.activeVersion), record.payload)
        saveRecord(record.copy(status = NexusEvolutionProposalStatus.ACTIVE))
        writeJsonAtomic(activeFile, JSONObject().put("version", activation.activeVersion))
        appendAudit(
            "VERSION_ACTIVATED",
            proposalId,
            activation.rollbackToVersion,
            activation.activeVersion,
            record.proposal.title
        )
        return activation
    }

    @Synchronized
    fun reject(proposalId: String, reason: String): Boolean {
        ensureInitialized()

        val file = proposalFile(proposalId)
        val record = readRecord(file) ?: return false
        if (record.status != NexusEvolutionProposalStatus.PENDING) return false
        saveRecord(record.copy(status = NexusEvolutionProposalStatus.REJECTED))
        appendAudit("PROPOSAL_REJECTED", proposalId, activeVersion(), activeVersion(), reason)
        return true
    }

    @Synchronized
    fun rollbackTo(version: Long): Result<Long> = runCatching {
        ensureInitialized()

        require(version >= 0L) { "Номер версии не может быть отрицательным." }
        val previous = activeVersion()
        require(version <= previous) { "Нельзя откатить систему вперёд по истории версий." }
        verifiedVersionPayload(version)
        if (previous == version) return@runCatching version
        writeJsonAtomic(activeFile, JSONObject().put("version", version))
        appendAudit("ROLLBACK", "rollback", previous, version, "Пользователь восстановил сохранённую версию.")
        version
    }

    @Synchronized
    fun availableVersions(): List<Long> {
        ensureInitialized()
        return versionsDir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.extension == "txt" }
            .mapNotNull { it.nameWithoutExtension.toLongOrNull() }
            .sortedDescending()
    }

    private fun proposalFiles(): List<File> = proposalsDir.listFiles()
        .orEmpty()
        .filter { it.isFile && it.extension == "json" }

    private fun proposalFile(id: String): File {
        require(id.matches(Regex("[A-Fa-f0-9-]{16,64}"))) { "Некорректный ID предложения." }
        return File(proposalsDir, id + ".json")
    }

    private fun versionFile(version: Long) = File(versionsDir, version.toString() + ".txt")

    /**
     * A version is trusted only when its immutable payload matches the proposal checksum and
     * the proposal has an ACTIVE record. This prevents rollback to stray or modified files.
     */
    private fun verifiedVersionPayload(version: Long): String {
        require(version >= 0L) { "Evolution version cannot be negative." }
        var currentVersion = version
        var targetPayload = ""
        val visited = mutableSetOf<Long>()

        // Walk the entire ancestry, not just the leaf, so a valid-looking orphan file cannot
        // become a rollback target after an earlier version in its history was damaged.
        while (currentVersion > 0L) {
            check(visited.add(currentVersion)) {
                "Evolution history contains a cycle at version $currentVersion."
            }
            val file = versionFile(currentVersion)
            check(file.isFile) { "Evolution version $currentVersion is missing from the archive." }
            val payload = file.readText(Charsets.UTF_8)
            val matchingRecords = proposalFiles().filter { candidate ->
                readRecord(candidate)?.proposal?.proposedVersion == currentVersion
            }
            check(matchingRecords.size == 1) {
                "Evolution version $currentVersion must have exactly one proposal record."
            }
            val record = readRecord(matchingRecords.single())
                ?: throw IllegalStateException("Evolution proposal for version $currentVersion is unreadable.")

            check(record.status == NexusEvolutionProposalStatus.ACTIVE) {
                "Evolution version $currentVersion has no active proposal record."
            }
            check(record.proposal.proposedVersion == currentVersion &&
                record.proposal.beforeVersion in 0 until currentVersion
            ) { "Evolution version $currentVersion has an invalid parent link." }
            check(sha256(record.payload) == record.proposal.contentSha256 &&
                sha256(payload) == record.proposal.contentSha256
            ) { "Evolution version $currentVersion failed its SHA-256 integrity check." }

            if (currentVersion == version) targetPayload = payload
            currentVersion = record.proposal.beforeVersion
        }

        val baseline = versionFile(0L)
        check(baseline.isFile && baseline.readText(Charsets.UTF_8).isEmpty()) {
            "Evolution baseline version is missing or corrupted."
        }
        return targetPayload
    }

    private fun saveRecord(record: NexusEvolutionRecord) {
        val p = record.proposal
        val json = JSONObject()
            .put("id", p.id)
            .put("kind", p.kind.name)
            .put("title", p.title)
            .put("rationale", p.rationale)
            .put("beforeVersion", p.beforeVersion)
            .put("proposedVersion", p.proposedVersion)
            .put("contentSha256", p.contentSha256)
            .put("createdAtEpochMs", p.createdAtEpochMs)
            .put("payload", record.payload)
            .put("status", record.status.name)
        writeJsonAtomic(proposalFile(p.id), json)
    }

    private fun readRecord(file: File): NexusEvolutionRecord? = runCatching {
        val json = JSONObject(file.readText())
        val proposal = EvolutionProposal(
            id = json.getString("id"),
            kind = EvolutionChangeKind.valueOf(json.getString("kind")),
            title = json.getString("title"),
            rationale = json.getString("rationale"),
            beforeVersion = json.getLong("beforeVersion"),
            proposedVersion = json.getLong("proposedVersion"),
            contentSha256 = json.getString("contentSha256"),
            createdAtEpochMs = json.getLong("createdAtEpochMs")
        )
        NexusEvolutionRecord(
            proposal = proposal,
            payload = json.getString("payload"),
            status = NexusEvolutionProposalStatus.valueOf(json.getString("status"))
        )
    }.getOrNull()

    private fun appendAudit(action: String, id: String, from: Long, to: Long, detail: String) {
        val entry = JSONObject()
            .put("timestamp", System.currentTimeMillis())
            .put("action", action)
            .put("id", id)
            .put("fromVersion", from)
            .put("toVersion", to)
            .put("detail", detail)
        FileOutputStream(auditFile, true).use { stream ->
            stream.write((entry.toString() + "\n").toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
    }

    private fun writeJsonAtomic(file: File, json: JSONObject) =
        writeTextAtomic(file, json.toString())

    private fun writeTextAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { output ->
            output.write(text.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        try {
            java.nio.file.Files.move(
                tmp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            // On Android's private filesystem rename is performed within the same directory.
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw IOException("Не удалось атомарно сохранить файл Evolution.")
            }
        }
    }

    private fun validatePayload(kind: EvolutionChangeKind, payload: String) {
        when (kind) {
            EvolutionChangeKind.ROUTING_POLICY -> NexusEvolutionRoutingPolicy.parse(payload)
            EvolutionChangeKind.PROMPT_PROFILE, EvolutionChangeKind.SKILL_PACK,
            EvolutionChangeKind.TOOL_DESCRIPTION, EvolutionChangeKind.MODEL_CONFIGURATION -> Unit
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_PAYLOAD_BYTES = Int.MAX_VALUE
    }
}
