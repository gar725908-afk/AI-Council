package ai.hybrid.commandcenter.mesh

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.awaitAll
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.ByteArrayInputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.security.KeyFactory
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val MAX_AUTOMATIC_OMNIMEM_RESTORE_PEERS = 3

/** Executes the closed set of operations on this phone; implemented by the app over its real AI core. */
interface MeshWorker {
    fun status(): JSONObject
    fun deviceState(running: Int): MeshPolicy.DeviceState
    suspend fun run(op: MeshOp, params: JSONObject, progress: (String) -> Unit): String
}

data class PairingState(
    val inviteId: String,
    val incoming: Boolean,
    val peerName: String,
    val peerDeviceId: String,
    val peerFingerprint: String,
    val sas: String,
    val localConfirmed: Boolean = false,
    val remoteConfirmed: Boolean = false,
    val status: Status = Status.WAITING,
    val error: String? = null
) {
    enum class Status { WAITING, PAIRED, FAILED }
}

data class SessionInfo(
    val fingerprint: String,
    val deviceId: String,
    val name: String,
    val address: String,
    val outgoing: Boolean,
    val tls: String,
    val since: Long,
    val rttMs: Long? = null,
    val capabilities: JSONObject? = null,
    val manifest: MeshCapabilityManifest? = null
)

data class MeshTaskRecord(
    val id: String,
    val outgoing: Boolean,
    val peerName: String,
    val op: MeshOp,
    val status: Status,
    val note: String = "",
    val startedAt: Long,
    val finishedAt: Long? = null,
    val output: String? = null,
    val attempt: Int = 1,
    val fencingToken: String = "",
    val requestDigest: String = "",
    val checkpointSequence: Int = 0,
    val maxAttempts: Int = 1
) {
    enum class Status(val title: String) {
        SENT("Отправлена"), ACCEPTED("Принята"), RUNNING("Выполняется"), DONE("Готово"),
        REJECTED("Отклонена"), FAILED("Сбой"), CANCELLED("Отменена")
    }
}

data class MeshTaskOutcome(
    val ok: Boolean,
    val output: String?,
    val error: String?,
    val millis: Long,
    val executorFingerprint: String? = null
)

/** Address rules: by default the worker only talks to private networks (LAN, Tailscale/CGNAT, ULA). */
object MeshAddresses {
    /** Unknown transport routes are not considered private; callers must opt into public/opaque routes. */
    fun isPrivateRoute(address: InetAddress?): Boolean = address != null && isPrivate(address)

    fun isPrivate(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
        val bytes = address.address
        return when (address) {
            is Inet4Address -> (bytes[0].toInt() and 0xFF) == 100 && (bytes[1].toInt() and 0xC0) == 64 // 100.64.0.0/10
            is Inet6Address -> (bytes[0].toInt() and 0xFE) == 0xFC // fc00::/7
            else -> false
        }
    }

    /** «192.168.1.23:47811», «100.101.7.8:47811» — what goes into an invite. */
    fun local(port: Int): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { isPrivate(it) }
            .map { it.hostAddress + ":" + port }
            .distinct()
    }.getOrDefault(emptyList())

    fun parse(hostPort: String): InetSocketAddress? {
        val index = hostPort.lastIndexOf(':')
        if (index <= 0) return null
        val port = hostPort.substring(index + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return InetSocketAddress(hostPort.substring(0, index).trim('[', ']'), port)
    }
}

/**
 * One phone in the private mesh: a transport-provided secure listener/client,
 * a worker for typed operations, and a protocol session independent of TCP.
 * Every status shown to the owner comes from a real handshake or message.
 */
class MeshNode(
    val identity: MeshIdentity,
    private val trust: MeshTrustStore,
    private val worker: MeshWorker,
    private val name: () -> String,
    private val policy: () -> MeshPolicy,
    private val allowPublicAddresses: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
    /** Fresh addresses for a peer (mDNS), tried before the stored ones. */
    private val hints: (TrustedPeer) -> List<String> = { emptyList() },
    private val omniMem: MeshOmniMemFileStore? = null,
    private val storagePolicy: () -> MeshOmniMemPolicy = { MeshOmniMemPolicy.DISABLED },
    private val transport: MeshTransportAdapter = TlsTcpMeshTransport(identity)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()
    @Volatile private var server: MeshTransportListener? = null

    private val _port = MutableStateFlow<Int?>(null)
    val port: StateFlow<Int?> = _port
    private val _pairing = MutableStateFlow<PairingState?>(null)
    val pairing: StateFlow<PairingState?> = _pairing
    private val _sessions = MutableStateFlow<Map<String, SessionInfo>>(emptyMap())
    val sessions: StateFlow<Map<String, SessionInfo>> = _sessions
    private val _tasks = MutableStateFlow(
        trust.tasks().map { task ->
            // A task cannot outlive the process that ran it: say so instead of showing it «running» forever.
            if (task.status in UNFINISHED) task.copy(status = MeshTaskRecord.Status.FAILED, note = "Прервано: приложение было закрыто", finishedAt = task.finishedAt ?: task.startedAt)
            else task
        }
    )
    val tasks: StateFlow<List<MeshTaskRecord>> = _tasks
    private val _messages = MutableStateFlow(trust.messages())
    val messages: StateFlow<List<MeshStoredMessage>> = _messages
    private val _groups = MutableStateFlow(trust.groups())
    val groups: StateFlow<List<MeshGroup>> = _groups
    private val _peers = MutableStateFlow(trust.peers())
    val peers: StateFlow<List<TrustedPeer>> = _peers

    private val live = ConcurrentHashMap<String, Session>()
    private val invites = ConcurrentHashMap<String, InviteState>()
    /** Latest fencing generation per logical task; retained in bounded task history for replay checks. */
    private val incomingCapsules = ConcurrentHashMap<String, MeshTaskCapsule>()
    private val incomingJobs = ConcurrentHashMap<String, Job>()
    private val incomingSessions = ConcurrentHashMap<String, Session>()
    private val runningIncoming = AtomicInteger(0)
    private val recentUntrusted = ArrayDeque<Long>()
    private val omniMemFlushMutexes = ConcurrentHashMap<String, Mutex>()
    private val omniMemQueueLock = Any()

    /** [claimed]: a phone proved the secret and its pairing is in progress — one per invite. */
    private class InviteState(
        val invite: MeshInvite, var used: Boolean = false, var failures: Int = 0, var claimed: Boolean = false
    )

    private inner class Session(val connection: MeshTransportConnection, val address: String, val outgoing: Boolean) {
        val peerCertificate: X509Certificate = connection.peerCertificate
        val fingerprint: String = MeshFingerprint.of(peerCertificate)
        val input = DataInputStream(BufferedInputStream(connection.inputStream))
        val output = DataOutputStream(BufferedOutputStream(connection.outputStream))
        @Volatile var peerName = "?"
        @Volatile var peerDeviceId = "?"
        @Volatile var trusted = false
        @Volatile var pairingInvite: String? = null
        /** Where this peer listens: the dialled address, or its address plus the port from its hello. */
        @Volatile var callback: String? = if (outgoing) address else null
        @Volatile var rttMs: Long? = null
        @Volatile var capabilities: JSONObject? = null
        @Volatile var manifest: MeshCapabilityManifest? = null
        @Volatile var messagePublicKey: PublicKey? = null
        @Volatile var manifestReceivedAtMs: Long = 0
        val since = clock()
        val waiting = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
        val pongs = ConcurrentHashMap<Long, CompletableDeferred<Long>>()
        val messageAcks = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
        val groupAcks = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
        val storageAcks = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
        val outgoingCapsules = ConcurrentHashMap<String, MeshTaskCapsule>()
        val checkpointSequences = ConcurrentHashMap<String, Int>()
        val running = ConcurrentHashMap<String, Job>()
        val readyToTrust = CompletableDeferred<Unit>()

        /**
         * Frames are written by this session's own thread, in order. Buttons call into the node
         * from Android's main thread, where a socket write is refused (NetworkOnMainThreadException):
         * the emulator E2E caught a «Код совпадает» tap whose confirmation never left the phone.
         */
        private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "nexus-mesh-writer").apply { isDaemon = true }
        }
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

        /** Queues one frame. Never blocks and never touches the network on the caller's thread. */
        fun send(message: JSONObject) {
            if (closed.get()) throw java.io.IOException("Соединение закрыто.")
            try {
                writer.execute {
                    try {
                        MeshProtocol.write(output, message)
                    } catch (error: Exception) {
                        close(error.message ?: "Ошибка записи в канал.")
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                throw java.io.IOException("Соединение закрыто.")
            }
        }

        fun close(reason: String? = null) {
            if (!closed.compareAndSet(false, true)) return
            waiting.values.forEach { it.completeExceptionally(java.io.IOException(reason ?: "Соединение закрыто.")) }
            messageAcks.values.forEach { it.complete(false) }
            groupAcks.values.forEach { it.complete(false) }
            storageAcks.values.forEach { it.completeExceptionally(java.io.IOException(reason ?: "Соединение закрыто.")) }
            running.values.forEach { it.cancel() }
            if (live[fingerprint] === this) {
                live.remove(fingerprint)
                publishSessions()
            }
            // «bye» goes out after everything already queued; the channel closes off the caller's thread too.
            val finish = Runnable {
                runCatching { if (reason != null) MeshProtocol.write(output, MeshProtocol.message("bye", "reason" to reason.take(200))) }
                runCatching { connection.close() }
            }
            try {
                writer.execute(finish)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                Thread(finish, "nexus-mesh-close").start()
            }
            writer.shutdown()
        }

        fun info() = SessionInfo(
            fingerprint, peerDeviceId, peerName, address, outgoing,
            connection.securityProtocol + " · " + connection.cipherSuite.removePrefix("TLS_"), since, rttMs, capabilities, manifest
        )
    }

    // ------------------------------------------------------------------ lifecycle

    /** Opens the configured transport listener; port 0 picks a free one (tests). */
    fun start(port: Int = MeshProtocol.DEFAULT_PORT): Int {
        server?.let { return it.localPort }
        val listener = transport.listen(port)
        server = listener
        _port.value = listener.localPort
        scope.launch {
            while (isActive) {
                val pending = runCatching { listener.accept() }.getOrNull() ?: break
                launch { handleIncoming(pending) }
            }
        }
        audit("start", "Узел слушает порт ${listener.localPort}")
        return listener.localPort
    }

    fun stop() {
        // A peer may disconnect here; toList() assumes size == 1 still has an element.
        live.values.forEach { it.close("Узел остановлен владельцем.") }
        runCatching { server?.close() }
        server = null
        _port.value = null
    }

    fun shutdown() {
        stop()
        scope.cancel()
    }

    // ------------------------------------------------------------------ pairing

    fun createInvite(addresses: List<String>): MeshInvite {
        invites.entries.removeIf { it.value.invite.expired(clock()) || it.value.used || it.value.claimed }
        val invite = MeshInvite.create(identity, name(), addresses, clock())
        invites[invite.id] = InviteState(invite)
        audit("invite", "Создано приглашение ${invite.id.take(6)} на ${MeshInvite.TTL_SEC / 60} мин")
        return invite
    }

    fun cancelInvites() = invites.clear()

    /** Joins the phone that created [invite]; the inviter's key is pinned from the link, so a relay cannot pose as it. */
    suspend fun join(invite: MeshInvite): PairingState = withContext(Dispatchers.IO) {
        require(!invite.expired(clock())) { "Срок приглашения истёк — создай новое на том телефоне." }
        require(invite.fingerprint != identity.fingerprint) { "Это приглашение этого же телефона." }
        val session = openTo(invite.addresses, invite.fingerprint)
        val inviterNonce: String
        val joinerNonce = MeshProtocol.newNonce()
        try {
            val peer = exchangeHello(session)
            require(peer.optString("device") == MeshFingerprint.deviceId(invite.fingerprint)) { "Устройство представилось чужим именем." }
            // Commit to our nonce first; the inviter answers with its own, then ours is revealed.
            val commit = MeshProtocol.commitment(invite.id, invite.fingerprint, identity.fingerprint, joinerNonce)
            val proof = MeshProtocol.pairingProof(invite.secret, invite.id, invite.fingerprint, identity.fingerprint, commit)
            session.send(MeshProtocol.message("pair_request", "invite" to invite.id, "proof" to proof, "commit" to commit))
            val answer = MeshProtocol.read(session.input)
            when (answer.optString("t")) {
                "pair_nonce" -> inviterNonce = answer.getString("nonce")
                "pair_reject" -> {
                    val reason = answer.optString("reason").ifBlank { "Другой телефон отклонил сопряжение." }
                    session.close(reason)
                    audit("pair-fail", reason)
                    val failed = PairingState(
                        invite.id, incoming = false, peerName = session.peerName, peerDeviceId = session.peerDeviceId,
                        peerFingerprint = session.fingerprint, sas = "", status = PairingState.Status.FAILED, error = reason
                    )
                    _pairing.value = failed
                    return@withContext failed
                }
                else -> throw MeshProtocol.ProtocolException("Ожидался ответ на запрос сопряжения.")
            }
            session.send(MeshProtocol.message("pair_reveal", "nonce" to joinerNonce))
        } catch (error: Exception) {
            session.close(error.message)
            throw error
        }
        session.pairingInvite = invite.id
        session.connection.readTimeoutMs = (PAIRING_TIMEOUT_MS + 10_000).toInt()
        val state = PairingState(
            invite.id, incoming = false, peerName = session.peerName, peerDeviceId = session.peerDeviceId,
            peerFingerprint = session.fingerprint,
            sas = MeshProtocol.sas(invite.fingerprint, identity.fingerprint, invite.id, inviterNonce, joinerNonce)
        )
        _pairing.value = state
        pendingPairings[invite.id] = session
        audit("pair", "Запрос сопряжения отправлен: ${session.peerName}")
        scope.launch { readLoop(session) }
        armPairingTimeout(invite.id, session)
        state
    }

    private val pendingPairings = ConcurrentHashMap<String, Session>()

    fun confirmPairing() {
        val state = _pairing.value ?: return
        if (state.status != PairingState.Status.WAITING || state.localConfirmed) return
        val session = pendingPairings[state.inviteId] ?: return failPairing(state.inviteId, "Соединение для сопряжения уже закрыто.")
        // The peer can answer our confirmation before this call returns.
        synchronized(session) {
            val latest = _pairing.value ?: return
            if (latest.inviteId != state.inviteId || latest.status != PairingState.Status.WAITING || latest.localConfirmed) return
            _pairing.update { current -> if (current?.inviteId == state.inviteId) current.copy(localConfirmed = true) else current }
            runCatching { session.send(MeshProtocol.message("pair_confirm")) }
            maybeCompletePairing(state.inviteId)
        }
    }

    fun rejectPairing(reason: String = "Владелец отклонил сопряжение.") {
        val state = _pairing.value ?: return
        pendingPairings[state.inviteId]?.let { runCatching { it.send(MeshProtocol.message("pair_reject", "reason" to reason)) } }
        failPairing(state.inviteId, reason)
    }

    fun clearPairing() {
        if (_pairing.value?.status != PairingState.Status.WAITING) _pairing.value = null
    }

    private fun maybeCompletePairing(inviteId: String) {
        val state = _pairing.value?.takeIf { it.inviteId == inviteId } ?: return
        if (!state.localConfirmed || !state.remoteConfirmed) return
        val session = pendingPairings.remove(inviteId) ?: return
        val peer = TrustedPeer(
            fingerprint = session.fingerprint,
            deviceId = session.peerDeviceId,
            name = session.peerName,
            pairedAt = clock(),
            grants = MeshOp.DEFAULT_GRANTS,
            addresses = listOfNotNull(session.callback),
            lastSeenAt = clock(),
            certificate = Base64.getEncoder().encodeToString(session.peerCertificate.encoded),
            messagePublicKey = session.messagePublicKey?.let { Base64.getEncoder().encodeToString(it.encoded) }
        )
        trust.save(peer)
        invites[inviteId]?.used = true
        _peers.value = trust.peers()
        establish(session)
        _pairing.update { current -> if (current?.inviteId == inviteId) current.copy(status = PairingState.Status.PAIRED) else current }
        audit("paired", "Сопряжено: ${peer.name} (${peer.deviceId}), код ${state.sas}")
    }

    private fun failPairing(inviteId: String, reason: String) {
        pendingPairings.remove(inviteId)?.close(reason)
        _pairing.update { current ->
            if (current != null && current.inviteId == inviteId && current.status == PairingState.Status.WAITING) {
                current.copy(status = PairingState.Status.FAILED, error = reason)
            } else current
        }
        audit("pair-fail", reason)
    }

    private fun armPairingTimeout(inviteId: String, session: Session) {
        scope.launch {
            delay(PAIRING_TIMEOUT_MS)
            if (pendingPairings[inviteId] === session) failPairing(inviteId, "Сопряжение не подтверждено за 2 минуты.")
        }
    }

    // ------------------------------------------------------------------ trusted connections

    /** Connects to a paired phone: tries every known address, pinning its key. */
    suspend fun connect(peer: TrustedPeer, extraAddresses: List<String> = emptyList()): SessionInfo = withContext(Dispatchers.IO) {
        live[peer.fingerprint]?.let { return@withContext it.info() }
        check(peer.active) { "Доверие к этому устройству отозвано." }
        val addresses = (extraAddresses + hints(peer) + peer.addresses).distinct()
        require(addresses.isNotEmpty()) { "Неизвестен адрес устройства — оно должно быть в сети NEXUS." }
        val session = openTo(addresses, peer.fingerprint)
        exchangeHello(session)
        establish(session)
        scope.launch { readLoop(session) }
        session.info()
    }

    fun disconnect(fingerprint: String) {
        live[fingerprint]?.close("Отключено владельцем.")
    }

    fun revoke(fingerprint: String) {
        trust.revoke(fingerprint, clock())
        synchronized(omniMemQueueLock) {
            trust.saveOmniMemTransfers(trust.omniMemTransfers().filterNot { it.peerFingerprint == fingerprint })
        }
        live[fingerprint]?.close("Доверие отозвано.")
        _peers.value = trust.peers()
    }

    /** Measures a real round trip on the encrypted channel. */
    suspend fun ping(fingerprint: String): Long? {
        val session = live[fingerprint] ?: return null
        val n = random.nextLong()
        val deferred = CompletableDeferred<Long>()
        session.pongs[n] = deferred
        val sent = System.nanoTime()
        runCatching { session.send(MeshProtocol.message("ping", "n" to n)) }.onFailure { return null }
        val back = withTimeoutOrNull(10_000) { deferred.await() } ?: return null
        val rtt = (back - sent) / 1_000_000
        session.rttMs = rtt
        publishSessions()
        return rtt
    }

    /** Stores this owner's encrypted object on one opted-in trusted peer over the existing mTLS Mesh link. */
    suspend fun replicateOwnedObject(fingerprint: String, objectId: String): MeshOmniMemReplicaResult {
        val started = clock()
        val store = omniMem ?: return MeshOmniMemReplicaResult(false, objectId, 0, "OMNIMEM vault не настроен.", 0)
        val peer = trust.trusted(fingerprint)
            ?: return MeshOmniMemReplicaResult(false, objectId, 0, "Устройство не сопряжено или доверие отозвано.", 0)
        val owned = runCatching { store.objectForReplication(objectId) }.getOrElse {
            return MeshOmniMemReplicaResult(false, objectId, 0, it.message ?: "Объект не готов к репликации.", 0)
        } ?: return MeshOmniMemReplicaResult(false, objectId, 0, "Объект не найден.", 0)
        var session = live[fingerprint] ?: runCatching { connect(peer); live[fingerprint] }.getOrElse {
            return queueOmniMemTransfer(fingerprint, objectId, 0, it.message ?: "Узел недоступен.", started)
        } ?: return queueOmniMemTransfer(fingerprint, objectId, 0, "Соединение не установлено.", started)
        if (session.manifest?.expiresAtMs?.let { it <= clock() } == true) {
            session.close("Capability manifest OMNIMEM истёк.")
            session = runCatching { connect(peer); live[fingerprint] }.getOrElse {
                return queueOmniMemTransfer(fingerprint, objectId, 0, it.message ?: "Не удалось обновить capabilities.", started)
            } ?: return queueOmniMemTransfer(fingerprint, objectId, 0, "Не удалось обновить capabilities.", started)
        }
        val manifest = session.manifest
            ?: return queueOmniMemTransfer(fingerprint, objectId, 0, "Узел ещё не предоставил подписанные capabilities OMNIMEM.", started)
        if ("storage" !in manifest.services || manifest.storageQuotaBytes < owned.manifest.plainSize + 28L * owned.manifest.chunkHashes.size) {
            removeQueuedOmniMemTransfer(fingerprint, objectId)
            return MeshOmniMemReplicaResult(false, objectId, 0, "Узел не разрешил OMNIMEM или его квота слишком мала.", clock() - started)
        }
        var sentChunks = 0
        return try {
            val signed = owned.manifest.toJson(owned.signature)
            storageCall(session, MeshProtocol.message("blob_begin", "manifest" to signed))
            for (index in owned.manifest.chunkHashes.indices) {
                val bytes = store.encryptedChunk(objectId, index)
                storageCall(session, MeshProtocol.message(
                    "blob_chunk", "object" to objectId, "index" to index,
                    "data" to Base64.getEncoder().encodeToString(bytes)
                ))
                sentChunks++
            }
            audit("omnimem-replicate", "Зашифрованный объект ${objectId.take(8)} передан узлу ${peer.name}: $sentChunks чанков")
            removeQueuedOmniMemTransfer(fingerprint, objectId)
            MeshOmniMemReplicaResult(true, objectId, sentChunks, null, clock() - started)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (error is java.io.IOException) {
                queueOmniMemTransfer(fingerprint, objectId, sentChunks, error.message ?: "Связь прервалась.", started)
            } else {
                MeshOmniMemReplicaResult(false, objectId, sentChunks, error.message ?: "Репликация OMNIMEM не завершилась.", clock() - started)
            }
        }
    }

    private fun queueOmniMemTransfer(
        fingerprint: String,
        objectId: String,
        chunksSent: Int,
        cause: String,
        startedAt: Long
    ): MeshOmniMemReplicaResult {
        val saved = runCatching {
            synchronized(omniMemQueueLock) {
                val request = MeshOmniMemTransferRequest(fingerprint, objectId, clock().coerceAtLeast(1))
                val queued = (trust.omniMemTransfers() + request)
                    .distinctBy { it.peerFingerprint to it.objectId }
                    .takeLast(MeshOmniMemTransferCodec.MAX_QUEUE_ENTRIES)
                trust.saveOmniMemTransfers(queued)
                trust.omniMemTransfers().any { it.peerFingerprint == fingerprint && it.objectId == objectId }
            }
        }.getOrDefault(false)
        if (saved) audit("omnimem-queued", "Передача ${objectId.take(8)} узлу ${fingerprint.take(8)} сохранена до восстановления связи")
        return MeshOmniMemReplicaResult(
            false, objectId, chunksSent,
            if (saved) "Связь временно недоступна; передача сохранена и повторится после подключения. $cause"
            else "Связь временно недоступна, очередь передачи не сохранена. $cause",
            clock() - startedAt, queued = saved
        )
    }

    private fun removeQueuedOmniMemTransfer(fingerprint: String, objectId: String) {
        synchronized(omniMemQueueLock) {
            trust.saveOmniMemTransfers(trust.omniMemTransfers().filterNot {
                it.peerFingerprint == fingerprint && it.objectId == objectId
            })
        }
    }

    private suspend fun flushQueuedOmniMem(session: Session) {
        val mutex = omniMemFlushMutexes.computeIfAbsent(session.fingerprint) { Mutex() }
        mutex.withLock {
            val pending = trust.omniMemTransfers().filter { it.peerFingerprint == session.fingerprint }
            for (request in pending) {
                if (live[session.fingerprint] !== session) return
                if (trust.trusted(session.fingerprint) == null) {
                    removeQueuedOmniMemTransfer(request.peerFingerprint, request.objectId)
                    continue
                }
                val store = omniMem
                if (store == null) {
                    removeQueuedOmniMemTransfer(request.peerFingerprint, request.objectId)
                    continue
                }
                val owned = runCatching { store.objectForReplication(request.objectId) }
                if (owned.isSuccess && owned.getOrNull() == null) {
                    removeQueuedOmniMemTransfer(request.peerFingerprint, request.objectId)
                    continue
                }
                if (owned.isFailure) continue
                val result = replicateOwnedObject(request.peerFingerprint, request.objectId)
                if (result.ok || !result.queued) removeQueuedOmniMemTransfer(request.peerFingerprint, request.objectId)
            }
        }
    }

    /** Selects up to three trusted peers, preferring fresh signed storage capabilities, and continues on failure. */
    suspend fun restoreOwnedObject(objectId: String): MeshOmniMemRecoveryResult {
        val started = clock()
        val store = omniMem ?: return MeshOmniMemRecoveryResult(false, objectId, 0, "OMNIMEM vault не настроен.", 0)
        val owned = runCatching { store.ownedObjectForRecovery(objectId, identity.certificate) }.getOrElse {
            return MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Локальный объект нельзя восстановить.", 0)
        } ?: return MeshOmniMemRecoveryResult(false, objectId, 0, "Объект OMNIMEM не найден.", 0)
        val missing = runCatching { store.missingOwnedChunkIndices(objectId, identity.certificate) }.getOrElse {
            return MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Не удалось проверить локальные чанки.", 0)
        }
        if (missing.isEmpty()) {
            return runCatching {
                store.read(objectId, identity.certificate)
                MeshOmniMemRecoveryResult(true, objectId, 0, null, clock() - started)
            }.getOrElse { MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Проверка локального объекта не прошла.", clock() - started) }
        }
        val now = clock()
        val candidates = trust.peers().asSequence()
            .filter { trust.trusted(it.fingerprint) != null }
            .filter { peer ->
                live[peer.fingerprint]?.manifest?.let { manifest ->
                    manifest.expiresAtMs <= now || "storage" in manifest.services
                } ?: true
            }
            .sortedWith(
                compareByDescending<TrustedPeer> { peer ->
                    live[peer.fingerprint]?.manifest?.let { it.expiresAtMs > now && "storage" in it.services } == true
                }.thenByDescending { live.containsKey(it.fingerprint) }
                    .thenByDescending { it.lastSeenAt }
                    .thenBy { it.name.lowercase() }
            )
            .take(MAX_AUTOMATIC_OMNIMEM_RESTORE_PEERS)
            .toList()
        if (candidates.isEmpty()) {
            return MeshOmniMemRecoveryResult(false, objectId, 0, "Нет сопряжённых узлов с доступной OMNIMEM-репликой.", clock() - started)
        }
        var restored = 0
        val failures = mutableListOf<String>()
        for (peer in candidates) {
            val result = restoreOwnedObject(peer.fingerprint, objectId)
            restored += result.chunksRestored
            if (result.ok) return result.copy(chunksRestored = restored, millis = clock() - started)
            result.error?.takeIf { it.isNotBlank() }?.let { failures += "${peer.name}: $it" }
        }
        return MeshOmniMemRecoveryResult(
            false, objectId, restored,
            "Не удалось восстановить объект с ${candidates.size} доверенных узлов. ${failures.take(3).joinToString("; ")}".take(500),
            clock() - started
        )
    }

    /** Repairs missing owner chunks from one trusted complete replica, never transmitting the local data key. */
    suspend fun restoreOwnedObject(fingerprint: String, objectId: String): MeshOmniMemRecoveryResult {
        val started = clock()
        val store = omniMem ?: return MeshOmniMemRecoveryResult(false, objectId, 0, "OMNIMEM vault не настроен.", 0)
        val peer = trust.trusted(fingerprint)
            ?: return MeshOmniMemRecoveryResult(false, objectId, 0, "Устройство не сопряжено или доверие отозвано.", 0)
        val owned = runCatching { store.ownedObjectForRecovery(objectId, identity.certificate) }.getOrElse {
            return MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Локальный объект нельзя восстановить.", 0)
        } ?: return MeshOmniMemRecoveryResult(false, objectId, 0, "Объект OMNIMEM не найден.", 0)
        val missing = runCatching { store.missingOwnedChunkIndices(objectId, identity.certificate) }.getOrElse {
            return MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Не удалось проверить локальные чанки.", 0)
        }
        if (missing.isEmpty()) {
            return runCatching {
                store.read(objectId, identity.certificate)
                MeshOmniMemRecoveryResult(true, objectId, 0, null, clock() - started)
            }.getOrElse { MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Проверка локального объекта не прошла.", clock() - started) }
        }
        var session = live[fingerprint] ?: runCatching { connect(peer); live[fingerprint] }.getOrElse {
            return MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Узел-реплика недоступен.", clock() - started)
        } ?: return MeshOmniMemRecoveryResult(false, objectId, 0, "Соединение с репликой не установлено.", clock() - started)
        if (session.manifest?.expiresAtMs?.let { it <= clock() } == true) {
            session.close("Capability manifest OMNIMEM истёк.")
            session = runCatching { connect(peer); live[fingerprint] }.getOrElse {
                return MeshOmniMemRecoveryResult(false, objectId, 0, it.message ?: "Не удалось обновить capabilities реплики.", clock() - started)
            } ?: return MeshOmniMemRecoveryResult(false, objectId, 0, "Не удалось обновить capabilities реплики.", clock() - started)
        }
        if (session.manifest?.services?.contains("storage") != true) {
            return MeshOmniMemRecoveryResult(false, objectId, 0, "Реплика не предоставила подписанную capability OMNIMEM.", clock() - started)
        }
        var restored = 0
        return try {
            val signed = storageCall(session, MeshProtocol.message("blob_manifest_request", "object" to objectId))
            require(signed.optString("t") == "blob_manifest") { "Реплика вернула неожиданный ответ на запрос манифеста." }
            require(signed.optString("object", objectId) == objectId)
            val (remoteManifest, remoteSignature) = MeshOmniMemManifest.parse(signed.getJSONObject("manifest"))
            require(remoteManifest.canonicalBytes().contentEquals(owned.manifest.canonicalBytes()) && remoteSignature.contentEquals(owned.signature)) {
                "Реплика хранит другой манифест этого объекта."
            }
            require(remoteManifest.verify(identity.certificate, remoteSignature)) { "Подпись владельца в реплике недействительна." }
            for (index in missing) {
                val payload = storageCall(session, MeshProtocol.message(
                    "blob_chunk_request", "object" to objectId, "index" to index
                ))
                require(payload.optString("t") == "blob_payload") { "Реплика вернула неожиданный ответ на запрос чанка." }
                require(payload.getString("object") == objectId && payload.getInt("index") == index) {
                    "Реплика вернула чанк для другого объекта или индекса."
                }
                val encrypted = Base64.getDecoder().decode(payload.getString("data"))
                store.restoreOwnedChunk(objectId, identity.certificate, index, encrypted)
                restored++
            }
            store.read(objectId, identity.certificate)
            audit("omnimem-recover", "Восстановлен объект ${objectId.take(8)} с узла ${peer.name}: $restored чанков")
            MeshOmniMemRecoveryResult(true, objectId, restored, null, clock() - started)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            MeshOmniMemRecoveryResult(false, objectId, restored, error.message ?: "Восстановление OMNIMEM не завершилось.", clock() - started)
        }
    }

    private suspend fun storageCall(session: Session, message: JSONObject): JSONObject {
        val requestId = MeshProtocol.randomId()
        val deferred = CompletableDeferred<JSONObject>()
        session.storageAcks[requestId] = deferred
        try {
            session.send(message.put("request", requestId))
            val response = withTimeoutOrNull(15_000) { deferred.await() }
                ?: throw java.io.IOException("Узел не подтвердил операцию OMNIMEM вовремя.")
            if (response.optString("t") == "blob_reject") throw IllegalStateException(response.optString("reason", "Узел отклонил реплику OMNIMEM."))
            return response
        } finally { session.storageAcks.remove(requestId) }
    }

    /** Creates a signed room and distributes its membership to each paired member over mTLS. */
    suspend fun createGroup(name: String, peerFingerprints: Set<String>): MeshGroup {
        val members = (peerFingerprints + identity.fingerprint).toSet()
        require(members.size in 2..32) { "Выбери от одного до 31 сопряжённого участника." }
        val memberPeers = members.filter { it != identity.fingerprint }.map { fingerprint ->
            trust.trusted(fingerprint) ?: throw IllegalArgumentException("Участник $fingerprint не сопряжён или доверие отозвано.")
        }
        val sessions = memberPeers.map { peer ->
            live[peer.fingerprint] ?: runCatching { connect(peer); live[peer.fingerprint] }.getOrNull()
                ?: throw java.io.IOException("Участник ${peer.name} сейчас недоступен — группа не создана.")
        }
        require(sessions.all { it.messagePublicKey != null }) { "У участника нет проверенного ключа Messenger; переподключи узел." }
        val group = MeshGroup.create(identity, name, members, clock())
        saveGroup(group)
        val acknowledgements = coroutineScope { sessions.map { session -> async { deliverGroup(session, group) } }.awaitAll() }
        val accepted = acknowledgements.count { it }
        audit("messenger-group", "Создана группа «${group.name}»: подтверждение от $accepted/${sessions.size} узлов")
        if (accepted != sessions.size) throw java.io.IOException("Группа сохранена локально; подтверждение получили $accepted из ${sessions.size} участников. При повторном соединении будет отправлена снова.")
        return group
    }

    /** Sends one direct message. An unreachable peer gets an encrypted, durable queued envelope. */
    suspend fun sendDirectMessage(fingerprint: String, text: String): MeshMessageSendResult {
        val peer = trust.trusted(fingerprint)
            ?: return MeshMessageSendResult("", 0, 0, "Устройство не сопряжено или доверие отозвано.")
        val messageId = java.util.UUID.randomUUID().toString()
        val conversation = MeshMessengerIds.direct(identity.fingerprint, fingerprint)
        val members = setOf(identity.fingerprint, fingerprint)
        val messageKey = peer.messagePublicKey?.let(::decodeMessagePublicKey)
            ?: live[fingerprint]?.messagePublicKey
            ?: return MeshMessageSendResult(messageId, 0, 0, "Нет проверенного ключа Messenger. Переподключи устройство.")
        return runCatching {
            val ownCopy = MeshMessageEnvelope.seal(
                identity, identity.fingerprint, identity.messagePublicKey(), conversation, null, members, text, clock(), messageId
            )
            val outbound = MeshMessageEnvelope.seal(identity, fingerprint, messageKey, conversation, null, members, text, clock(), messageId)
            saveMessage(MeshStoredMessage(ownCopy, MeshMessageStatus.LOCAL, clock()))
            saveMessage(MeshStoredMessage(outbound, MeshMessageStatus.QUEUED, clock()))
            val session = live[fingerprint] ?: runCatching { connect(peer); live[fingerprint] }.getOrNull()
            val delivered = session != null && deliverMessage(session, outbound)
            MeshMessageSendResult(messageId, if (delivered) 1 else 0, if (delivered) 0 else 1)
        }.getOrElse { MeshMessageSendResult(messageId, 0, 0, it.message ?: "Сообщение не удалось зашифровать.") }
    }

    /** Group delivery encrypts one envelope for each member. Offline members retain their own ciphertext queue. */
    suspend fun sendGroupMessage(groupId: String, text: String): MeshMessageSendResult {
        val group = _groups.value.firstOrNull { it.id == groupId }
            ?: return MeshMessageSendResult("", 0, 0, "Группа не найдена на этом устройстве.")
        if (identity.fingerprint !in group.members) return MeshMessageSendResult("", 0, 0, "Это устройство исключено из группы.")
        val messageId = java.util.UUID.randomUUID().toString()
        return runCatching {
            val ownCopy = MeshMessageEnvelope.seal(
                identity, identity.fingerprint, identity.messagePublicKey(), group.conversationId, group.id,
                group.members, text, clock(), messageId
            )
            saveMessage(MeshStoredMessage(ownCopy, MeshMessageStatus.LOCAL, clock()))
            var delivered = 0
            var queued = 0
            group.members.filter { it != identity.fingerprint }.forEach { fingerprint ->
                val peer = trust.trusted(fingerprint)
                    ?: throw IllegalStateException("Доверие к участнику $fingerprint отозвано.")
                val messageKey = peer.messagePublicKey?.let(::decodeMessagePublicKey)
                    ?: live[fingerprint]?.messagePublicKey
                    ?: throw IllegalStateException("У участника ${peer.name} нет проверенного ключа Messenger.")
                val outbound = MeshMessageEnvelope.seal(
                    identity, fingerprint, messageKey, group.conversationId, group.id, group.members, text, clock(), messageId
                )
                saveMessage(MeshStoredMessage(outbound, MeshMessageStatus.QUEUED, clock()))
                val session = live[fingerprint] ?: runCatching { connect(peer); live[fingerprint] }.getOrNull()
                if (session != null && deliverMessage(session, outbound)) delivered++ else queued++
            }
            MeshMessageSendResult(messageId, delivered, queued)
        }.getOrElse { MeshMessageSendResult(messageId, 0, 0, it.message ?: "Не удалось отправить сообщение в группу.") }
    }

    /** Decrypts a local or received envelope only after checking the sender's pinned certificate and ECDH key. */
    fun messageText(envelope: MeshMessageEnvelope): String {
        val senderPeer = if (envelope.senderFingerprint == identity.fingerprint) null
        else trust.trusted(envelope.senderFingerprint) ?: throw IllegalStateException("Отправитель больше не доверенный.")
        val certificate = senderPeer?.certificate?.let { encoded ->
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(Base64.getDecoder().decode(encoded))) as X509Certificate
        } ?: identity.certificate
        val encodedKey = if (senderPeer == null) identity.messagePublicKey().encoded
        else Base64.getDecoder().decode(senderPeer.messagePublicKey ?: throw IllegalStateException("У отправителя нет сохранённого ключа Messenger."))
        val senderKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encodedKey))
        if (envelope.groupId != null) {
            val group = _groups.value.firstOrNull { it.id == envelope.groupId }
                ?: throw IllegalStateException("Подписанная группа не найдена.")
            require(envelope.conversationId == group.conversationId && envelope.members.toSet() == group.members)
            require(envelope.senderFingerprint in group.members && identity.fingerprint in group.members)
        } else {
            require(envelope.members.size == 2 && envelope.senderFingerprint in envelope.members && envelope.recipientFingerprint in envelope.members)
            require(envelope.conversationId == MeshMessengerIds.direct(envelope.members.first(), envelope.members.last()))
        }
        return envelope.open(identity, certificate, senderKey)
    }

    /** Removes this conversation's local encrypted envelopes from the device. */
    @Synchronized
    fun clearMessageHistory(conversationId: String) {
        val next = _messages.value.filterNot { it.envelope.conversationId == conversationId }
        _messages.value = next
        trust.saveMessages(next)
        audit("messenger-clear", "Локальная история удалена: ${conversationId.take(80)}")
    }

    /** Sends one typed task to a trusted phone and waits for its real result. */
    suspend fun runRemote(fingerprint: String, op: MeshOp, params: JSONObject, timeoutMs: Long = 300_000): MeshTaskOutcome {
        return runRemoteAttempt(
            fingerprint = fingerprint,
            op = op,
            params = params,
            timeoutMs = timeoutMs,
            taskId = MeshProtocol.randomId(),
            attempt = 1,
            maxAttempts = 1,
            fencingToken = MeshProtocol.randomId() + MeshProtocol.randomId()
        )
    }

    private suspend fun runRemoteAttempt(
        fingerprint: String,
        op: MeshOp,
        params: JSONObject,
        timeoutMs: Long,
        taskId: String,
        attempt: Int,
        maxAttempts: Int,
        fencingToken: String
    ): MeshTaskOutcome {
        val started = clock()
        val peer = trust.trusted(fingerprint) ?: return MeshTaskOutcome(false, null, "Устройство не сопряжено или доверие отозвано.", 0)
        var session = live[fingerprint] ?: runCatching { connect(peer); live[fingerprint] }.getOrElse {
            return MeshTaskOutcome(false, null, "Не удалось соединиться: " + (it.message ?: "сеть недоступна"), clock() - started)
        } ?: return MeshTaskOutcome(false, null, "Соединение не установлено.", clock() - started)
        if (session.manifest?.expiresAtMs?.let { it <= clock() } == true) {
            session.close("Подписанный capability manifest истёк.")
            session = runCatching { connect(peer); live[fingerprint] }.getOrElse {
                return MeshTaskOutcome(false, null, "Не удалось обновить capabilities узла: " + (it.message ?: "сеть недоступна"), clock() - started)
            } ?: return MeshTaskOutcome(false, null, "Не удалось обновить capabilities узла.", clock() - started)
        }
        val manifest = session.manifest
            ?: return MeshTaskOutcome(false, null, "Узел не предоставил проверенный capability manifest; задача не отправлена.", clock() - started)
        val promptLength = params.optString("prompt").length
        val capabilityDenial = when {
            manifest.expiresAtMs <= clock() -> "Подписанный capability manifest узла истёк."
            "node_api" !in manifest.services -> "Узел не объявляет NEXUS Node API."
            op != MeshOp.NODE_STATUS && (manifest.consentRevision != MeshPolicy.CONSENT_VERSION || "compute" !in manifest.services) ->
                "У удалённого узла нет актуального согласия владельца на вычисления."
            op !in manifest.operations -> "Удалённый узел не разрешает операцию «${op.title}»."
            op != MeshOp.NODE_STATUS && manifest.maxConcurrent <= 0 ->
                "Удалённый узел не выделил лимит параллельных задач."
            op == MeshOp.INFERENCE_RUN && promptLength > manifest.maxPromptChars ->
                "Запрос превышает лимит удалённого узла (${manifest.maxPromptChars} символов)."
            op != MeshOp.NODE_STATUS && manifest.maxOutputChars <= 0 ->
                "Удалённый узел объявил нулевой лимит результата."
            else -> null
        }
        if (capabilityDenial != null) return MeshTaskOutcome(false, null, capabilityDenial, clock() - started)
        val id = taskId
        val taskTimeoutMs = timeoutMs.coerceIn(1, MeshTaskCapsule.MAX_LEASE_MS)
        val capsule = MeshTaskCapsule.issue(
            identity = identity,
            id = id,
            executorFingerprint = fingerprint,
            op = op,
            params = params,
            issuedAtMs = started,
            leaseUntilMs = started + taskTimeoutMs,
            attempt = attempt,
            maxAttempts = maxAttempts,
            fencingToken = fencingToken
        )
        val deferred = CompletableDeferred<JSONObject>()
        session.waiting[id] = deferred
        session.outgoingCapsules[id] = capsule
        record(MeshTaskRecord(
            id, true, peer.name, op, MeshTaskRecord.Status.SENT, startedAt = started,
            attempt = attempt, fencingToken = fencingToken, requestDigest = capsule.requestDigest(), maxAttempts = maxAttempts
        ))
        return try {
            session.send(MeshProtocol.message("task", "id" to id, "op" to op.wire, "params" to params, "capsule" to capsule.toJson()))
            val final = withTimeoutOrNull(taskTimeoutMs) { deferred.await() }
            if (final == null) {
                runCatching { session.send(MeshProtocol.message("task_cancel", "id" to id, "attempt" to capsule.attempt, "fence" to capsule.fencingToken)) }
                update(id) { it.copy(status = MeshTaskRecord.Status.FAILED, note = "Нет ответа за ${taskTimeoutMs / 1000} с", finishedAt = clock()) }
                MeshTaskOutcome(false, null, "Узел не ответил вовремя.", clock() - started, fingerprint)
            } else if (final.optString("t") == "task_result") {
                val output = final.optString("output")
                val proof = MeshTaskResultProof.parse(final.getJSONObject("proof"))
                if (!proof.verify(session.peerCertificate, capsule, output)) {
                    update(id) { it.copy(status = MeshTaskRecord.Status.FAILED, note = "Подпись или digest результата не прошли проверку.", finishedAt = clock()) }
                    return MeshTaskOutcome(false, null, "Подпись или digest результата не прошли проверку.", clock() - started, fingerprint)
                }
                val outputLimit = if (op == MeshOp.NODE_STATUS) 64_000 else manifest.maxOutputChars
                if (output.length > outputLimit) {
                    update(id) { it.copy(status = MeshTaskRecord.Status.FAILED, note = "Результат превысил подписанный лимит узла.", finishedAt = clock()) }
                    return MeshTaskOutcome(false, null, "Результат превысил подписанный лимит узла.", clock() - started, fingerprint)
                }
                update(id) { it.copy(status = MeshTaskRecord.Status.DONE, output = output.take(4_000), finishedAt = clock()) }
                MeshTaskOutcome(true, output, null, clock() - started, fingerprint)
            } else {
                val reason = final.optString("reason", "Отклонено узлом.")
                MeshTaskOutcome(false, null, reason, clock() - started, fingerprint)
            }
        } catch (cancel: CancellationException) {
            runCatching { session.send(MeshProtocol.message("task_cancel", "id" to id, "attempt" to capsule.attempt, "fence" to capsule.fencingToken)) }
            update(id) { it.copy(status = MeshTaskRecord.Status.CANCELLED, finishedAt = clock()) }
            throw cancel
        } catch (error: Exception) {
            update(id) { it.copy(status = MeshTaskRecord.Status.FAILED, note = error.message ?: "обрыв связи", finishedAt = clock()) }
            MeshTaskOutcome(false, null, error.message ?: "Соединение оборвалось.", clock() - started, fingerprint)
        } finally {
            session.waiting.remove(id)
            session.outgoingCapsules.remove(id, capsule)
            session.checkpointSequences.remove(id)
        }
    }

    /** Discovers reachable trusted peers, ranks their live resources with ESS, and executes on the best eligible node. */
    suspend fun runOnBestRemote(op: MeshOp, params: JSONObject, timeoutMs: Long = 300_000): MeshTaskOutcome {
        val started = clock()
        val trusted = trust.peers().filter { it.active }
        if (trusted.isEmpty()) return MeshTaskOutcome(false, null, "Нет сопряжённых узлов для NEXUS ESS.", 0)
        coroutineScope {
            trusted.map { peer ->
                async { if (live[peer.fingerprint] == null) runCatching { connect(peer) } }
            }.awaitAll()
        }
        val refreshStarted = clock()
        live.values.forEach { session -> runCatching { session.send(MeshProtocol.message("status_request")) } }
        withTimeoutOrNull(5_000) {
            while (live.values.any { it.manifestReceivedAtMs < refreshStarted }) delay(50)
        }
        val candidates = MeshEss.rank(_sessions.value.values, op, params.optString("prompt").length, clock())
            .take(MeshTaskCapsule.MAX_ATTEMPTS)
        if (candidates.isEmpty()) return MeshTaskOutcome(false, null, "Нет доступного доверенного узла с нужными capabilities и ресурсами.", clock() - started)
        val budgetMs = timeoutMs.coerceIn(1, MeshTaskCapsule.MAX_LEASE_MS)
        val deadline = System.nanoTime() + budgetMs * 1_000_000L
        val taskId = MeshProtocol.randomId()
        var lastOutcome: MeshTaskOutcome? = null
        candidates.forEachIndexed { index, candidate ->
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0)
            if (remainingMs <= 0) return@forEachIndexed
            val outcome = runRemoteAttempt(
                fingerprint = candidate.fingerprint,
                op = op,
                params = params,
                timeoutMs = remainingMs,
                taskId = taskId,
                attempt = index + 1,
                maxAttempts = candidates.size,
                fencingToken = MeshProtocol.randomId() + MeshProtocol.randomId()
            )
            lastOutcome = outcome
            if (outcome.ok) return outcome
        }
        return lastOutcome ?: MeshTaskOutcome(false, null, "Истёк общий срок выполнения задачи.", clock() - started)
    }

    // ------------------------------------------------------------------ internals

    private fun handleIncoming(pending: MeshPendingConnection) {
        val remote = pending.remoteAddress
        if (!allowPublicAddresses() && !MeshAddresses.isPrivateRoute(remote)) {
            audit("blocked", "Отклонено подключение с публичного или неизвестного маршрута ${remote?.hostAddress ?: "unknown"}")
            runCatching { pending.close() }
            return
        }
        var connection: MeshTransportConnection? = null
        var session: Session? = null
        try {
            val negotiated = pending.negotiate(HANDSHAKE_TIMEOUT_MS)
            connection = negotiated
            val current = Session(negotiated, remote?.hostAddress?.let { "$it:${negotiated.remotePort}" } ?: "mesh transport", outgoing = false)
            session = current
            val hello = MeshProtocol.read(current.input)
            if (hello.optString("t") != "hello") throw MeshProtocol.ProtocolException("Первым должно быть приветствие.")
            acceptHello(current, hello)
            current.send(helloMessage())
            val peer = trust.trusted(current.fingerprint)
            if (peer != null) {
                establish(current)
                readLoop(current)
                return
            }
            if (!allowUntrusted()) throw MeshProtocol.ProtocolException("Слишком много попыток подключения — пауза.")
            // Not trusted: the only thing allowed is a pairing request for a live invite.
            val request = MeshProtocol.read(current.input)
            if (request.optString("t") != "pair_request") throw MeshProtocol.ProtocolException("Устройство не сопряжено.")
            val inviteId = request.getString("invite")
            val commit = request.getString("commit")
            val state = invites[inviteId]
            val reason = if (state == null) "Приглашение не найдено — создай новое." else synchronized(state) {
                when {
                    state.used -> "Приглашение уже использовано."
                    // One pairing per invite: a copied link cannot take over a pairing in progress.
                    state.claimed -> "Приглашение уже использует другое устройство — создай новое."
                    state.invite.expired(clock()) -> "Срок приглашения истёк."
                    !MeshProtocol.proofMatches(
                        MeshProtocol.pairingProof(state.invite.secret, inviteId, identity.fingerprint, current.fingerprint, commit),
                        request.getString("proof")
                    ) -> {
                        state.failures++
                        if (state.failures >= 3) invites.remove(inviteId)
                        "Неверная ссылка сопряжения."
                    }
                    else -> {
                        state.claimed = true
                        null
                    }
                }
            }
            if (reason != null) {
                audit("pair-denied", reason + " (" + current.peerName + ", " + current.address + ")")
                current.send(MeshProtocol.message("pair_reject", "reason" to reason))
                current.close()
                return
            }
            // Our nonce goes out only now, after the joiner is bound to its own by the commitment.
            val inviterNonce = MeshProtocol.newNonce()
            current.send(MeshProtocol.message("pair_nonce", "nonce" to inviterNonce))
            val reveal = MeshProtocol.read(current.input)
            if (reveal.optString("t") != "pair_reveal") throw MeshProtocol.ProtocolException("Ожидалось раскрытие кода сопряжения.")
            val joinerNonce = reveal.getString("nonce")
            if (!MeshProtocol.commitmentMatches(commit, inviteId, identity.fingerprint, current.fingerprint, joinerNonce)) {
                val refused = "Проверка кода сопряжения не прошла."
                audit("pair-denied", refused + " (" + current.peerName + ", " + current.address + ")")
                current.send(MeshProtocol.message("pair_reject", "reason" to refused))
                current.close()
                return
            }
            current.pairingInvite = inviteId
            current.connection.readTimeoutMs = (PAIRING_TIMEOUT_MS + 10_000).toInt()
            pendingPairings[inviteId] = current
            _pairing.value = PairingState(
                inviteId, incoming = true, peerName = current.peerName, peerDeviceId = current.peerDeviceId,
                peerFingerprint = current.fingerprint,
                sas = MeshProtocol.sas(identity.fingerprint, current.fingerprint, inviteId, inviterNonce, joinerNonce)
            )
            audit("pair", "Запрос сопряжения от ${current.peerName} (${current.peerDeviceId})")
            armPairingTimeout(inviteId, current)
            readLoop(current)
        } catch (error: Exception) {
            if (session == null) audit("tls-fail", "Рукопожатие не прошло: " + (error.message ?: error.javaClass.simpleName).take(120))
            session?.close(error.message) ?: runCatching { connection?.close(); pending.close() }
        }
    }

    @Synchronized
    private fun allowUntrusted(): Boolean {
        val now = clock()
        while (recentUntrusted.isNotEmpty() && now - recentUntrusted.first() > 60_000) recentUntrusted.removeFirst()
        if (recentUntrusted.size >= 10) return false
        recentUntrusted.addLast(now)
        return true
    }

    private fun openTo(addresses: List<String>, pinnedFingerprint: String): Session {
        var last: Exception? = null
        for (hostPort in addresses) {
            try {
                val connection = transport.connect(hostPort, pinnedFingerprint, CONNECT_TIMEOUT_MS, HANDSHAKE_TIMEOUT_MS)
                return Session(connection, hostPort, outgoing = true)
            } catch (error: Exception) {
                last = error
            }
        }
        val detail = last?.message?.take(240)
        throw java.io.IOException(
            when {
                last is javax.net.ssl.SSLHandshakeException && detail?.contains("Отпечаток ключа не совпадает") == true ->
                    "Ключ устройства не совпал — соединение прервано (возможна подмена). $detail"
                last is javax.net.ssl.SSLHandshakeException ->
                    "TLS-проверка устройства не прошла: " + (detail ?: "неизвестная ошибка рукопожатия")
                last != null ->
                    "Устройство недоступно по известным адресам: " + (detail ?: last.javaClass.simpleName)
                else -> "Нет адреса устройства."
            }
        )
    }

    private fun exchangeHello(session: Session): JSONObject {
        session.send(helloMessage())
        val hello = MeshProtocol.read(session.input)
        if (hello.optString("t") != "hello") throw MeshProtocol.ProtocolException("Ожидалось приветствие.")
        acceptHello(session, hello)
        return hello
    }

    private fun acceptHello(session: Session, hello: JSONObject) {
        val claimed = hello.getString("device")
        if (claimed != MeshFingerprint.deviceId(session.fingerprint)) {
            throw MeshProtocol.ProtocolException("ID устройства не соответствует его ключу.")
        }
        session.peerDeviceId = claimed
        session.peerName = hello.getString("name").ifBlank { claimed }
        session.messagePublicKey = verifyMessageKey(session, hello)
        session.manifest = verifyManifest(session, hello)
        session.manifestReceivedAtMs = clock()
        val port = hello.optInt("port", 0)
        if (!session.outgoing && port in 1..65535) {
            // An incoming socket shows an ephemeral source port; the hello says where the peer really listens.
            session.callback = session.connection.remoteAddress?.let { host ->
                (if (host is Inet6Address) "[" + host.hostAddress + "]" else host.hostAddress) + ":" + port
            }
        }
    }

    private fun helloMessage(): JSONObject {
        val signed = MeshCapabilityManifest.issue(identity, policy(), clock(), storagePolicy())
        val messageKey = identity.messagePublicKey().encoded
        return MeshProtocol.message(
            "hello",
            "device" to identity.deviceId,
            "name" to name().take(40),
            "app" to "nexus",
            "port" to (server?.localPort ?: 0),
            "messageKey" to Base64.getEncoder().encodeToString(messageKey),
            "messageKeySig" to Base64.getEncoder().encodeToString(identity.sign(messageKey)),
            "manifest" to signed.manifest.toJson(),
            "manifestSig" to signed.signature
        )
    }

    private fun verifyMessageKey(session: Session, message: JSONObject): PublicKey? {
        // The Messenger extension is optional so an older Mesh peer can still use the Node API.
        if (!message.has("messageKey") && !message.has("messageKeySig")) return null
        require(message.has("messageKey") && message.has("messageKeySig")) { "Неполное расширение ключа Messenger." }
        val encoded = Base64.getDecoder().decode(message.getString("messageKey"))
        require(encoded.size in 60..256) { "Неверный размер Messenger public key." }
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
        val signatureValid = Signature.getInstance("SHA256withECDSA").run {
            initVerify(session.peerCertificate.publicKey)
            update(encoded)
            verify(Base64.getDecoder().decode(message.getString("messageKeySig")))
        }
        require(signatureValid) { "Ключ Messenger не подписан ключом сопряжённого узла." }
        return publicKey
    }

    private fun verifyManifest(session: Session, message: JSONObject): MeshCapabilityManifest? = try {
        val cert = session.connection.peerCertificate
        MeshCapabilityManifest.verify(message.optJSONObject("manifest"), message.optString("manifestSig").takeIf { it.isNotBlank() }, cert, clock())
    } catch (error: Exception) {
        throw MeshProtocol.ProtocolException(error.message ?: "Capability manifest не прошёл проверку.")
    }

    private fun establish(session: Session) {
        session.trusted = true
        session.connection.readTimeoutMs = IDLE_TIMEOUT_MS
        if (session.outgoing) {
            // The connecting side keeps the channel alive and asks for the peer's capability profile.
            scope.launch { heartbeat(session) }
        }
        // Both directions refresh the signed manifest; the incoming side has no heartbeat of its own.
        scope.launch { runCatching { session.send(MeshProtocol.message("status_request")) } }
        live.put(session.fingerprint, session)?.takeIf { it !== session }?.close("Новое соединение заменило старое.")
        trust.peer(session.fingerprint)?.let { peer ->
            val addresses = (listOfNotNull(session.callback) + peer.addresses).distinct().take(6)
            trust.save(
                peer.copy(
                    lastSeenAt = clock(), addresses = addresses, name = session.peerName,
                    certificate = Base64.getEncoder().encodeToString(session.peerCertificate.encoded),
                    messagePublicKey = session.messagePublicKey?.let { Base64.getEncoder().encodeToString(it.encoded) }
                )
            )
            _peers.value = trust.peers()
        }
        publishSessions()
        scope.launch {
            flushQueuedGroups(session)
            flushQueuedMessages(session)
            flushQueuedOmniMem(session)
        }
    }

    /** One snapshot of the live sessions; synchronized so an older snapshot never overwrites a newer one. */
    @Synchronized
    private fun publishSessions() {
        _sessions.value = live.values.associate { it.fingerprint to it.info() }
    }

    /** Re-sign and publish the current owner choices after compute or storage consent changes. */
    fun refreshCapabilities() {
        val signed = MeshCapabilityManifest.issue(identity, policy(), clock(), storagePolicy())
        val status = runCatching { worker.status().put("runningTasks", runningIncoming.get()) }.getOrElse { JSONObject() }
        live.values.forEach { session ->
            runCatching {
                session.send(MeshProtocol.message(
                    "status", "profile" to status,
                    "manifest" to signed.manifest.toJson(), "manifestSig" to signed.signature
                ))
            }
        }
    }

    private suspend fun heartbeat(session: Session) {
        while (scope.isActive && !session.connection.isClosed && live[session.fingerprint] === session) {
            delay(HEARTBEAT_MS)
            if (ping(session.fingerprint) == null && live[session.fingerprint] === session) {
                session.close("Нет ответа на heartbeat.")
            }
        }
    }

    private fun readLoop(session: Session) {
        try {
            while (!session.connection.isClosed) {
                val message = MeshProtocol.read(session.input)
                handle(session, message)
            }
        } catch (_: Exception) {
            // closed or timed out
        } finally {
            session.pairingInvite?.let { invite ->
                if (pendingPairings[invite] === session) failPairing(invite, "Соединение оборвалось до подтверждения.")
            }
            session.close()
        }
    }

    private fun handle(session: Session, message: JSONObject) {
        when (message.getString("t")) {
            "ping" -> session.send(MeshProtocol.message("pong", "n" to message.optLong("n")))
            "pong" -> session.pongs.remove(message.optLong("n"))?.complete(System.nanoTime())
            "bye" -> session.close()
            "pair_confirm" -> synchronized(session) {
                val invite = session.pairingInvite ?: return
                _pairing.update { current -> if (current?.inviteId == invite) current.copy(remoteConfirmed = true) else current }
                maybeCompletePairing(invite)
            }
            "pair_reject" -> session.pairingInvite?.let { failPairing(it, message.optString("reason", "Другой телефон отклонил сопряжение.")) }
            else -> {
                // A reply to pair_confirm must wait for the local trust commit.
                synchronized(session) {
                    if (!session.trusted) throw MeshProtocol.ProtocolException("Устройство не сопряжено.")
                }
                handleTrusted(session, message)
            }
        }
    }

    private fun handleTrusted(session: Session, message: JSONObject) {
        val id = message.optString("id")
        when (message.getString("t")) {
            "status_request" -> {
                val signed = MeshCapabilityManifest.issue(identity, policy(), clock(), storagePolicy())
                val status = worker.status().put("runningTasks", runningIncoming.get())
                session.send(
                    MeshProtocol.message(
                        "status", "profile" to status,
                        "manifest" to signed.manifest.toJson(), "manifestSig" to signed.signature
                    )
                )
            }
            "status" -> {
                message.optJSONObject("profile")?.let { session.capabilities = it }
                val manifest = verifyManifest(session, message)
                session.manifest = manifest
                session.manifestReceivedAtMs = clock()
                publishSessions()
                scope.launch { flushQueuedOmniMem(session) }
            }
            "task" -> acceptTask(session, message)
            "task_cancel" -> {
                val capsule = incomingCapsules[id]
                if (capsule != null && capsule.attempt == message.optInt("attempt") && capsule.fencingToken == message.optString("fence")) {
                    incomingJobs[id]?.cancel()
                }
            }
            "task_accept" -> {
                val capsule = session.outgoingCapsules[id] ?: return
                if (capsule.attempt == message.optInt("attempt") && capsule.fencingToken == message.optString("fence")) {
                    update(id) { it.copy(status = MeshTaskRecord.Status.ACCEPTED) }
                }
            }
            "task_progress" -> {
                val capsule = session.outgoingCapsules[id] ?: return
                val checkpoint = MeshTaskCheckpoint.parse(message.getJSONObject("checkpoint"))
                if (checkpoint.taskId != capsule.id || checkpoint.attempt != capsule.attempt || checkpoint.fencingToken != capsule.fencingToken) return
                if (checkpoint.note != message.optString("note") || !checkpoint.verify(session.peerCertificate, capsule)) {
                    throw MeshProtocol.ProtocolException("Подпись checkpoint не прошла проверку.")
                }
                val previous = session.checkpointSequences[id] ?: 0
                if (checkpoint.sequence > previous) {
                    session.checkpointSequences[id] = checkpoint.sequence
                    update(id) {
                        it.copy(status = MeshTaskRecord.Status.RUNNING, note = checkpoint.note, checkpointSequence = checkpoint.sequence)
                    }
                }
            }
            "task_result" -> {
                val capsule = session.outgoingCapsules[id] ?: return
                val output = message.getString("output")
                val proof = MeshTaskResultProof.parse(message.getJSONObject("proof"))
                if (proof.taskId != capsule.id || proof.attempt != capsule.attempt || proof.fencingToken != capsule.fencingToken) return
                if (!proof.verify(session.peerCertificate, capsule, output)) {
                    throw MeshProtocol.ProtocolException("Подпись или digest результата не прошли проверку.")
                }
                session.waiting[id]?.complete(message)
            }
            "task_reject" -> {
                val capsule = session.outgoingCapsules[id] ?: return
                if (capsule.attempt == message.optInt("attempt") && capsule.fencingToken == message.optString("fence")) {
                    update(id) {
                        it.copy(
                            status = if (message.optString("code") == "failed") MeshTaskRecord.Status.FAILED else MeshTaskRecord.Status.REJECTED,
                            note = message.optString("reason"), finishedAt = clock()
                        )
                    }
                    session.waiting[id]?.complete(message)
                }
            }
            "group_create" -> acceptGroup(session, message)
            "group_ack" -> session.groupAcks.remove(id)?.complete(true)
            "chat_message" -> acceptMessage(session, message)
            "chat_ack" -> session.messageAcks.remove(id)?.complete(true)
            "blob_begin" -> acceptBlobBegin(session, message)
            "blob_chunk" -> acceptBlobChunk(session, message)
            "blob_manifest_request" -> serveBlobManifest(session, message)
            "blob_chunk_request" -> serveBlobChunk(session, message)
            "blob_ack", "blob_reject", "blob_manifest", "blob_payload" ->
                session.storageAcks.remove(message.getString("request"))?.complete(message)
            "error" -> session.close(message.optString("reason"))
            else -> throw MeshProtocol.ProtocolException("Неожиданное сообщение.")
        }
    }

    private fun acceptBlobBegin(session: Session, message: JSONObject) {
        val requestId = message.getString("request")
        try {
            val store = omniMem ?: throw IllegalStateException("OMNIMEM store недоступен на этом узле.")
            val localPolicy = storagePolicy()
            require(localPolicy.enabled && localPolicy.quotaBytes > 0) { "Владелец отключил приём OMNIMEM-реплик." }
            require(trust.trusted(session.fingerprint) != null) { "Отправитель больше не доверенный." }
            val (manifest, signature) = MeshOmniMemManifest.parse(message.getJSONObject("manifest"))
            require(manifest.ownerFingerprint == session.fingerprint) { "Манифест OMNIMEM подписан не отправителем TLS." }
            store.beginReplica(manifest, signature, session.peerCertificate, localPolicy)
            session.send(MeshProtocol.message("blob_ack", "request" to requestId, "object" to manifest.objectId, "complete" to false))
        } catch (error: Exception) {
            session.send(MeshProtocol.message("blob_reject", "request" to requestId, "reason" to (error.message ?: "Узел отказал в приёме реплики.").take(300)))
        }
    }

    private fun acceptBlobChunk(session: Session, message: JSONObject) {
        val requestId = message.getString("request")
        try {
            val store = omniMem ?: throw IllegalStateException("OMNIMEM store недоступен на этом узле.")
            val localPolicy = storagePolicy()
            require(localPolicy.enabled && localPolicy.quotaBytes > 0) { "Владелец отключил приём OMNIMEM-реплик." }
            require(trust.trusted(session.fingerprint) != null) { "Отправитель больше не доверенный." }
            val encrypted = Base64.getDecoder().decode(message.getString("data"))
            store.putReplicaChunk(message.getString("object"), session.peerCertificate, message.getInt("index"), encrypted, localPolicy)
            val complete = store.list().firstOrNull { it.manifest.objectId == message.getString("object") }?.complete == true
            session.send(MeshProtocol.message("blob_ack", "request" to requestId, "object" to message.getString("object"), "complete" to complete))
        } catch (error: Exception) {
            session.send(MeshProtocol.message("blob_reject", "request" to requestId, "reason" to (error.message ?: "Чанк OMNIMEM отклонён.").take(300)))
        }
    }

    private fun serveBlobManifest(session: Session, message: JSONObject) {
        val requestId = message.getString("request")
        try {
            val localPolicy = storagePolicy()
            require(localPolicy.enabled && localPolicy.quotaBytes > 0) { "Владелец отключил обслуживание OMNIMEM-реплик." }
            require(trust.trusted(session.fingerprint) != null) { "Запрашивающий узел больше не доверенный." }
            val objectId = message.getString("object")
            val store = omniMem ?: throw IllegalStateException("OMNIMEM store недоступен на этом узле.")
            val replica = store.replicaForOwner(objectId, session.fingerprint)
                ?: throw IllegalArgumentException("Полная реплика этого объекта для владельца не найдена.")
            session.send(MeshProtocol.message("blob_manifest", "request" to requestId, "object" to objectId,
                "manifest" to replica.manifest.toJson(replica.signature)))
        } catch (error: Exception) {
            audit("omnimem-read-denied", "${session.peerName}: ${error.message ?: "запрос реплики отклонён"}")
            session.send(MeshProtocol.message("blob_reject", "request" to requestId,
                "reason" to (error.message ?: "Реплика отказала в чтении манифеста.").take(300)))
        }
    }

    private fun serveBlobChunk(session: Session, message: JSONObject) {
        val requestId = message.getString("request")
        try {
            val localPolicy = storagePolicy()
            require(localPolicy.enabled && localPolicy.quotaBytes > 0) { "Владелец отключил обслуживание OMNIMEM-реплик." }
            require(trust.trusted(session.fingerprint) != null) { "Запрашивающий узел больше не доверенный." }
            val objectId = message.getString("object")
            val index = message.getInt("index")
            val store = omniMem ?: throw IllegalStateException("OMNIMEM store недоступен на этом узле.")
            require(store.replicaForOwner(objectId, session.fingerprint) != null) {
                "Реплика доступна только узлу, подписавшему её манифест."
            }
            val bytes = store.encryptedChunk(objectId, index)
            session.send(MeshProtocol.message("blob_payload", "request" to requestId, "object" to objectId,
                "index" to index, "data" to Base64.getEncoder().encodeToString(bytes)))
        } catch (error: Exception) {
            session.send(MeshProtocol.message("blob_reject", "request" to requestId,
                "reason" to (error.message ?: "Реплика отказала в чтении чанка.").take(300)))
        }
    }

    private fun acceptTask(session: Session, message: JSONObject) {
        val id = message.getString("id")
        val capsule = try {
            MeshTaskCapsule.parse(message.getJSONObject("capsule"))
        } catch (error: Exception) {
            throw MeshProtocol.ProtocolException("Task Capsule неверна: ${error.message ?: "ошибка разбора"}")
        }
        val op = MeshOp.byWire(message.getString("op")) ?: return
        val params = message.optJSONObject("params") ?: JSONObject()
        if (capsule.id != id || capsule.op != op || !capsule.matchesInput(op, params) ||
            !capsule.verify(session.peerCertificate, identity.fingerprint, clock())) {
            throw MeshProtocol.ProtocolException("Подпись, владелец, срок или входные поля Task Capsule не прошли проверку.")
        }
        val peer = trust.trusted(session.fingerprint)
        val promptChars = params.optString("prompt").length
        val denial = when {
            peer == null -> "Устройство больше не доверенное."
            op !in peer.grants -> "У этого устройства нет разрешения на «${op.title}»."
            capsule.requesterFingerprint != session.fingerprint -> "Task Capsule подписана не сопряжённым узлом."
            else -> (policy().evaluate(op, promptChars, worker.deviceState(runningIncoming.get())) as? MeshPolicy.Verdict.Deny)?.reason
        }
        if (denial != null) {
            session.send(MeshProtocol.message(
                "task_reject", "id" to id, "reason" to denial, "code" to "denied",
                "attempt" to capsule.attempt, "fence" to capsule.fencingToken
            ))
            record(MeshTaskRecord(
                id, false, session.peerName, op, MeshTaskRecord.Status.REJECTED, denial, clock(), clock(),
                attempt = capsule.attempt, fencingToken = capsule.fencingToken, requestDigest = capsule.requestDigest(),
                maxAttempts = capsule.maxAttempts
            ))
            audit("task-denied", "${session.peerName}: ${op.wire} — $denial")
            return
        }

        synchronized(incomingCapsules) {
            val latest = incomingCapsules[id]
            val history = _tasks.value.firstOrNull { it.id == id && !it.outgoing }
            val previousAttempt = latest?.attempt ?: history?.attempt
            val previousFence = latest?.fencingToken ?: history?.fencingToken
            val previousDigest = latest?.requestDigest() ?: history?.requestDigest
            val previousMaxAttempts = latest?.maxAttempts ?: history?.maxAttempts
            val sameRequest = previousDigest.isNullOrEmpty().not() && previousDigest == capsule.requestDigest()
            when {
                latest != null && capsule.attempt < latest.attempt -> {
                    rejectTask(session, capsule, "Устаревший номер попытки.", "stale"); return
                }
                !sameRequest && (latest != null || history != null) -> {
                    rejectTask(session, capsule, "ID задачи уже использован для другого запроса.", "conflict"); return
                }
                previousAttempt != null && capsule.attempt < previousAttempt -> {
                    rejectTask(session, capsule, "Устаревший номер попытки.", "stale"); return
                }
                previousAttempt != null && capsule.attempt == previousAttempt && previousFence == capsule.fencingToken -> {
                    if (incomingJobs[id]?.isActive == true && incomingSessions[id] === session) {
                        session.send(MeshProtocol.message("task_accept", "id" to id, "attempt" to capsule.attempt, "fence" to capsule.fencingToken))
                    } else if (incomingJobs[id]?.isActive == true) {
                        rejectTask(session, capsule, "Эта попытка уже выполняется через другое соединение.", "duplicate")
                    } else {
                        rejectTask(session, capsule, "Эта попытка уже завершена; результат не запускается повторно.", "duplicate")
                    }
                    return
                }
                previousAttempt != null && capsule.attempt <= previousAttempt -> {
                    rejectTask(session, capsule, "Повторная попытка не получила новый fencing token.", "stale"); return
                }
                previousAttempt != null && capsule.fencingToken == previousFence -> {
                    rejectTask(session, capsule, "Повторная попытка использовала старый fencing token.", "stale"); return
                }
                previousAttempt != null && capsule.maxAttempts != previousMaxAttempts -> {
                    rejectTask(session, capsule, "Лимит попыток задачи изменился.", "conflict"); return
                }
            }
            incomingJobs[id]?.cancel()
            incomingSessions[id]?.running?.remove(id)
            incomingSessions[id] = session
            incomingCapsules[id] = capsule
        }
        session.send(MeshProtocol.message("task_accept", "id" to id, "attempt" to capsule.attempt, "fence" to capsule.fencingToken))
        record(MeshTaskRecord(
            id, false, session.peerName, op, MeshTaskRecord.Status.RUNNING, startedAt = clock(),
            attempt = capsule.attempt, fencingToken = capsule.fencingToken, requestDigest = capsule.requestDigest(),
            maxAttempts = capsule.maxAttempts
        ))
        runningIncoming.incrementAndGet()
        val checkpoints = AtomicInteger(0)
        val job = scope.launch {
            try {
                val remainingLeaseMs = (capsule.leaseUntilMs - clock()).coerceAtLeast(1)
                val output = withTimeout(remainingLeaseMs) {
                    worker.run(op, params) { note ->
                        runCatching {
                            val checkpoint = MeshTaskCheckpoint.issue(identity, capsule, checkpoints.incrementAndGet(), clock(), note)
                            session.send(MeshProtocol.message(
                                "task_progress", "id" to id, "note" to checkpoint.note, "checkpoint" to checkpoint.toJson()
                            ))
                        }
                    }
                }
                val maxOutputChars = if (op == MeshOp.NODE_STATUS) 64_000 else
                    MeshCapabilityManifest.issue(identity, policy(), clock()).manifest.maxOutputChars
                if (output.length > minOf(64_000, maxOutputChars)) throw IllegalStateException("Результат превысил разрешённый лимит узла.")
                val proof = MeshTaskResultProof.issue(identity, capsule, output, clock())
                session.send(MeshProtocol.message("task_result", "id" to id, "output" to output, "proof" to proof.toJson()))
                updateCapsuleRecord(capsule) { it.copy(status = MeshTaskRecord.Status.DONE, output = output.take(4_000), finishedAt = clock()) }
            } catch (cancel: CancellationException) {
                runCatching { session.send(MeshProtocol.message(
                    "task_reject", "id" to id, "reason" to "Задача отменена.", "code" to "cancelled",
                    "attempt" to capsule.attempt, "fence" to capsule.fencingToken
                )) }
                updateCapsuleRecord(capsule) { it.copy(status = MeshTaskRecord.Status.CANCELLED, finishedAt = clock()) }
            } catch (error: Exception) {
                val reason = (error.message ?: error.javaClass.simpleName).take(280)
                runCatching { session.send(MeshProtocol.message(
                    "task_reject", "id" to id, "reason" to reason, "code" to "failed",
                    "attempt" to capsule.attempt, "fence" to capsule.fencingToken
                )) }
                updateCapsuleRecord(capsule) { it.copy(status = MeshTaskRecord.Status.FAILED, note = reason, finishedAt = clock()) }
            } finally {
                runningIncoming.decrementAndGet()
                session.running.remove(id)
                synchronized(incomingCapsules) {
                    if (incomingCapsules[id] == capsule) {
                        incomingJobs.remove(id)
                        incomingSessions.remove(id, session)
                    }
                }
            }
        }
        session.running[id] = job
        synchronized(incomingCapsules) {
            if (incomingCapsules[id] == capsule) incomingJobs[id] = job else job.cancel()
        }
    }

    private fun rejectTask(session: Session, capsule: MeshTaskCapsule, reason: String, code: String) {
        session.send(MeshProtocol.message(
            "task_reject", "id" to capsule.id, "reason" to reason, "code" to code,
            "attempt" to capsule.attempt, "fence" to capsule.fencingToken
        ))
    }

    private fun updateCapsuleRecord(capsule: MeshTaskCapsule, change: (MeshTaskRecord) -> MeshTaskRecord) {
        update(capsule.id) { task ->
            if (!task.outgoing && task.attempt == capsule.attempt && task.fencingToken == capsule.fencingToken) change(task) else task
        }
    }

    private fun record(task: MeshTaskRecord) {
        val next = _tasks.updateAndGet { list -> (listOf(task) + list.filterNot { it.id == task.id && it.outgoing == task.outgoing }).take(HISTORY_SIZE) }
        trust.saveTasks(next)
        pruneIncomingTaskState()
    }

    private fun pruneIncomingTaskState() {
        val retainedIds = _tasks.value.asSequence().filterNot { it.outgoing }.take(HISTORY_SIZE).map { it.id }.toSet()
        incomingCapsules.keys.toList().filter { it !in retainedIds && incomingJobs[it]?.isActive != true }.forEach { id ->
            incomingCapsules.remove(id)
            incomingSessions.remove(id)
        }
    }

    private fun update(id: String, change: (MeshTaskRecord) -> MeshTaskRecord) {
        var persistedStateChanged = false
        val next = _tasks.updateAndGet { list ->
            list.map { task ->
                if (task.id != id) task else change(task).also {
                    persistedStateChanged = persistedStateChanged || it.status != task.status ||
                        it.note != task.note || it.checkpointSequence != task.checkpointSequence ||
                        it.attempt != task.attempt || it.fencingToken != task.fencingToken
                }
            }
        }
        if (persistedStateChanged) trust.saveTasks(next)
    }

    private fun acceptGroup(session: Session, message: JSONObject) {
        val group = MeshGroup.parse(message.getJSONObject("group"))
        require(group.creatorFingerprint == session.fingerprint && group.verify(session.peerCertificate)) {
            "Подпись или владелец группы не прошли проверку."
        }
        require(identity.fingerprint in group.members && session.fingerprint in group.members) {
            "Приглашение в группу не включает этот узел или отправителя."
        }
        val previous = _groups.value.firstOrNull { it.id == group.id }
        require(previous == null || (previous.creatorFingerprint == group.creatorFingerprint &&
            (group.revision > previous.revision || group.canonical().contentEquals(previous.canonical())))) {
            "Версия группы откатилась или сменился её владелец."
        }
        saveGroup(group)
        session.send(MeshProtocol.message("group_ack", "id" to group.id))
    }

    private fun acceptMessage(session: Session, message: JSONObject) {
        val envelope = MeshMessageEnvelope.parse(message.getJSONObject("envelope"))
        require(envelope.id == message.optString("id")) { "ID сообщения не совпадает с envelope." }
        require(envelope.senderFingerprint == session.fingerprint && envelope.recipientFingerprint == identity.fingerprint) {
            "Envelope Messenger адресован другому узлу."
        }
        // Decrypt and authenticate before acknowledging or storing. A relay cannot inject plaintext.
        messageText(envelope)
        val alreadyStored = _messages.value.any {
            it.envelope.id == envelope.id && it.envelope.recipientFingerprint == identity.fingerprint
        }
        if (!alreadyStored) saveMessage(MeshStoredMessage(envelope, MeshMessageStatus.RECEIVED, clock()))
        session.send(MeshProtocol.message("chat_ack", "id" to envelope.id))
    }

    @Synchronized
    private fun saveGroup(group: MeshGroup) {
        val next = (_groups.value.filterNot { it.id == group.id } + group).takeLast(32)
        _groups.value = next
        trust.saveGroups(next)
    }

    @Synchronized
    private fun saveMessage(message: MeshStoredMessage) {
        val envelope = message.envelope
        val current = _messages.value
        val index = current.indexOfFirst {
            it.envelope.id == envelope.id && it.envelope.recipientFingerprint == envelope.recipientFingerprint
        }
        val next = if (index >= 0) current.toMutableList().also { it[index] = message }
        else (current + message).takeLast(80)
        _messages.value = next
        trust.saveMessages(next)
    }

    @Synchronized
    private fun updateMessage(id: String, recipient: String, status: MeshMessageStatus) {
        val next = _messages.value.map { item ->
            if (item.envelope.id == id && item.envelope.recipientFingerprint == recipient) item.copy(status = status, updatedAtMs = clock()) else item
        }
        _messages.value = next
        trust.saveMessages(next)
    }

    private suspend fun deliverMessage(session: Session, envelope: MeshMessageEnvelope): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val prior = session.messageAcks.putIfAbsent(envelope.id, deferred)
        val waiting = prior ?: deferred
        if (prior == null) {
            try {
                session.send(MeshProtocol.message("chat_message", "id" to envelope.id, "envelope" to envelope.toJson()))
            } catch (_: Exception) {
                session.messageAcks.remove(envelope.id, deferred)
                updateMessage(envelope.id, envelope.recipientFingerprint, MeshMessageStatus.QUEUED)
                return false
            }
        }
        val accepted = withTimeoutOrNull(8_000) { waiting.await() } == true
        if (accepted) updateMessage(envelope.id, envelope.recipientFingerprint, MeshMessageStatus.SENT)
        else updateMessage(envelope.id, envelope.recipientFingerprint, MeshMessageStatus.QUEUED)
        if (prior == null) session.messageAcks.remove(envelope.id, deferred)
        return accepted
    }

    private suspend fun deliverGroup(session: Session, group: MeshGroup): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val prior = session.groupAcks.putIfAbsent(group.id, deferred)
        val waiting = prior ?: deferred
        if (prior == null) {
            try {
                session.send(MeshProtocol.message("group_create", "group" to group.toJson()))
            } catch (_: Exception) {
                session.groupAcks.remove(group.id, deferred)
                return false
            }
        }
        val accepted = withTimeoutOrNull(8_000) { waiting.await() } == true
        if (prior == null) session.groupAcks.remove(group.id, deferred)
        return accepted
    }

    private suspend fun flushQueuedGroups(session: Session) {
        _groups.value.filter { it.creatorFingerprint == identity.fingerprint && session.fingerprint in it.members }
            .forEach { deliverGroup(session, it) }
    }

    private suspend fun flushQueuedMessages(session: Session) {
        _messages.value.filter {
            it.status == MeshMessageStatus.QUEUED && it.envelope.recipientFingerprint == session.fingerprint
        }.forEach { deliverMessage(session, it.envelope) }
    }

    private fun decodeMessagePublicKey(encoded: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encoded)))

    /** Forget finished and failed tasks (the security log stays). */
    fun clearHistory() {
        val next = _tasks.updateAndGet { list -> list.filter { it.status in UNFINISHED } }
        trust.saveTasks(next)
    }

    private fun audit(kind: String, text: String) = trust.audit(MeshAuditEvent(clock(), kind, text))

    companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val HANDSHAKE_TIMEOUT_MS = 20_000
        const val IDLE_TIMEOUT_MS = 50_000
        const val HEARTBEAT_MS = 15_000L
        const val HISTORY_SIZE = 60
        val UNFINISHED = setOf(MeshTaskRecord.Status.SENT, MeshTaskRecord.Status.ACCEPTED, MeshTaskRecord.Status.RUNNING)
        const val PAIRING_TIMEOUT_MS = 120_000L
    }
}
