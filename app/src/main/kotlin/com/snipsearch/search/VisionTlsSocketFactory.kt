package com.snipsearch.search

import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Restricts protocols only; retains platform trust managers and hostname verification. */
internal class VisionTlsSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
    private fun secure(socket: Socket): Socket {
        try {
            require(socket is SSLSocket)
            val protocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
            require(protocols.isNotEmpty())
            socket.enabledProtocols = protocols.toTypedArray()
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
    override fun createSocket(): Socket = secure(delegate.createSocket())
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        secure(delegate.createSocket(s, host, port, autoClose))
    override fun createSocket(host: String, port: Int): Socket = secure(delegate.createSocket(host, port))
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
        secure(delegate.createSocket(host, port, local, localPort))
    override fun createSocket(host: InetAddress, port: Int): Socket = secure(delegate.createSocket(host, port))
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
        secure(delegate.createSocket(host, port, local, localPort))
}
