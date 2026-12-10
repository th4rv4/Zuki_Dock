package com.th4rv4.zukidock.aa

import android.content.Context
import android.util.Base64
import com.th4rv4.zukidock.R
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLException
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * The TLS layer Android Auto runs inside its own frames. The head unit is the TLS client and
 * presents the head unit certificate phones accept; the phone's certificate is not checked.
 */
class Tls(context: Context) {

    private val engine: SSLEngine
    private val netOut: ByteBuffer
    private var appIn: ByteBuffer
    /** Ciphertext received but not yet decrypted: a record can end in a later frame. */
    private var pending = ByteArray(0)

    init {
        val cert = context.resources.openRawResource(R.raw.aa_cert).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        val keyPem = context.resources.openRawResource(R.raw.aa_key).bufferedReader().use { it.readText() }
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("\\s".toRegex(), "")
        val key = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(Base64.decode(keyPem, Base64.DEFAULT)))

        val ssl = SSLContext.getInstance("TLS")
        ssl.init(arrayOf(FixedKeyManager(cert, key)), arrayOf(TrustAll), null)
        engine = ssl.createSSLEngine().apply { useClientMode = true }
        netOut = ByteBuffer.allocate(engine.session.packetBufferSize)
        appIn = ByteBuffer.allocate(engine.session.applicationBufferSize + 64)
    }

    /**
     * Runs the handshake. [send] carries our TLS bytes to the phone in an SSL_HANDSHAKE message;
     * [receive] returns the payload of the phone's next SSL_HANDSHAKE message.
     */
    fun handshake(send: (ByteArray) -> Unit, receive: () -> ByteArray) {
        engine.beginHandshake()
        var input = ByteBuffer.allocate(0)
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_WRAP -> {
                    netOut.clear()
                    val r = engine.wrap(EMPTY, netOut)
                    runTasks()
                    if (r.status != Status.OK) throw SSLException("handshake wrap: ${r.status}")
                    netOut.flip()
                    if (netOut.hasRemaining()) send(ByteArray(netOut.remaining()).also { netOut.get(it) })
                }
                HandshakeStatus.NEED_UNWRAP -> {
                    if (!input.hasRemaining()) input = ByteBuffer.wrap(receive())
                    appIn.clear()
                    val r = engine.unwrap(input, appIn)
                    runTasks()
                    when (r.status) {
                        Status.OK -> Unit
                        Status.BUFFER_UNDERFLOW -> {
                            // Half a record: append the next message and try again.
                            val more = receive()
                            val joined = ByteBuffer.allocate(input.remaining() + more.size)
                            joined.put(input).put(more).flip()
                            input = joined
                        }
                        else -> throw SSLException("handshake unwrap: ${r.status}")
                    }
                }
                HandshakeStatus.NEED_TASK -> runTasks()
                HandshakeStatus.FINISHED, HandshakeStatus.NOT_HANDSHAKING -> {
                    if (input.hasRemaining()) pending = ByteArray(input.remaining()).also { input.get(it) }
                    return
                }
                else -> throw SSLException("handshake: ${engine.handshakeStatus}")
            }
        }
    }

    @Synchronized
    fun encrypt(plain: ByteArray): ByteArray {
        val src = ByteBuffer.wrap(plain)
        val out = ByteArrayOutputStream(plain.size + 64)
        while (src.hasRemaining()) {
            netOut.clear()
            val r = engine.wrap(src, netOut)
            if (r.status != Status.OK) throw SSLException("encrypt: ${r.status}")
            out.write(netOut.array(), 0, netOut.position())
        }
        return out.toByteArray()
    }

    /** Decrypts one frame body. May return nothing when the record continues in the next frame. */
    fun decrypt(data: ByteArray, offset: Int, length: Int): ByteArray {
        val input = if (pending.isEmpty()) ByteBuffer.wrap(data, offset, length) else {
            ByteBuffer.wrap(pending + data.copyOfRange(offset, offset + length))
        }
        pending = ByteArray(0)
        val out = ByteArrayOutputStream(length)
        while (input.hasRemaining()) {
            appIn.clear()
            val r = engine.unwrap(input, appIn)
            when (r.status) {
                Status.OK -> out.write(appIn.array(), 0, appIn.position())
                Status.BUFFER_UNDERFLOW -> {
                    pending = ByteArray(input.remaining()).also { input.get(it) }
                    break
                }
                Status.BUFFER_OVERFLOW -> appIn = ByteBuffer.allocate(appIn.capacity() * 2)
                Status.CLOSED -> throw SSLException("phone closed TLS")
                else -> throw SSLException("decrypt: ${r.status}")
            }
            if (r.status == Status.OK && r.bytesConsumed() == 0 && r.bytesProduced() == 0) break
        }
        if (engine.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
        if (engine.handshakeStatus == HandshakeStatus.NEED_WRAP) {
            com.th4rv4.zukidock.Log.w("TLS: the phone asked for a TLS reply mid-session; not sent")
        }
        return out.toByteArray()
    }

    private fun runTasks() {
        while (true) (engine.delegatedTask ?: return).run()
    }

    private class FixedKeyManager(private val cert: X509Certificate, private val key: PrivateKey) :
        X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?) = arrayOf(cert)
        override fun getPrivateKey(alias: String?) = key
    }

    private object TrustAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private const val ALIAS = "headunit"
        private val EMPTY = ByteBuffer.allocate(0)
    }
}
