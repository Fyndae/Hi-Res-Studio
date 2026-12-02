package com.hiresmic.ipc

import android.net.LocalServerSocket
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.hiresmic.audio.PcmFrameTap
import com.hiresmic.core.ipc.PcmRingBuffer
import com.hiresmic.core.ipc.VirtualMicProtocol
import com.hiresmic.core.model.BitDepth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

data class VirtualMicServerState(
    val isListening: Boolean = false,
    val unixBound: Boolean = false,
    val tcpBound: Boolean = false,
    val passthroughEnabled: Boolean = true,
    val connectedClients: Int = 0,
    val rejectedClients: Long = 0L,
    val packetsBroadcast: Long = 0L,
    val bytesBroadcast: Long = 0L,
    val ringOverruns: Long = 0L,
    val activeSampleRate: Int = 0,
    val activeChannels: Int = 0,
    val activeEncoding: Int = 0,
    val lastError: String? = null
)

/**
 * Authenticated dual-transport virtual microphone server backed by a lock-free [PcmRingBuffer]:
 *  1. Abstract UNIX domain socket (@hires_mic_pcm) — PRIMARY.
 *     Verifies peer UID (self or enabled-scope package UID) AND per-session 256-bit token handshake.
 *  2. Loopback-only TCP socket (127.0.0.1:41920) — Android 14/15 SELinux MCS fallback.
 *     Requires loopback peer AND valid per-session 256-bit token handshake within 1000 ms
 *     (stored only in LSPosed XSharedPreferences so arbitrary INTERNET apps cannot read it).
 *  3. Enforces [VirtualMicProtocol.MAX_CONCURRENT_CLIENTS] concurrent clients.
 */
class VirtualMicSocketServer(
    private val allowedUidsProvider: () -> Set<Int> = { setOf(Process.myUid()) },
    private val onSessionTokenGenerated: (String) -> Unit = {}
) : PcmFrameTap {

    private class ClientSession(
        val id: Int,
        val output: OutputStream,
        val closer: Closeable
    ) {
        val active = AtomicBoolean(true)
        @Volatile var workerThread: Thread? = null

        fun close() {
            active.set(false)
            runCatching { closer.close() }
            workerThread?.let { LockSupport.unpark(it) }
        }
    }

    private val ringBuffer = PcmRingBuffer(
        slotCount = 64,
        initialSlotCapacityBytes = 32 * 1024
    )

    private val secureRandom = SecureRandom()
    private val clients = CopyOnWriteArrayList<ClientSession>()
    private val pendingHandshakes = AtomicInteger(0)
    private val running = AtomicBoolean(false)

    private val packetsCounter = AtomicLong(0L)
    private val bytesCounter = AtomicLong(0L)
    private val overrunsCounter = AtomicLong(0L)
    private val rejectedCounter = AtomicLong(0L)
    private val nextClientId = AtomicLong(1L)

    @Volatile private var sessionToken: ByteArray? = null
    @Volatile private var unixServerSocket: LocalServerSocket? = null
    @Volatile private var tcpServerSocket: ServerSocket? = null
    @Volatile private var unixAcceptThread: Thread? = null
    @Volatile private var tcpAcceptThread: Thread? = null
    @Volatile private var passthroughEnabled: Boolean = true
    @Volatile private var muted: Boolean = false
    @Volatile private var currentSampleRate: Int = 48000
    @Volatile private var currentChannels: Int = 2
    @Volatile private var currentEncoding: Int = VirtualMicProtocol.ENCODING_PCM_16

    private var controlSkipCounter: Int = 0
    private var lastStateUpdateTimeMs: Long = 0L

    private val _state = MutableStateFlow(VirtualMicServerState())
    val state: StateFlow<VirtualMicServerState> = _state.asStateFlow()

    fun currentSessionTokenCopy(): ByteArray? = sessionToken?.clone()

    fun setPassthroughEnabled(enabled: Boolean) {
        passthroughEnabled = enabled
        _state.update { it.copy(passthroughEnabled = enabled) }
        if (running.get() && clients.isNotEmpty() && !enabled) {
            publishControlFrame()
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
    }

    fun startServer() {
        if (!running.compareAndSet(false, true)) return

        // Generate a fresh ephemeral 256-bit per-session token and share via LSPosed XSharedPreferences
        val token = ByteArray(VirtualMicProtocol.SESSION_TOKEN_BYTES)
        secureRandom.nextBytes(token)
        sessionToken = token
        runCatching { onSessionTokenGenerated(VirtualMicProtocol.encodeHexToken(token)) }

        val errors = mutableListOf<String>()
        var unixOk = false
        var tcpOk = false

        // 1) Bind abstract UNIX socket (@hires_mic_pcm) — primary transport
        try {
            val srv = LocalServerSocket(VirtualMicProtocol.ABSTRACT_SOCKET_NAME)
            unixServerSocket = srv
            unixOk = true
            unixAcceptThread = Thread(::unixAcceptLoop, "HiResMic-UnixAccept").apply {
                isDaemon = true
                start()
            }
        } catch (e: IOException) {
            errors += "@${VirtualMicProtocol.ABSTRACT_SOCKET_NAME}: ${e.message}"
        }

        // 2) Bind loopback-only TCP socket (127.0.0.1:41920) — authenticated SELinux MCS fallback
        try {
            val srv = ServerSocket().apply {
                reuseAddress = true
                bind(
                    InetSocketAddress(
                        InetAddress.getByName(VirtualMicProtocol.LOOPBACK_HOST),
                        VirtualMicProtocol.LOOPBACK_PORT
                    ),
                    VirtualMicProtocol.MAX_CONCURRENT_CLIENTS
                )
            }
            tcpServerSocket = srv
            tcpOk = true
            tcpAcceptThread = Thread(::tcpAcceptLoop, "HiResMic-TcpAccept").apply {
                isDaemon = true
                start()
            }
        } catch (e: IOException) {
            errors += "${VirtualMicProtocol.LOOPBACK_HOST}:${VirtualMicProtocol.LOOPBACK_PORT}: ${e.message}"
        }

        if (!unixOk && !tcpOk) {
            running.set(false)
            sessionToken = null
        }

        _state.update {
            it.copy(
                isListening = unixOk || tcpOk,
                unixBound = unixOk,
                tcpBound = tcpOk,
                passthroughEnabled = passthroughEnabled,
                lastError = errors.takeIf { list -> list.isNotEmpty() }?.joinToString(" | ")
            )
        }
    }

    fun stopServer() {
        if (!running.compareAndSet(true, false)) return

        sessionToken = null
        runCatching { onSessionTokenGenerated("") }

        runCatching { unixServerSocket?.close() }
        unixServerSocket = null

        runCatching { tcpServerSocket?.close() }
        tcpServerSocket = null

        clients.forEach { it.close() }
        clients.clear()

        runCatching { unixAcceptThread?.join(1000L) }
        unixAcceptThread = null

        runCatching { tcpAcceptThread?.join(1000L) }
        tcpAcceptThread = null

        _state.update {
            it.copy(
                isListening = false,
                unixBound = false,
                tcpBound = false,
                connectedClients = 0,
                activeSampleRate = 0,
                activeChannels = 0,
                activeEncoding = 0
            )
        }
    }

    // ---- PcmFrameTap implementation (called on real-time audio thread) ----

    override fun onStreamStarted(sampleRate: Int, channels: Int, bitDepth: BitDepth) {
        currentSampleRate = sampleRate
        currentChannels = channels
        currentEncoding = VirtualMicProtocol.encodingFromBitDepth(bitDepth)
        controlSkipCounter = 0

        if (!running.get()) {
            startServer()
        }
        _state.update {
            it.copy(
                activeSampleRate = sampleRate,
                activeChannels = channels,
                activeEncoding = currentEncoding
            )
        }
    }

    override fun onPcm16(samples: ShortArray, sampleCount: Int) {
        if (!running.get() || sampleCount <= 0) return

        val flags = buildFlags()
        if (passthroughEnabled) {
            ringBuffer.publishPcm16(
                samples = samples,
                sampleCount = sampleCount,
                sampleRate = currentSampleRate,
                channels = currentChannels,
                flags = flags
            )
            packetsCounter.incrementAndGet()
            bytesCounter.addAndGet((VirtualMicProtocol.HEADER_SIZE_BYTES + sampleCount * 2).toLong())
            wakeClients()
        } else {
            if (++controlSkipCounter >= 4) {
                controlSkipCounter = 0
                publishControlFrame()
            }
        }
        maybePublishStats()
    }

    override fun onPcmFloat(samples: FloatArray, sampleCount: Int) {
        if (!running.get() || sampleCount <= 0) return

        val flags = buildFlags()
        if (passthroughEnabled) {
            ringBuffer.publishPcmFloat(
                samples = samples,
                sampleCount = sampleCount,
                sampleRate = currentSampleRate,
                channels = currentChannels,
                flags = flags
            )
            packetsCounter.incrementAndGet()
            bytesCounter.addAndGet((VirtualMicProtocol.HEADER_SIZE_BYTES + sampleCount * 4).toLong())
            wakeClients()
        } else {
            if (++controlSkipCounter >= 4) {
                controlSkipCounter = 0
                publishControlFrame()
            }
        }
        maybePublishStats()
    }

    override fun onStreamStopped() {
        if (running.get() && clients.isNotEmpty()) {
            ringBuffer.publishControl(
                sampleRate = currentSampleRate,
                channels = currentChannels,
                encoding = currentEncoding,
                flags = 0
            )
            wakeClients()
        }
        _state.update {
            it.copy(
                activeSampleRate = 0,
                activeChannels = 0,
                activeEncoding = 0
            )
        }
    }

    private fun buildFlags(): Int {
        var flags = 0
        if (passthroughEnabled) flags = flags or VirtualMicProtocol.FLAG_PASSTHROUGH_ACTIVE
        if (muted) flags = flags or VirtualMicProtocol.FLAG_MUTED
        return flags
    }

    private fun publishControlFrame() {
        ringBuffer.publishControl(
            sampleRate = currentSampleRate,
            channels = currentChannels,
            encoding = currentEncoding,
            flags = buildFlags()
        )
        wakeClients()
    }

    private fun wakeClients() {
        for (client in clients) {
            client.workerThread?.let { LockSupport.unpark(it) }
        }
    }

    private fun maybePublishStats() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastStateUpdateTimeMs >= 250L) {
            lastStateUpdateTimeMs = now
            _state.update {
                it.copy(
                    connectedClients = clients.size,
                    rejectedClients = rejectedCounter.get(),
                    packetsBroadcast = packetsCounter.get(),
                    bytesBroadcast = bytesCounter.get(),
                    ringOverruns = overrunsCounter.get()
                )
            }
        }
    }

    private fun recordRejection(reason: String, closer: Closeable) {
        runCatching { closer.close() }
        val rejected = rejectedCounter.incrementAndGet()
        Log.w(TAG, "Rejected virtual mic client ($reason), totalRejected=$rejected")
        _state.update { it.copy(rejectedClients = rejected) }
    }

    private fun unixAcceptLoop() {
        val selfUid = Process.myUid()
        while (running.get()) {
            val srv = unixServerSocket ?: break
            val clientSocket = try {
                srv.accept()
            } catch (_: IOException) {
                break
            }

            if (!running.get()) {
                runCatching { clientSocket.close() }
                break
            }

            // 1) Verify peer UID via SO_PEERCRED before allowing any handshake
            val peerUid = runCatching { clientSocket.peerCredentials.uid }.getOrDefault(-1)
            val allowedUids = runCatching { allowedUidsProvider() }.getOrDefault(setOf(selfUid))
            if (peerUid != selfUid && peerUid !in allowedUids) {
                recordRejection("unauthorized UNIX peer uid=$peerUid", clientSocket)
                continue
            }

            if (clients.size >= VirtualMicProtocol.MAX_CONCURRENT_CLIENTS) {
                recordRejection("max client cap reached (UNIX)", clientSocket)
                continue
            }

            runCatching {
                clientSocket.sendBufferSize = 64 * 1024
                clientSocket.soTimeout = VirtualMicProtocol.HANDSHAKE_TIMEOUT_MS
            }

            authenticateAndRegister(
                transport = "@${VirtualMicProtocol.ABSTRACT_SOCKET_NAME} (uid=$peerUid)",
                input = clientSocket.inputStream,
                output = clientSocket.outputStream,
                closer = clientSocket
            )
        }
    }

    private fun tcpAcceptLoop() {
        while (running.get()) {
            val srv = tcpServerSocket ?: break
            val clientSocket = try {
                srv.accept()
            } catch (_: IOException) {
                break
            }

            if (!running.get()) {
                runCatching { clientSocket.close() }
                break
            }

            // Strictly accept loopback connections only
            if (clientSocket.inetAddress?.isLoopbackAddress != true) {
                recordRejection("non-loopback TCP peer", clientSocket)
                continue
            }

            if (clients.size >= VirtualMicProtocol.MAX_CONCURRENT_CLIENTS) {
                recordRejection("max client cap reached (TCP)", clientSocket)
                continue
            }

            runCatching {
                clientSocket.tcpNoDelay = true
                clientSocket.sendBufferSize = 64 * 1024
                clientSocket.soTimeout = VirtualMicProtocol.HANDSHAKE_TIMEOUT_MS
            }

            authenticateAndRegister(
                transport = "${VirtualMicProtocol.LOOPBACK_HOST}:${VirtualMicProtocol.LOOPBACK_PORT}",
                input = clientSocket.getInputStream(),
                output = clientSocket.getOutputStream(),
                closer = clientSocket
            )
        }
    }

    private fun authenticateAndRegister(
        transport: String,
        input: InputStream,
        output: OutputStream,
        closer: Closeable
    ) {
        if (pendingHandshakes.incrementAndGet() > VirtualMicProtocol.MAX_CONCURRENT_CLIENTS) {
            pendingHandshakes.decrementAndGet()
            recordRejection("too many concurrent handshakes ($transport)", closer)
            return
        }

        val id = nextClientId.getAndIncrement().toInt()
        val session = ClientSession(id = id, output = output, closer = closer)

        val thread = Thread(
            {
                try {
                    val expected = sessionToken
                    if (expected == null || !running.get()) {
                        recordRejection("server stopping ($transport)", closer)
                        return@Thread
                    }

                    val handshakeBuf = ByteArray(VirtualMicProtocol.HANDSHAKE_SIZE_BYTES)
                    try {
                        DataInputStream(input).readFully(handshakeBuf)
                    } catch (e: IOException) {
                        recordRejection("handshake timeout/EOF on $transport: ${e.message}", closer)
                        return@Thread
                    }

                    val receivedToken = VirtualMicProtocol.parseHandshakeToken(handshakeBuf)
                    if (receivedToken == null || !MessageDigest.isEqual(receivedToken, expected)) {
                        recordRejection("invalid handshake/token on $transport", closer)
                        return@Thread
                    }

                    if (!running.get() || clients.size >= VirtualMicProtocol.MAX_CONCURRENT_CLIENTS) {
                        recordRejection("client limit exceeded post-auth ($transport)", closer)
                        return@Thread
                    }

                    clients.add(session)
                    _state.update { it.copy(connectedClients = clients.size) }
                } finally {
                    pendingHandshakes.decrementAndGet()
                }

                clientWriterLoop(session)
            },
            "HiResMic-VmicClient-$id"
        ).apply {
            isDaemon = true
        }
        session.workerThread = thread
        thread.start()
    }

    private fun clientWriterLoop(session: ClientSession) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val scratch = ByteArray(VirtualMicProtocol.HEADER_SIZE_BYTES + VirtualMicProtocol.MAX_PAYLOAD_BYTES)
        var nextSeq = ringBuffer.latestSequence() + 1L

        try {
            val out = session.output
            while (running.get() && session.active.get()) {
                val latest = ringBuffer.latestSequence()
                if (nextSeq > latest) {
                    LockSupport.parkNanos(25_000_000L)
                    continue
                }

                val readLen = ringBuffer.readPacket(nextSeq, scratch)
                if (readLen == -1) {
                    overrunsCounter.incrementAndGet()
                    nextSeq = maxOf(nextSeq + 1L, ringBuffer.latestSequence() - 1L)
                    continue
                }
                if (readLen == 0) {
                    continue
                }

                out.write(scratch, 0, readLen)
                nextSeq++
            }
        } catch (_: IOException) {
            // Client disconnected cleanly
        } finally {
            session.close()
            clients.remove(session)
            _state.update { it.copy(connectedClients = clients.size) }
        }
    }

    companion object {
        private const val TAG = "HiResMic-VmicServer"
    }
}
