package ai.hybrid.commandcenter.mesh

import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files

/** A worker that answers like a real one would, so tasks travel the real wire. */
private class EchoWorker(private val label: String, private val cores: Int = 4, private val ramFreeMb: Int = 2_048) : MeshWorker {
    @Volatile var charging = true
    override fun status(): JSONObject = JSONObject()
        .put("name", label).put("runtimes", "test").put("cores", cores).put("ramFreeMb", ramFreeMb)
        .put("battery", 80).put("charging", charging).put("thermal", 0).put("onWifi", true)
        .put("acceptsTasks", true).put("profile", MeshProfile.PERFORMANCE.name).put("runningTasks", 0).put("core", "test model")
    override fun deviceState(running: Int) = MeshPolicy.DeviceState(80, charging, true, 0, running)
    override suspend fun run(op: MeshOp, params: JSONObject, progress: (String) -> Unit): String {
        progress("думаю")
        return when (op) {
            MeshOp.INFERENCE_RUN -> "$label ответил на: " + params.optString("prompt")
            MeshOp.NODE_STATUS -> status().toString()
            MeshOp.RUNTIME_BENCHMARK -> "ok"
        }
    }
}

private class FailFirstWorker(private val label: String) : MeshWorker {
    private val calls = java.util.concurrent.atomic.AtomicInteger()
    private val delegate = EchoWorker(label, cores = 8, ramFreeMb = 8_192)
    override fun status(): JSONObject = delegate.status()
    override fun deviceState(running: Int): MeshPolicy.DeviceState = delegate.deviceState(running)
    override suspend fun run(op: MeshOp, params: JSONObject, progress: (String) -> Unit): String {
        if (calls.getAndIncrement() == 0) throw IllegalStateException("injected first-attempt failure")
        return delegate.run(op, params, progress)
    }
}

private class RecordingMeshTransport(identity: MeshIdentity) : MeshTransportAdapter {
    private val delegate = TlsTcpMeshTransport(identity)
    val listenCalls = java.util.concurrent.atomic.AtomicInteger()
    val acceptCalls = java.util.concurrent.atomic.AtomicInteger()
    val connectCalls = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var lastRequestedAddress: String? = null

    override fun listen(port: Int): MeshTransportListener {
        listenCalls.incrementAndGet()
        val listener = delegate.listen(port)
        return object : MeshTransportListener {
            override val localPort: Int get() = listener.localPort
            override fun accept(): MeshPendingConnection {
                acceptCalls.incrementAndGet()
                return listener.accept()
            }
            override fun close() = listener.close()
        }
    }

    override fun connect(
        address: String,
        expectedFingerprint: String,
        connectTimeoutMs: Int,
        handshakeTimeoutMs: Int
    ): MeshTransportConnection {
        connectCalls.incrementAndGet()
        lastRequestedAddress = address
        return delegate.connect(address, expectedFingerprint, connectTimeoutMs, handshakeTimeoutMs)
    }
}

@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MeshNodeTest {
    private val nodes = mutableListOf<MeshNode>()

    private fun node(name: String, profile: MeshProfile = MeshProfile.PERFORMANCE, worker: MeshWorker = EchoWorker(name)): Pair<MeshNode, InMemoryTrustStore> {
        val trust = InMemoryTrustStore()
        var policy = MeshPolicy.of(profile).let {
            if (profile == MeshProfile.OFF) it else it.copy(consentVersion = MeshPolicy.CONSENT_VERSION)
        }
        val node = MeshNode(SoftwareIdentity.generate(), trust, worker, { name }, { policy })
        nodes += node
        return node to trust
    }

    @After fun tearDown() = nodes.forEach { it.shutdown() }

    @Test fun unknownTransportRouteIsNotPrivateByDefault() {
        assertFalse(MeshAddresses.isPrivateRoute(null))
        assertTrue(MeshAddresses.isPrivate(java.net.InetAddress.getByName("192.168.10.4")))
        assertFalse(MeshAddresses.isPrivate(java.net.InetAddress.getByName("203.0.113.8")))
    }

    private suspend fun <T> await(timeoutMs: Long = 15_000, read: () -> T?): T = withTimeout(timeoutMs) {
        var value = read()
        while (value == null) {
            delay(20)
            value = read()
        }
        value
    }

    @Test fun nodeUsesInjectedTransportForListeningAcceptAndReconnect() = runBlocking {
        val identity = SoftwareIdentity.generate("Transport Owner")
        val transport = RecordingMeshTransport(identity)
        val ownerTrust = InMemoryTrustStore()
        val owner = MeshNode(
            identity, ownerTrust, EchoWorker("Owner"), { "Transport Owner" },
            { MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION) },
            transport = transport
        )
        nodes += owner
        val (joiner, _) = node("Joiner")
        joiner.start(0)
        pair(owner, joiner)
        assertTrue(transport.listenCalls.get() > 0)
        assertTrue(transport.acceptCalls.get() > 0)

        owner.disconnect(joiner.identity.fingerprint)
        await { if (owner.sessions.value.containsKey(joiner.identity.fingerprint)) null else Unit }
        val returned = owner.runRemote(joiner.identity.fingerprint, MeshOp.RUNTIME_BENCHMARK, JSONObject())
        assertTrue(returned.error ?: "transport adapter reconnect failed", returned.ok)
        assertTrue("outbound dialing also stays behind the adapter", transport.connectCalls.get() > 0)
    }

    @Test fun nodePassesOpaqueAddressesToTransportAdapter() = runBlocking {
        val identity = SoftwareIdentity.generate("Opaque Address Owner")
        val transport = RecordingMeshTransport(identity)
        val trust = InMemoryTrustStore()
        val peer = TrustedPeer(
            fingerprint = "b".repeat(64), deviceId = "NX-BBBB-BBBB", name = "Relay Peer", pairedAt = 1,
            grants = setOf(MeshOp.NODE_STATUS), addresses = listOf("veil://rendezvous/peer-1")
        )
        trust.save(peer)
        val owner = MeshNode(
            identity, trust, EchoWorker("Owner"), { "Opaque Address Owner" },
            { MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION) },
            transport = transport
        )
        nodes += owner

        assertTrue(runCatching { owner.connect(peer) }.isFailure)
        assertEquals("veil://rendezvous/peer-1", transport.lastRequestedAddress)
    }

    private fun pair(a: MeshNode, b: MeshNode): Unit = runBlocking {
        a.clearPairing()
        b.clearPairing()
        val port = a.start(0)
        val invite = MeshInvite.parse(a.createInvite(listOf("127.0.0.1:$port")).toLink())
        val joining = b.join(invite)
        val incoming = await {
            a.pairing.value?.takeIf {
                it.status == PairingState.Status.WAITING && it.incoming && it.inviteId == joining.inviteId
            }
        }
        assertEquals("both screens show the same code", joining.sas, incoming.sas)
        assertTrue(incoming.incoming)
        a.confirmPairing()
        b.confirmPairing()
        await { a.pairing.value?.takeIf { it.status == PairingState.Status.PAIRED } }
        await { b.pairing.value?.takeIf { it.status == PairingState.Status.PAIRED } }
        Unit
    }

    @Test fun twoPhonesPairOverMutualTlsAndRunARealTask() = runBlocking {
        val (a, trustA) = node("Телефон A")
        val (b, trustB) = node("Телефон B")
        pair(a, b)
        assertNotNull(trustA.trusted(b.identity.fingerprint))
        assertNotNull(trustB.trusted(a.identity.fingerprint))
        val session = await { b.sessions.value[a.identity.fingerprint] }
        assertTrue(session.tls, session.tls.startsWith("TLSv1.3"))
        assertEquals("the manifest is signed by the key pinned during pairing", a.identity.fingerprint, session.manifest?.fingerprint)
        assertTrue(session.manifest!!.operations.contains(MeshOp.INFERENCE_RUN))

        val outcome = b.runRemote(a.identity.fingerprint, MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "2+2"))
        assertTrue(outcome.error, outcome.ok)
        assertEquals("Телефон A ответил на: 2+2", outcome.output)
        val senderTask = b.tasks.value.first()
        assertEquals(1, senderTask.attempt)
        assertEquals(1, senderTask.maxAttempts)
        assertTrue(senderTask.fencingToken.isNotBlank())
        assertTrue(senderTask.requestDigest.matches(Regex("[0-9a-f]{64}")))
        assertTrue("worker sent a signed progress checkpoint", await { b.tasks.value.firstOrNull()?.takeIf { it.checkpointSequence > 0 } }.checkpointSequence > 0)
        assertEquals(MeshTaskRecord.Status.DONE, b.tasks.value.first().status)
        assertEquals(MeshTaskRecord.Status.DONE, await { a.tasks.value.firstOrNull { !it.outgoing && it.status == MeshTaskRecord.Status.DONE } }.status)
        assertNotNull("heartbeat ping measures a real round trip", b.ping(a.identity.fingerprint))
        assertNotNull(await { b.sessions.value[a.identity.fingerprint]?.capabilities })
    }

    @Test fun threePairedNodesExchangeSignedCapabilitiesAndRunWorkOverTheirOwnSessions() = runBlocking {
        val (coordinator, _) = node("Coordinator")
        val (phone, _) = node("Phone")
        val (desktop, _) = node("Desktop")
        phone.start(0)
        desktop.start(0)
        pair(coordinator, phone)
        pair(coordinator, desktop)

        val phoneSession = await { phone.sessions.value[coordinator.identity.fingerprint] }
        val desktopSession = await { desktop.sessions.value[coordinator.identity.fingerprint] }
        assertEquals(coordinator.identity.fingerprint, phoneSession.manifest?.fingerprint)
        assertEquals(coordinator.identity.fingerprint, desktopSession.manifest?.fingerprint)
        assertTrue(phoneSession.manifest!!.services.contains("compute"))
        assertTrue(desktopSession.manifest!!.operations.contains(MeshOp.INFERENCE_RUN))

        val fromPhone = phone.runRemote(coordinator.identity.fingerprint, MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "from phone"))
        val fromDesktop = desktop.runRemote(coordinator.identity.fingerprint, MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "from desktop"))
        assertTrue(fromPhone.error, fromPhone.ok)
        assertTrue(fromDesktop.error, fromDesktop.ok)
        assertEquals("Coordinator ответил на: from phone", fromPhone.output)
        assertEquals("Coordinator ответил на: from desktop", fromDesktop.output)
    }

    @Test fun threeNodesReplicateSignedOmniMemChunksOnlyToAConsentingTrustedPeer() = runBlocking {
        fun storedNode(
            name: String,
            enabled: Boolean,
            trust: InMemoryTrustStore = InMemoryTrustStore()
        ): Triple<MeshNode, MeshOmniMemFileStore, java.io.File> {
            val identity = SoftwareIdentity.generate(name)
            val root = Files.createTempDirectory("nexus-omni-$name").toFile()
            val store = MeshOmniMemFileStore(
                root, identity.fingerprint, MeshOmniMemTestKeyProtector()
            ) { 512 * 1024L }
            val sharing = MeshOmniMemPolicy(enabled, if (enabled) 512 * 1024L else 0L)
            val node = MeshNode(
                identity, trust, EchoWorker(name), { name },
                { MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION) },
                omniMem = store, storagePolicy = { sharing }
            )
            nodes += node
            return Triple(node, store, root)
        }

        val ownerTrust = InMemoryTrustStore()
        val (owner, ownerStore, ownerRoot) = storedNode("owner", enabled = false, trust = ownerTrust)
        val (replica, replicaStore, _) = storedNode("replica", enabled = true)
        val (noConsent, noConsentStore, _) = storedNode("no-consent", enabled = false)
        owner.start(0); val replicaPort = replica.start(0); noConsent.start(0)
        pair(owner, replica)
        pair(owner, noConsent)

        val clear = ByteArray(72 * 1024) { (it * 17).toByte() }
        val manifest = ownerStore.put(owner.identity, clear, "application/x-nexus-test")
        val receivedCaps = await { owner.sessions.value[replica.identity.fingerprint]?.manifest }
        assertTrue(receivedCaps!!.services.contains("storage"))
        assertEquals(512 * 1024L, receivedCaps.storageQuotaBytes)

        val replicated = owner.replicateOwnedObject(replica.identity.fingerprint, manifest.objectId)
        assertTrue(replicated.error ?: "replication failed", replicated.ok)
        assertEquals(3, replicated.chunksSent)
        val copy = replicaStore.list().single()
        assertTrue(copy.complete)
        assertEquals(manifest.chunkHashes, copy.manifest.chunkHashes)
        copy.manifest.chunkHashes.indices.forEach { index ->
            assertEquals(copy.manifest.chunkHashes[index], MeshOmniMemFileStore.sha256(replicaStore.encryptedChunk(manifest.objectId, index)))
        }
        runCatching { replicaStore.read(manifest.objectId, owner.identity.certificate) }
            .onSuccess { throw AssertionError("replica got the owner's local decryption key") }

        val denied = owner.replicateOwnedObject(noConsent.identity.fingerprint, manifest.objectId)
        assertFalse(denied.ok)
        assertTrue(denied.error ?: "expected storage capability denial", denied.error?.contains("не разрешил OMNIMEM", ignoreCase = true) == true)
        assertTrue(noConsentStore.list().isEmpty())

        val lostIndex = 1
        val lostHash = manifest.chunkHashes[lostIndex]
        val lostChunk = java.io.File(java.io.File(ownerRoot, "chunks/${lostHash.take(2)}"), lostHash)
        assertTrue("test setup must remove the local ciphertext chunk", lostChunk.delete())
        assertEquals(listOf(lostIndex), ownerStore.missingOwnedChunkIndices(manifest.objectId, owner.identity.certificate))
        val recovered = owner.restoreOwnedObject(manifest.objectId)
        assertTrue(recovered.error ?: "ciphertext recovery failed", recovered.ok)
        assertEquals(1, recovered.chunksRestored)
        assertArrayEquals(clear, ownerStore.read(manifest.objectId, owner.identity.certificate))

        // A user-requested transfer survives a real peer outage and flushes after a fresh mTLS session.
        replica.stop()
        val offline = owner.replicateOwnedObject(replica.identity.fingerprint, manifest.objectId)
        assertFalse(offline.ok)
        assertTrue(offline.error ?: "transfer should be durably queued", offline.queued)
        assertEquals(1, ownerTrust.omniMemTransfers().size)
        replica.start(replicaPort)
        owner.connect(ownerTrust.trusted(replica.identity.fingerprint)!!)
        await(timeoutMs = 30_000) {
            if (ownerTrust.omniMemTransfers().isEmpty() && replicaStore.list().singleOrNull()?.complete == true) Unit else null
        }
        assertTrue(ownerTrust.omniMemTransfers().isEmpty())
        assertTrue(replicaStore.list().single().complete)
    }

    @Test fun automaticOmniMemRecoveryFallsBackAcrossThreeTrustedNodes() = runBlocking {
        fun storedNode(
            name: String,
            trust: InMemoryTrustStore = InMemoryTrustStore()
        ): Triple<MeshNode, MeshOmniMemFileStore, java.io.File> {
            val identity = SoftwareIdentity.generate(name)
            val root = Files.createTempDirectory("nexus-omni-auto-$name").toFile()
            val store = MeshOmniMemFileStore(root, identity.fingerprint, MeshOmniMemTestKeyProtector()) { 512 * 1024L }
            val node = MeshNode(
                identity, trust, EchoWorker(name), { name },
                { MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION) },
                omniMem = store,
                storagePolicy = { MeshOmniMemPolicy(enabled = true, quotaBytes = 512 * 1024L) }
            )
            nodes += node
            return Triple(node, store, root)
        }

        val ownerTrust = InMemoryTrustStore()
        val ownerIdentity = SoftwareIdentity.generate("owner")
        val ownerRoot = Files.createTempDirectory("nexus-omni-auto-owner").toFile()
        val ownerStore = MeshOmniMemFileStore(ownerRoot, ownerIdentity.fingerprint, MeshOmniMemTestKeyProtector()) { 512 * 1024L }
        val owner = MeshNode(
            ownerIdentity, ownerTrust, EchoWorker("owner"), { "owner" },
            { MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION) },
            omniMem = ownerStore
        )
        nodes += owner
        val emptyTrust = InMemoryTrustStore()
        val (emptyReplica, _, _) = storedNode("a-empty-replica", emptyTrust)
        val (completeReplica, completeStore, _) = storedNode("z-complete-replica")
        owner.start(0); emptyReplica.start(0); completeReplica.start(0)
        pair(owner, emptyReplica)
        pair(owner, completeReplica)
        await { owner.sessions.value[emptyReplica.identity.fingerprint]?.manifest?.takeIf { "storage" in it.services } }
        await { owner.sessions.value[completeReplica.identity.fingerprint]?.manifest?.takeIf { "storage" in it.services } }

        val plain = ByteArray(9_000) { (it * 29).toByte() }
        val manifest = ownerStore.put(owner.identity, plain, "application/x-nexus-test")
        assertTrue(owner.replicateOwnedObject(completeReplica.identity.fingerprint, manifest.objectId).ok)
        assertTrue(completeStore.list().single().complete)

        val hash = manifest.chunkHashes.single()
        val localChunk = java.io.File(java.io.File(ownerRoot, "chunks/${hash.take(2)}"), hash)
        assertTrue("test setup must remove the local ciphertext chunk", localChunk.delete())
        ownerTrust.save(ownerTrust.trusted(emptyReplica.identity.fingerprint)!!.copy(lastSeenAt = 1L))
        ownerTrust.save(ownerTrust.trusted(completeReplica.identity.fingerprint)!!.copy(lastSeenAt = 1L))

        val recovered = owner.restoreOwnedObject(manifest.objectId)
        assertTrue(recovered.error ?: "automatic restore should continue after the first trusted peer has no object", recovered.ok)
        assertEquals(1, recovered.chunksRestored)
        assertTrue("the first signed-capability candidate must have been tried and denied", emptyTrust.auditLog().any { it.kind == "omnimem-read-denied" })
        assertArrayEquals(plain, ownerStore.read(manifest.objectId, owner.identity.certificate))
    }

    @Test fun omnimemTransferQueueSurvivesAndroidTrustStoreRecreation() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nexus_mesh_trust", 0).edit().clear().commit()
        val request = MeshOmniMemTransferRequest("a".repeat(64), "123e4567-e89b-42d3-a456-426614174000", 1234L)
        AndroidTrustStore(context).saveOmniMemTransfers(listOf(request))
        assertEquals(listOf(request), AndroidTrustStore(context).omniMemTransfers())
        assertTrue("malformed records do not become queued transfers", MeshOmniMemTransferCodec.decode("[{oops").isEmpty())
    }

    @Test fun nodeWithoutOwnerConsentAllowsStatusButRejectsComputeBeforeSendingIt() = runBlocking {
        val (owner, _) = node("Owner", MeshProfile.OFF)
        val (client, _) = node("Client")
        pair(owner, client)

        val status = client.runRemote(owner.identity.fingerprint, MeshOp.NODE_STATUS, JSONObject())
        assertTrue(status.error, status.ok)
        val task = client.runRemote(owner.identity.fingerprint, MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "secret"))
        assertFalse(task.ok)
        assertTrue(task.error ?: "expected an owner-consent denial", task.error?.contains("согласия владельца", ignoreCase = true) == true)
        assertTrue(owner.tasks.value.none { !it.outgoing && it.op == MeshOp.INFERENCE_RUN })
    }

    @Test fun essChoosesTheFastestEligiblePeerAndReportsTheExecutor() = runBlocking {
        val (slow, _) = node("Slow", worker = EchoWorker("Slow", cores = 2, ramFreeMb = 1_024))
        val (fast, _) = node("Fast", worker = EchoWorker("Fast", cores = 8, ramFreeMb = 8_192))
        val (client, _) = node("Client")
        pair(slow, client)
        pair(fast, client)

        val outcome = client.runOnBestRemote(MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "rank me"))
        assertTrue(outcome.error, outcome.ok)
        assertEquals("Fast ответил на: rank me", outcome.output)
        assertEquals(fast.identity.fingerprint, outcome.executorFingerprint)
        assertTrue(slow.tasks.value.none { !it.outgoing && it.op == MeshOp.INFERENCE_RUN })
    }

    @Test fun essRetriesOnSecondNodeWithSameLogicalDigestAndNewFence() = runBlocking {
        val (fast, _) = node("Fast", worker = FailFirstWorker("Fast"))
        val (fallback, _) = node("Fallback", worker = EchoWorker("Fallback", cores = 4, ramFreeMb = 4_096))
        val (client, _) = node("Client")
        pair(fast, client)
        pair(fallback, client)

        val result = client.runOnBestRemote(MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "retry this"))
        assertTrue(result.error, result.ok)
        assertEquals("Fallback ответил на: retry this", result.output)
        assertEquals(fallback.identity.fingerprint, result.executorFingerprint)
        val senderRecord = client.tasks.value.first()
        val firstAttempt = await { fast.tasks.value.firstOrNull { !it.outgoing && it.status == MeshTaskRecord.Status.FAILED } }
        val secondAttempt = await { fallback.tasks.value.firstOrNull { !it.outgoing && it.status == MeshTaskRecord.Status.DONE } }
        assertEquals(MeshTaskRecord.Status.FAILED, firstAttempt.status)
        assertEquals(2, senderRecord.attempt)
        assertEquals(2, senderRecord.maxAttempts)
        assertEquals(2, secondAttempt.attempt)
        assertNotEquals("failover must fence the previous execution", firstAttempt.fencingToken, secondAttempt.fencingToken)
        assertEquals("same logical request is retained across executor retries", firstAttempt.requestDigest, secondAttempt.requestDigest)
        assertEquals(firstAttempt.requestDigest, senderRecord.requestDigest)
    }

    @Test fun threePairedNodesExchangeEncryptedPersonalAndGroupMessages() = runBlocking {
        val (coordinator, _) = node("Coordinator")
        val (phone, _) = node("Phone")
        val (desktop, _) = node("Desktop")
        phone.start(0)
        desktop.start(0)
        pair(coordinator, phone)
        pair(coordinator, desktop)

        val privateText = "Личное сообщение только для телефона"
        val direct = coordinator.sendDirectMessage(phone.identity.fingerprint, privateText)
        assertTrue(direct.error ?: "direct message should be accepted", direct.accepted)
        assertEquals(1, direct.delivered)
        val personal = await {
            phone.messages.value.firstOrNull { it.envelope.id == direct.messageId && it.status == MeshMessageStatus.RECEIVED }
        }
        assertEquals(privateText, phone.messageText(personal.envelope))
        assertFalse(coordinator.messages.value.first { it.envelope.id == direct.messageId && it.status == MeshMessageStatus.LOCAL }
            .envelope.toJson().toString().contains(privateText))

        val group = coordinator.createGroup("NEXUS test room", setOf(phone.identity.fingerprint, desktop.identity.fingerprint))
        await { phone.groups.value.firstOrNull { it.id == group.id } }
        await { desktop.groups.value.firstOrNull { it.id == group.id } }
        val groupText = "Общее сообщение телефонам и ПК"
        val sent = coordinator.sendGroupMessage(group.id, groupText)
        assertTrue(sent.error ?: "group message should be accepted", sent.accepted)
        assertEquals(2, sent.delivered)
        val phoneCopy = await {
            phone.messages.value.firstOrNull { it.envelope.id == sent.messageId && it.status == MeshMessageStatus.RECEIVED }
        }
        val desktopCopy = await {
            desktop.messages.value.firstOrNull { it.envelope.id == sent.messageId && it.status == MeshMessageStatus.RECEIVED }
        }
        assertEquals(groupText, phone.messageText(phoneCopy.envelope))
        assertEquals(groupText, desktop.messageText(desktopCopy.envelope))

        val phonePort = phone.port.value ?: error("phone listener should remain active")
        phone.stop()
        coordinator.disconnect(phone.identity.fingerprint)
        val offlineText = "Поставлено в зашифрованную очередь"
        val queued = coordinator.sendDirectMessage(phone.identity.fingerprint, offlineText)
        assertEquals(0, queued.delivered)
        assertEquals(1, queued.queued)
        phone.start(phonePort)
        coordinator.connect(coordinator.peers.value.first { it.fingerprint == phone.identity.fingerprint })
        val deliveredLater = await {
            phone.messages.value.firstOrNull { it.envelope.id == queued.messageId && it.status == MeshMessageStatus.RECEIVED }
        }
        assertEquals(offlineText, phone.messageText(deliveredLater.envelope))
    }

    @Test fun theCiHostFlowWorksAgainstALocalPhone() = runBlocking {
        // the same code the emulator E2E runs on the CI host, against a «phone» whose owner taps the button
        val (phone, _) = node("Телефон", MeshProfile.BALANCED)
        val port = phone.start(0)
        val link = phone.createInvite(listOf("127.0.0.1:$port")).toLink()
        val owner = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            await(30_000) { phone.pairing.value?.takeIf { it.status == PairingState.Status.WAITING } }
            delay(300)
            phone.confirmPairing()
        }
        val out = java.io.File.createTempFile("mesh-result", ".txt")
        hostPeerFlow(link, "127.0.0.1:$port", out)
        owner.join()
        val log = out.readText()
        assertTrue(log, log.contains("paired; channel TLSv1.3"))
        assertTrue(log, log.contains("status ok=true"))
        assertTrue(log, log.contains("benchmark ok=true"))
        assertTrue(log, log.contains("answer: Телефон ответил на: Ответь одним предложением"))
        val done = phone.tasks.value.filter { !it.outgoing && it.status == MeshTaskRecord.Status.DONE }.map { it.op }.toSet()
        assertEquals(setOf(MeshOp.NODE_STATUS, MeshOp.RUNTIME_BENCHMARK, MeshOp.INFERENCE_RUN), done)
    }

    @Test fun pairedStateIsPublishedOnlyAfterTheSessionIsReady() = runBlocking {
        val (a, _) = node("A")
        val (b, _) = node("B")
        val readyWhenPaired = listOf(a, b).map { current ->
            // Observe inline at publication; waiting for sessions afterwards would hide the race.
            async(kotlinx.coroutines.Dispatchers.Unconfined) {
                val paired = current.pairing.first { it?.status == PairingState.Status.PAIRED }!!
                current.sessions.value.containsKey(paired.peerFingerprint)
            }
        }

        pair(a, b)

        readyWhenPaired.forEach {
            assertTrue("PAIRED must expose a ready session to observers immediately", it.await())
        }
    }

    @Test fun simultaneousConfirmationsNeverLoseEachOther() = runBlocking {
        // Both owners press «Код совпадает» at the same moment, many times over: no confirmation may be lost.
        repeat(12) { round ->
            val (a, _) = node("A$round")
            val (b, _) = node("B$round")
            val port = a.start(0)
            b.join(MeshInvite.parse(a.createInvite(listOf("127.0.0.1:$port")).toLink()))
            await { a.pairing.value }
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val jobs = listOf(a, b).map { n ->
                kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Default) { gate.await(); n.confirmPairing() }
            }
            gate.complete(Unit)
            jobs.forEach { it.join() }
            await(10_000) { a.pairing.value?.takeIf { it.status == PairingState.Status.PAIRED } }
            await(10_000) { b.pairing.value?.takeIf { it.status == PairingState.Status.PAIRED } }
            a.shutdown(); b.shutdown()
        }
    }

    @Test fun theInviterCallsTheJoinerBackOnItsListeningPort() = runBlocking {
        val (a, trustA) = node("A")
        val (b, _) = node("B")
        val bPort = b.start(0)
        pair(a, b)
        // not the joiner's ephemeral source port: the port it announced in hello
        assertEquals(listOf("127.0.0.1:$bPort"), trustA.trusted(b.identity.fingerprint)!!.addresses)
        a.disconnect(b.identity.fingerprint)
        await { if (a.sessions.value.containsKey(b.identity.fingerprint)) null else Unit }
        // roles are not fixed: the phone that invited now dials the other one and gives it work
        val outcome = a.runRemote(b.identity.fingerprint, MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "обратно"))
        assertTrue(outcome.error, outcome.ok)
        assertEquals("B ответил на: обратно", outcome.output)
        assertTrue(await { a.sessions.value[b.identity.fingerprint] }.outgoing)
    }

    @Test fun taskHistorySurvivesARestartAndUnfinishedTasksAreMarkedInterrupted() = runBlocking {
        val (a, _) = node("Телефон A")
        val (b, trustB) = node("Телефон B")
        pair(a, b)
        assertTrue(b.runRemote(a.identity.fingerprint, MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "привет")).ok)
        // simulate a task that was still running when the app died
        val running = MeshTaskRecord("dead1", true, "Телефон A", MeshOp.RUNTIME_BENCHMARK, MeshTaskRecord.Status.RUNNING, startedAt = 1_000)
        trustB.saveTasks(listOf(running) + trustB.tasks())

        val restarted = MeshNode(b.identity, trustB, EchoWorker("B"), { "Телефон B" }, { MeshPolicy.of(MeshProfile.BALANCED).copy(consentVersion = MeshPolicy.CONSENT_VERSION) })
        nodes += restarted
        val history = restarted.tasks.value
        val done = history.first { it.op == MeshOp.INFERENCE_RUN }
        assertEquals(MeshTaskRecord.Status.DONE, done.status)
        assertEquals("Телефон A ответил на: привет", done.output)
        val dead = history.first { it.id == "dead1" }
        assertEquals("a task cannot keep «running» after a restart", MeshTaskRecord.Status.FAILED, dead.status)
        assertTrue(dead.note, dead.note.contains("Прервано"))

        restarted.clearHistory()
        assertTrue(restarted.tasks.value.isEmpty())
        assertTrue(trustB.tasks().isEmpty())
    }

    @Test fun onlyLocalCoresServeOtherPhonesByDefault() {
        assertTrue(MeshPolicy.isLocalCore("ON_DEVICE_LLAMA_CPP", ""))
        assertTrue(MeshPolicy.isLocalCore("OLLAMA", "http://192.168.1.20:11434"))
        assertTrue(MeshPolicy.isLocalCore("OLLAMA", "http://100.101.7.8:11434"))
        assertTrue(MeshPolicy.isLocalCore("OPENAI_COMPATIBLE", "http://localhost:1234/v1"))
        assertTrue(MeshPolicy.isLocalCore("OLLAMA", "http://[fd7a:115c:a1e0::1]:11434"))
        assertFalse("a public server is a cloud", MeshPolicy.isLocalCore("OPENAI_COMPATIBLE", "https://8.8.8.8/v1"))
        assertFalse("a DNS name could point anywhere", MeshPolicy.isLocalCore("OLLAMA", "https://ollama.example.com"))
        assertFalse(MeshPolicy.isLocalCore("OPENAI", "https://api.openai.com/v1"))
        assertFalse(MeshPolicy.of(MeshProfile.BALANCED).allowCloudCore)
    }

    @Test fun storedHistoryIsTrimmedAndRoundTrips() {
        val long = "я".repeat(5_000)
        val task = MeshTaskRecord(
            "t1", false, "Pixel", MeshOp.NODE_STATUS, MeshTaskRecord.Status.DONE, "заметка", 10, 20, long,
            attempt = 2, fencingToken = "fence-token-00000002", requestDigest = "a".repeat(64),
            checkpointSequence = 3, maxAttempts = 3
        )
        val back = TaskHistoryCodec.decode(TaskHistoryCodec.encode(listOf(task))).single()
        assertEquals(TaskHistoryCodec.MAX_OUTPUT, back.output!!.length)
        assertEquals(task.copy(output = long.take(TaskHistoryCodec.MAX_OUTPUT)), back)
        assertTrue("garbage is ignored, not a crash", TaskHistoryCodec.decode("{oops").isEmpty())
    }

    @Test fun resourceGovernorRejectsWithAnHonestReason() = runBlocking {
        val worker = EchoWorker("A").apply { charging = false }
        val (a, _) = node("A", MeshProfile.MINIMAL, worker)
        val (b, _) = node("B")
        pair(a, b)
        val outcome = b.runRemote(a.identity.fingerprint, MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "hi"))
        assertFalse(outcome.ok)
        assertTrue(outcome.error, outcome.error!!.contains("зарядке"))
        assertEquals(MeshTaskRecord.Status.REJECTED, b.tasks.value.first().status)
    }

    @Test fun revokedPhoneCanNoLongerRunTasks() = runBlocking {
        val (a, _) = node("A")
        val (b, _) = node("B")
        pair(a, b)
        assertTrue(b.runRemote(a.identity.fingerprint, MeshOp.RUNTIME_BENCHMARK, JSONObject()).ok)
        a.revoke(b.identity.fingerprint)
        await { b.sessions.value[a.identity.fingerprint]?.let { null } ?: Unit }
        val after = b.runRemote(a.identity.fingerprint, MeshOp.RUNTIME_BENCHMARK, JSONObject(), timeoutMs = 10_000)
        assertFalse("a revoked device must be refused", after.ok)
    }

    @Test fun wrongSecretAndSwappedKeyAreRefused() = runBlocking {
        val (a, trustA) = node("A")
        val (c, _) = node("C")
        val port = a.start(0)
        val real = a.createInvite(listOf("127.0.0.1:$port"))
        // C forged the secret: the proof does not match, the inviter rejects.
        val forged = real.copy(secret = ByteArray(16) { 7 })
        c.join(forged)
        val failed = await { c.pairing.value?.takeIf { it.status == PairingState.Status.FAILED } }
        assertTrue(failed.error, failed.error!!.contains("Неверная ссылка"))
        assertNull(a.pairing.value?.takeIf { it.status == PairingState.Status.WAITING })
        assertTrue(trustA.auditLog().any { it.kind == "pair-denied" })
        // A link whose key was swapped (someone in the middle) fails at the TLS pin.
        val (d, _) = node("D")
        try {
            d.join(real.copy(fingerprint = d.identity.fingerprint.reversed()))
            fail("pinned key mismatch must abort")
        } catch (e: Exception) {
            assertTrue(e.message, e.message!!.contains("Ключ") || e.message!!.contains("недоступно"))
        }
    }

    @Test fun ownerMustConfirmOnBothPhones() = runBlocking {
        val (a, trustA) = node("A")
        val (b, trustB) = node("B")
        val port = a.start(0)
        val invite = a.createInvite(listOf("127.0.0.1:$port"))
        b.join(invite)
        await { a.pairing.value }
        a.confirmPairing()
        delay(300)
        assertNull("no trust until the second phone confirms too", trustA.trusted(b.identity.fingerprint))
        b.rejectPairing()
        await { a.pairing.value?.takeIf { it.status == PairingState.Status.FAILED } }
        assertNull(trustA.trusted(b.identity.fingerprint))
        assertNull(trustB.trusted(a.identity.fingerprint))
    }

    @Test fun aRevealThatBreaksItsCommitmentIsRefused() = runBlocking {
        val (a, trustA) = node("A")
        val port = a.start(0)
        val invite = a.createInvite(listOf("127.0.0.1:$port"))
        RawPeer(port).use { evil ->
            val promised = MeshProtocol.newNonce()
            val commit = MeshProtocol.commitment(invite.id, invite.fingerprint, evil.identity.fingerprint, promised)
            val proof = MeshProtocol.pairingProof(invite.secret, invite.id, invite.fingerprint, evil.identity.fingerprint, commit)
            evil.send(MeshProtocol.message("pair_request", "invite" to invite.id, "proof" to proof, "commit" to commit))
            assertEquals("pair_nonce", evil.read().getString("t"))
            // having seen the inviter's nonce, it tries to swap its own
            evil.send(MeshProtocol.message("pair_reveal", "nonce" to MeshProtocol.newNonce()))
            val answer = evil.read()
            assertEquals("pair_reject", answer.getString("t"))
            assertTrue(answer.optString("reason"), answer.optString("reason").contains("Проверка кода"))
        }
        assertNull("no code is ever shown for a broken commitment", a.pairing.value)
        assertTrue(trustA.auditLog().any { it.kind == "pair-denied" })
    }

    @Test fun aCopiedInviteCannotTakeOverAPairingInProgress() = runBlocking {
        val (a, _) = node("A")
        val (b, trustB) = node("B")
        val port = a.start(0)
        val invite = MeshInvite.parse(a.createInvite(listOf("127.0.0.1:$port")).toLink())
        val joining = b.join(invite)
        assertEquals(joining.sas, await { a.pairing.value }.sas)
        // someone else has a copy of the link (a photo of the QR) and the secret in it
        RawPeer(port).use { copy ->
            val nonce = MeshProtocol.newNonce()
            val commit = MeshProtocol.commitment(invite.id, invite.fingerprint, copy.identity.fingerprint, nonce)
            val proof = MeshProtocol.pairingProof(invite.secret, invite.id, invite.fingerprint, copy.identity.fingerprint, commit)
            copy.send(MeshProtocol.message("pair_request", "invite" to invite.id, "proof" to proof, "commit" to commit))
            val answer = copy.read()
            assertEquals("pair_reject", answer.getString("t"))
            assertTrue(answer.optString("reason"), answer.optString("reason").contains("другое устройство"))
        }
        assertEquals("the pairing in progress is untouched", b.identity.fingerprint, a.pairing.value!!.peerFingerprint)
        a.confirmPairing()
        b.confirmPairing()
        await { a.pairing.value?.takeIf { it.status == PairingState.Status.PAIRED } }
        assertNotNull(await { trustB.trusted(a.identity.fingerprint) })
    }
}

/** A hand-driven client on the real wire, for moves the real node never makes. */
private class RawPeer(port: Int) : AutoCloseable {
    val identity = SoftwareIdentity.generate()
    private val socket: javax.net.ssl.SSLSocket
    private val input: DataInputStream
    private val output: DataOutputStream

    init {
        val acceptAny = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }
        val context = javax.net.ssl.SSLContext.getInstance("TLS")
        context.init(identity.keyManagers(), arrayOf(acceptAny), java.security.SecureRandom())
        socket = context.socketFactory.createSocket("127.0.0.1", port) as javax.net.ssl.SSLSocket
        socket.soTimeout = 15_000
        socket.startHandshake()
        input = DataInputStream(socket.inputStream.buffered())
        output = DataOutputStream(socket.outputStream.buffered())
        send(MeshProtocol.message("hello", "device" to identity.deviceId, "name" to "raw", "app" to "test", "port" to 0))
        check(read().getString("t") == "hello")
    }

    fun send(message: JSONObject) = MeshProtocol.write(output, message)
    fun read(): JSONObject = MeshProtocol.read(input)
    override fun close() {
        runCatching { socket.close() }
    }
}

class MeshProtocolTest {
    @Test fun framesRoundTripAndUnknownTypesOrOpsAreRejected() {
        val bytes = ByteArrayOutputStream()
        val requester = SoftwareIdentity.generate("Requester")
        val executor = SoftwareIdentity.generate("Executor")
        val params = JSONObject().put("prompt", "x")
        val capsule = MeshTaskCapsule.issue(requester, "t1", executor.fingerprint, MeshOp.INFERENCE_RUN, params, 1_000, 61_000)
        MeshProtocol.write(DataOutputStream(bytes), MeshProtocol.message(
            "task", "id" to "t1", "op" to "inference.run", "params" to params, "capsule" to capsule.toJson()
        ))
        val back = MeshProtocol.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        assertEquals("inference.run", back.getString("op"))
        assertEquals(capsule.signature, back.getJSONObject("capsule").getString("signature"))

        fun frame(json: String): DataInputStream {
            val raw = json.toByteArray()
            val out = ByteArrayOutputStream()
            DataOutputStream(out).apply { writeInt(raw.size); write(raw) }
            return DataInputStream(ByteArrayInputStream(out.toByteArray()))
        }
        for (bad in listOf(
            """{"v":2,"t":"shell","cmd":"rm -rf /"}""",
            """{"v":2,"t":"task","id":"1","op":"shell.exec"}""",
            """{"v":1,"t":"ping"}""",
            """{"v":3,"t":"ping"}""",
            """{"v":4,"t":"task","id":"t1","op":"inference.run","params":{}}""",
            """{"v":2,"t":"hello","device":"x"}""",
            """{"v":2,"t":"pair_request","invite":"i","proof":"${"z".repeat(64)}","commit":"${"a".repeat(64)}"}""",
            """{"v":2,"t":"pair_request","invite":"i","proof":"${"a".repeat(64)}"}""",
            """{"v":2,"t":"pair_reveal","nonce":"abc"}""",
            """{"v":2,"t":"pair_nonce","nonce":"${"A".repeat(32)}"}"""
        )) {
            try {
                MeshProtocol.read(frame(bad))
                fail("accepted: $bad")
            } catch (_: MeshProtocol.ProtocolException) {
            }
        }
        val huge = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(MeshProtocol.MAX_FRAME + 1) }
        try {
            MeshProtocol.read(DataInputStream(ByteArrayInputStream(huge.toByteArray())))
            fail("oversized frame accepted")
        } catch (_: MeshProtocol.ProtocolException) {
        }
        val recoveryRequest = MeshProtocol.message("blob_chunk_request", "request" to "r1",
            "object" to "00000000-0000-4000-8000-000000000001", "index" to 1)
        MeshProtocol.validate(recoveryRequest)
        runCatching {
            MeshProtocol.validate(MeshProtocol.message("blob_chunk_request", "request" to "r1",
                "object" to "00000000-0000-4000-8000-000000000001", "index" to MeshOmniMemManifest.MAX_CHUNKS))
        }.onSuccess { fail("out-of-range OMNIMEM recovery index accepted") }
    }

    @Test fun proofBindsKeysAndCommitmentAndTheCodeNeedsBothNonces() {
        val secret = ByteArray(16) { it.toByte() }
        val commit = "c".repeat(64)
        val p1 = MeshProtocol.pairingProof(secret, "inv", "a".repeat(64), "b".repeat(64), commit)
        val p2 = MeshProtocol.pairingProof(secret, "inv", "a".repeat(64), "e".repeat(64), commit)
        val p3 = MeshProtocol.pairingProof(secret, "inv", "a".repeat(64), "b".repeat(64), "d".repeat(64))
        assertNotEquals("another key in the middle changes the proof", p1, p2)
        assertNotEquals("another commitment changes the proof", p1, p3)
        assertTrue(MeshProtocol.proofMatches(p1, p1.uppercase()))
        val ni = MeshProtocol.newNonce()
        val nj = MeshProtocol.newNonce()
        assertTrue(ni.matches(Regex("[0-9a-f]{32}")))
        val code = MeshProtocol.sas("a".repeat(64), "b".repeat(64), "inv", ni, nj)
        assertTrue(code.matches(Regex("\\d{3} \\d{3}")))
        assertEquals("both phones compute the same code", code, MeshProtocol.sas("a".repeat(64), "b".repeat(64), "inv", ni, nj))
    }

    /**
     * Why protocol v2. With the v1 formula the six digits depended on the two keys
     * and the invite only, so someone holding a leaked invite who saw the joiner's
     * code could try certificates until one gave the same digits — about a million
     * tries, seconds on one core. In v2 the code also needs both phones' fresh
     * nonces, and the joiner's nonce is fixed by a commitment before the
     * inviter's is sent: nothing can be tried in advance.
     */
    @Test fun v1CodesCouldBeSteeredByTryingKeysV2CodesCannot() {
        val hex = "0123456789abcdef".toCharArray()
        fun fingerprint(random: java.util.Random): String {
            val bytes = ByteArray(32).also(random::nextBytes)
            val out = CharArray(64)
            bytes.forEachIndexed { i, b -> out[2 * i] = hex[(b.toInt() shr 4) and 15]; out[2 * i + 1] = hex[b.toInt() and 15] }
            return String(out)
        }
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        fun v1(a: String, b: String, invite: String): Int {
            val (low, high) = if (a < b) a to b else b to a
            val d = sha.digest("nexus-mesh-sas-v1|$low|$high|$invite".toByteArray())
            return (((d[0].toLong() and 0xFF) shl 24 or ((d[1].toLong() and 0xFF) shl 16) or
                ((d[2].toLong() and 0xFF) shl 8) or (d[3].toLong() and 0xFF)) % 1_000_000).toInt()
        }
        val random = java.util.Random(20261121)
        val inviter = fingerprint(random)
        val joiner = fingerprint(random)
        val shownOnTheJoiner = v1(inviter, joiner, "invite")
        val started = System.nanoTime()
        var tries = 0
        var forged: String? = null
        while (forged == null && tries < 8_000_000) {
            tries++
            val candidate = fingerprint(random)
            if (v1(inviter, candidate, "invite") == shownOnTheJoiner) forged = candidate
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        println("v1: a key giving the joiner's code found after $tries tries in $millis ms")
        assertNotNull("v1 codes can be steered: a matching key exists within reach", forged)

        // v2: the very same key yields a different code for every fresh pair of nonces…
        val codes = (1..2_000).map { MeshProtocol.sas(inviter, forged!!, "invite", MeshProtocol.newNonce(), MeshProtocol.newNonce()) }.toSet()
        assertTrue("v2 codes are not tied to the key (${codes.size} distinct of 2000)", codes.size > 1_950)
        // …and the joiner cannot change its nonce after seeing the inviter's: the commitment binds it.
        val nonce = MeshProtocol.newNonce()
        val commit = MeshProtocol.commitment("invite", inviter, joiner, nonce)
        assertTrue(MeshProtocol.commitmentMatches(commit, "invite", inviter, joiner, nonce))
        assertFalse(MeshProtocol.commitmentMatches(commit, "invite", inviter, joiner, MeshProtocol.newNonce()))
        assertFalse("bound to the keys", MeshProtocol.commitmentMatches(commit, "invite", inviter, forged!!, nonce))
    }

    @Test fun invitesSurviveMessengersAndExpire() {
        val identity = SoftwareIdentity.generate()
        val invite = MeshInvite.create(identity, "Мой телефон", listOf("192.168.1.5:47811"), nowMs = 1_000_000L)
        val pasted = "Вот ссылка:\n" + invite.toLink().chunked(30).joinToString("\n")
        assertEquals(invite, MeshInvite.parse(pasted))
        assertTrue(invite.expired(1_000_000L + (MeshInvite.TTL_SEC + 1) * 1000))
        assertFalse(invite.expired(1_000_000L + 60_000))
        assertEquals(identity.deviceId, MeshFingerprint.deviceId(identity.fingerprint))
        assertTrue(identity.deviceId.matches(Regex("NX-[0-9A-F]{4}-[0-9A-F]{4}")))
    }

    @Test fun privateAddressRules() {
        fun ip(s: String) = java.net.InetAddress.getByName(s)
        assertTrue(MeshAddresses.isPrivate(ip("192.168.0.10")))
        assertTrue(MeshAddresses.isPrivate(ip("10.1.2.3")))
        assertTrue("Tailscale/CGNAT", MeshAddresses.isPrivate(ip("100.101.7.8")))
        assertTrue(MeshAddresses.isPrivate(ip("127.0.0.1")))
        assertFalse(MeshAddresses.isPrivate(ip("8.8.8.8")))
        assertFalse(MeshAddresses.isPrivate(ip("100.200.1.1")))
        assertEquals(47811, MeshAddresses.parse("192.168.1.5:47811")!!.port)
        assertNull(MeshAddresses.parse("nonsense"))
    }

    @Test fun governorProfiles() {
        val state = MeshPolicy.DeviceState(batteryPercent = 20, charging = false, onWifi = false, thermalStatus = 0, running = 0)
        assertTrue(MeshPolicy.of(MeshProfile.OFF).evaluate(MeshOp.NODE_STATUS, 0, state) is MeshPolicy.Verdict.Allow)
        assertTrue(MeshPolicy.of(MeshProfile.BALANCED).evaluate(MeshOp.INFERENCE_RUN, 10, state) is MeshPolicy.Verdict.Deny)
        val optedIn = MeshPolicy.of(MeshProfile.PERFORMANCE).copy(consentVersion = MeshPolicy.CONSENT_VERSION)
        assertTrue(optedIn.evaluate(MeshOp.INFERENCE_RUN, 10, state) is MeshPolicy.Verdict.Allow)
        assertTrue(optedIn.evaluate(MeshOp.INFERENCE_RUN, 10, state.copy(running = 3)) is MeshPolicy.Verdict.Deny)
        assertTrue(optedIn.evaluate(MeshOp.INFERENCE_RUN, 9_000, state) is MeshPolicy.Verdict.Deny)
    }
}
