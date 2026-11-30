package com.snipsearch.search

import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal interface TlsSocketTracker {
    fun checkNotCancelled()
    fun track(socket: Socket)
    fun untrack(socket: Socket)
}

/** Restricts protocols only; retains platform trust managers and hostname verification. */
internal class VisionTlsSocketFactory(
    private val delegate: SSLSocketFactory,
    private val tracker: TlsSocketTracker? = null,
) : SSLSocketFactory() {
    private inline fun createTracked(
        underlying: Socket? = null,
        block: () -> Socket,
    ): Socket {
        tracker?.checkNotCancelled()
        if (underlying != null) {
            tracker?.track(underlying)
        }
        val socket = try {
            block()
        } catch (t: Throwable) {
            if (underlying != null) {
                tracker?.untrack(underlying)
                runCatching { underlying.close() }
            }
            throw t
        }
        return try {
            val sslSocket = secure(socket)
            tracker?.track(sslSocket)
            sslSocket
        } catch (t: Throwable) {
            tracker?.untrack(socket)
            runCatching { socket.close() }
            if (underlying != null && underlying !== socket) {
                tracker?.untrack(underlying)
                runCatching { underlying.close() }
            }
            throw t
        }
    }

    private fun secure(socket: Socket): Socket {
        try {
            require(socket is SSLSocket)
            val protocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
            require(protocols.isNotEmpty())
            socket.enabledProtocols = protocols.toTypedArray()
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
    override fun createSocket(): Socket = createTracked { delegate.createSocket() }
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        createTracked(underlying = s) { delegate.createSocket(s, host, port, autoClose) }
    override fun createSocket(host: String, port: Int): Socket = createTracked { delegate.createSocket(host, port) }
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
        createTracked { delegate.createSocket(host, port, local, localPort) }
    override fun createSocket(host: InetAddress, port: Int): Socket = createTracked { delegate.createSocket(host, port) }
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
        createTracked { delegate.createSocket(host, port, local, localPort) }
}
