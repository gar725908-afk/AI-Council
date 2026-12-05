package ai.hybrid.commandcenter.mesh

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** A listener accepts a transport-specific pending link; MeshNode owns identity and protocol. */
interface MeshTransportListener : Closeable {
    val localPort: Int
    fun accept(): MeshPendingConnection
}

/** Incoming links are screened by the node before the adapter performs its secure handshake. */
interface MeshPendingConnection : Closeable {
    /** IP route when this adapter has one; null for an opaque or non-IP transport. */
    val remoteAddress: InetAddress?
    fun negotiate(handshakeTimeoutMs: Int): MeshTransportConnection
}

/** A negotiated secure byte channel with a peer identity certificate. */
interface MeshTransportConnection : Closeable {
    val peerCertificate: X509Certificate
    /** IP route when available. Mesh protocol and trust do not depend on it. */
    val remoteAddress: InetAddress?
    val remotePort: Int
    val inputStream: InputStream
    val outputStream: OutputStream
    val securityProtocol: String
    val cipherSuite: String
    var readTimeoutMs: Int
    val isClosed: Boolean
}

/**
 * Transport boundary for MeshNode. Discovery supplies addresses, while adapters
 * establish a secure channel and pin the expected peer identity. Mesh messages
 * and trust policy remain above this interface.
 */
interface MeshTransportAdapter {
    fun listen(port: Int): MeshTransportListener
    fun connect(address: String, expectedFingerprint: String, connectTimeoutMs: Int, handshakeTimeoutMs: Int): MeshTransportConnection
}

/** Current LAN adapter: direct TCP sockets protected by mutually authenticated TLS. */
class TlsTcpMeshTransport(private val identity: MeshIdentity) : MeshTransportAdapter {
    private val random = SecureRandom()

    override fun listen(port: Int): MeshTransportListener {
        val socket = tlsContext(AnyPeerTrustManager()).serverSocketFactory.createServerSocket() as SSLServerSocket
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port), 16)
            socket.needClientAuth = true
            harden(socket)
            return TlsListener(socket)
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
    }

    override fun connect(
        address: String,
        expectedFingerprint: String,
        connectTimeoutMs: Int,
        handshakeTimeoutMs: Int
    ): MeshTransportConnection {
        val target = MeshAddresses.parse(address) ?: throw IOException("Нет корректного адреса устройства.")
        val plain = Socket()
        var secure: SSLSocket? = null
        try {
            plain.connect(target, connectTimeoutMs)
            secure = tlsContext(PinnedTrustManager(expectedFingerprint))
                .socketFactory.createSocket(plain, target.hostString, target.port, true) as SSLSocket
            harden(secure)
            secure.useClientMode = true
            secure.soTimeout = handshakeTimeoutMs
            secure.startHandshake()
            return TlsConnection(secure)
        } catch (error: Exception) {
            runCatching { secure?.close() }
            runCatching { plain.close() }
            throw error
        }
    }

    private fun tlsContext(trustManager: X509TrustManager): SSLContext =
        SSLContext.getInstance("TLS").apply { init(identity.keyManagers(), arrayOf(trustManager), random) }

    private fun harden(socket: SSLSocket) {
        socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        socket.enabledCipherSuites = socket.supportedCipherSuites.filter(::strongSuite).toTypedArray()
    }

    private fun harden(socket: SSLServerSocket) {
        socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        socket.enabledCipherSuites = socket.supportedCipherSuites.filter(::strongSuite).toTypedArray()
    }

    /** TLS 1.3 suites, or TLS 1.2 with ephemeral ECDHE + ECDSA + AEAD (forward secrecy). */
    private fun strongSuite(suite: String): Boolean =
        suite.startsWith("TLS_AES_") || suite.startsWith("TLS_CHACHA20_") ||
            (suite.startsWith("TLS_ECDHE_ECDSA_WITH_") && (suite.contains("_GCM_") || suite.contains("CHACHA20")))

    private inner class TlsListener(private val socket: SSLServerSocket) : MeshTransportListener {
        override val localPort: Int get() = socket.localPort
        override fun accept(): MeshPendingConnection = TlsPending(socket.accept() as SSLSocket)
        override fun close() = socket.close()
    }

    private inner class TlsPending(private val socket: SSLSocket) : MeshPendingConnection {
        override val remoteAddress: InetAddress get() = socket.inetAddress

        override fun negotiate(handshakeTimeoutMs: Int): MeshTransportConnection {
            try {
                socket.soTimeout = handshakeTimeoutMs
                harden(socket)
                socket.startHandshake()
                return TlsConnection(socket)
            } catch (error: Exception) {
                runCatching { socket.close() }
                throw error
            }
        }

        override fun close() = socket.close()
    }

    private class TlsConnection(private val socket: SSLSocket) : MeshTransportConnection {
        override val peerCertificate: X509Certificate
            get() = socket.session.peerCertificates.firstOrNull() as? X509Certificate
                ?: throw CertificateException("Нет сертификата TLS-узла.")
        override val remoteAddress: InetAddress get() = socket.inetAddress
        override val remotePort: Int get() = socket.port
        override val inputStream: InputStream get() = socket.inputStream
        override val outputStream: OutputStream get() = socket.outputStream
        override val securityProtocol: String get() = socket.session.protocol
        override val cipherSuite: String get() = socket.session.cipherSuite
        override var readTimeoutMs: Int
            get() = socket.soTimeout
            set(value) { socket.soTimeout = value }
        override val isClosed: Boolean get() = socket.isClosed
        override fun close() = socket.close()
    }

    /** Server side: TLS completion precedes authorization by fingerprint in MeshNode. */
    private class AnyPeerTrustManager : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty()) throw CertificateException("Нет сертификата клиента.")
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("Серверная проверка здесь не используется.")
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Client side: the server must present exactly the key already paired with this phone. */
    private class PinnedTrustManager(private val expected: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("Клиентская проверка здесь не используется.")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("Нет сертификата узла.")
            val actual = MeshFingerprint.of(leaf)
            if (actual != expected) {
                throw CertificateException(
                    "Отпечаток ключа не совпадает: ожидался ${expected.take(16)}, получен ${actual.take(16)}."
                )
            }
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
