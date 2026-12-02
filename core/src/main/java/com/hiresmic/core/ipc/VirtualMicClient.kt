package com.hiresmic.core.ipc

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Authenticated client for the HiResMic live PCM pipe:
 *  1. Prefers abstract UNIX domain socket (@hires_mic_pcm) with peer UID + token authentication.
 *  2. Falls back to token-authenticated localhost TCP (127.0.0.1:41920) on Android 14/15
 *     when SELinux MCS categories block cross-app unix_stream_socket connectto.
 */
class VirtualMicClient(
    private val socketName: String = VirtualMicProtocol.ABSTRACT_SOCKET_NAME,
    private val allowLoopbackTcpFallback: Boolean = true,
    private val preferLoopbackTcp: Boolean = false,
    private val sessionTokenProvider: () -> ByteArray? = { null }
) : Closeable {

    data class ReceivedPacket(
        val header: VirtualMicPacketHeader,
        val payload: ByteArray,
        val payloadLength: Int
    )

    private var localSocket: LocalSocket? = null
    private var tcpSocket: Socket? = null
    private var input: DataInputStream? = null
    private val headerScratch = ByteArray(VirtualMicProtocol.HEADER_SIZE_BYTES)
    private var payloadScratch = ByteArray(32 * 1024)

    var connectedTransport: String = ""
        private set

    val isConnected: Boolean
        get() = (localSocket?.isConnected == true) || (tcpSocket?.isConnected == true && tcpSocket?.isClosed == false)

    @Throws(IOException::class)
    fun connect(timeoutMs: Int = 1500) {
        close()

        val token = sessionTokenProvider()
            ?: throw IOException("Missing HiResMic per-session auth token (enable app in LSPosed scope)")

        if (preferLoopbackTcp && allowLoopbackTcpFallback) {
            val tcpErr = tryConnectTcp(timeoutMs, token)
            if (tcpErr == null) return
            val unixErr = tryConnectUnix(timeoutMs, token)
            if (unixErr == null) return
            throw IOException(
                "Failed ${VirtualMicProtocol.LOOPBACK_HOST}:${VirtualMicProtocol.LOOPBACK_PORT} (${tcpErr.message}) and @$socketName (${unixErr.message})",
                tcpErr
            )
        } else {
            val unixErr = tryConnectUnix(timeoutMs, token)
            if (unixErr == null) return
            if (!allowLoopbackTcpFallback) throw unixErr
            val tcpErr = tryConnectTcp(timeoutMs, token)
            if (tcpErr == null) return
            throw IOException(
                "Failed @$socketName (${unixErr.message}) and ${VirtualMicProtocol.LOOPBACK_HOST}:${VirtualMicProtocol.LOOPBACK_PORT} (${tcpErr.message})",
                tcpErr
            )
        }
    }

    private fun writeHandshake(out: OutputStream, token: ByteArray) {
        val frame = VirtualMicProtocol.buildHandshake(token)
        out.write(frame)
        out.flush()
    }

    private fun tryConnectUnix(timeoutMs: Int, token: ByteArray): IOException? {
        val ls = LocalSocket(LocalSocket.SOCKET_STREAM)
        return try {
            ls.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
            ls.soTimeout = timeoutMs
            writeHandshake(ls.outputStream, token)
            localSocket = ls
            input = DataInputStream(ls.inputStream)
            connectedTransport = "@$socketName"
            null
        } catch (e: IOException) {
            runCatching { ls.close() }
            e
        }
    }

    private fun tryConnectTcp(timeoutMs: Int, token: ByteArray): IOException? {
        val ts = Socket()
        return try {
            ts.tcpNoDelay = true
            ts.soTimeout = timeoutMs
            ts.connect(
                InetSocketAddress(VirtualMicProtocol.LOOPBACK_HOST, VirtualMicProtocol.LOOPBACK_PORT),
                timeoutMs
            )
            writeHandshake(ts.getOutputStream(), token)
            tcpSocket = ts
            input = DataInputStream(ts.getInputStream())
            connectedTransport = "${VirtualMicProtocol.LOOPBACK_HOST}:${VirtualMicProtocol.LOOPBACK_PORT}"
            null
        } catch (e: IOException) {
            runCatching { ts.close() }
            e
        }
    }

    @Throws(IOException::class)
    fun readNextPacket(): ReceivedPacket? {
        val stream = input ?: return null
        try {
            stream.readFully(headerScratch, 0, VirtualMicProtocol.HEADER_SIZE_BYTES)
        } catch (_: EOFException) {
            return null
        }

        val header = VirtualMicProtocol.parseHeader(headerScratch, 0)
            ?: throw IOException("Invalid HRMC packet header from $connectedTransport")

        if (header.payloadBytes > 0) {
            if (payloadScratch.size < header.payloadBytes) {
                payloadScratch = ByteArray(header.payloadBytes)
            }
            stream.readFully(payloadScratch, 0, header.payloadBytes)
        }

        return ReceivedPacket(
            header = header,
            payload = payloadScratch,
            payloadLength = header.payloadBytes
        )
    }

    override fun close() {
        runCatching { input?.close() }
        runCatching { localSocket?.close() }
        runCatching { tcpSocket?.close() }
        input = null
        localSocket = null
        tcpSocket = null
        connectedTransport = ""
    }
}
