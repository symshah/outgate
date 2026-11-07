package com.outgate.family.agent.vpn

import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.VpnService
import android.system.Os
import com.outgate.family.agent.model.PolicyStore
import com.outgate.family.agent.model.StateResolver
import android.util.Log
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Task 1.2 — userspace packet relay (PoC).
 *
 * Reads IPv4 packets from the VPN tun fd:
 *  - UDP :53  -> proxied to a real resolver (1.1.1.1), answered as the queried
 *                address — proves DNS reaches the app (incl. hardcoded 8.8.8.8)
 *  - UDP :443 (QUIC) / :853 (DoQ) -> blackholed
 *  - TCP :853 (DoT) -> RSTed
 *  - UDP (else) -> relayed via DatagramSocket
 *  - TCP (else) -> relayed via real Sockets with handshaking faked to the app
 *  - IPv6 -> dropped (apps fall back to IPv4); ICMP / other -> dropped
 *
 * PoC simplifications (documented, to be revisited in Phase 2):
 *  - UDP is sequential request/response per session
 *  - no per-app bypass, no policy table yet (that's the hub's job)
 */
class PacketForwarder(
    private val tun: FileDescriptor,
    private val vpn: VpnService,
) : Thread() {

    companion object {
        private const val TAG = "AgentVpnFwd"
        private const val BUF_SIZE = 65536
        private const val MAX_SESSIONS = 256
        private const val TCP_READ_MAX = 4096
        private const val TCP_MSS = 1360 // well under 1500 MTU - 40 hdr
        private const val SESSION_IDLE_SECS = 30
                private val BLACKHOLED_UDP_PORTS = setOf(443, 853) // QUIC + DoQ
                private const val DOT_PORT = 853 // DoT runs TCP 853 -> RST
                private const val REAL_RESOLVER_IP = 0x01010101L // 1.1.1.1
                private const val REAL_RESOLVER_PORT = 53
                private const val TUN_WRITE_MAX = 512 // bounded writer queue; backpressure to sessions
    }

    private data class SessionKey(
        val src: Long, val srcPort: Int,
        val dst: Long, val dstPort: Int,
        val proto: Int
    )

    private abstract class Session {
                val inbox = LinkedBlockingQueue<ByteArray>()
                @Volatile var lastSeen: Long = System.currentTimeMillis()
                abstract fun run()
                abstract fun close()
                fun feed(pkt: ByteArray) {
                    lastSeen = System.currentTimeMillis()
                    inbox.put(pkt)
                }
            }

    private val sessions = ConcurrentHashMap<SessionKey, Session>()
    private val active = AtomicInteger(0)
    private val blackholed = AtomicInteger(0)
    private val rstCount = AtomicInteger(0)
    private val v6Dropped = AtomicInteger(0)
    private val dnsCount = AtomicInteger(0)
    private val ipId = AtomicInteger(0)
            // Task 1.3: per-5-tuple owner-uid cache. Resolved once on a new flow, never per packet.
        private val uidCache = ConcurrentHashMap<SessionKey, Int>()
        private val blockedDrop = AtomicInteger(0)

        @Volatile private var running = true

            override fun run() {
                            Log.i(TAG, "forwarder thread started")
                            val buf = ByteArray(BUF_SIZE)
                            // Blocking read. The TUN fd is blocking (cleared O_NONBLOCK in init); with no
                            // packet it parks on Os.read. Shutdown closes the tun ParcelFileDescriptor from
                            // the service, which makes this read return EBADF -> clean exit. (Os.poll/pollfd
                            // are stripped from the public android.jar, so fd-close is the interrupt path.)
                            while (running) {
                                val n = try {
                                    Os.read(tun, buf, 0, BUF_SIZE)
                                } catch (e: android.system.ErrnoException) {
                                    when (e.errno) {
                                        11 /* EAGAIN */ -> continue // no packet yet
                                        9 /* EBADF */ -> break // tun fd closed (shutdown) -> clean exit
                                        else -> {
                                            Log.e(TAG, "tun read failed (thread exiting): $e", e)
                                            break
                                        }
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "tun read failed (thread exiting): $e", e)
                                    break
                                }
                                if (n < 0) continue
                                if (n == 0) {
                                    Log.e(TAG, "tun read returned 0 (thread exiting)")
                                    break
                                }
                                dispatch(buf, n)
                            }
                            Log.i(TAG, "forwarder thread exited")
                        }

    private val tunOut = FileOutputStream(tun).channel

        // 1.2b-lite: EVERY tun write goes through one bounded queue drained by one writer thread.
        // This removes the shared-buffer race (each packet is wrapped in a fresh ByteBuffer at drain
        // time), which is the prime suspect behind the BufferUnderflowException on session teardown.
        private val writerQueue = LinkedBlockingQueue<ByteArray>(TUN_WRITE_MAX)
        private val tunWriteDropped = AtomicInteger(0)
        private val tunWriteTotal = AtomicInteger(0)
        @Volatile private var writerStarted = false
        private val writerLock = Any()

        private fun startWriter() {
            synchronized(writerLock) {
                if (writerStarted) return
                writerStarted = true
                thread(start = true, name = "tun-writer") {
                                    while (running || !writerQueue.isEmpty()) {
                        val pkt = writerQueue.poll(250, TimeUnit.MILLISECONDS) ?: continue
                        runCatching {
                            tunOut.write(ByteBuffer.wrap(pkt))
                            tunWriteTotal.incrementAndGet()
                        }.onFailure {
                            Log.w(TAG, "tun write failed: $it")
                        }
                    }
                    Log.i(TAG, "tun writer exited")
                }
            }
        }

        init {
            // tun fd comes back non-blocking from VpnManagerService (it polls with
            // epoll); the read loop wants blocking semantics, so clear O_NONBLOCK.
            // F_GETFL=3, F_SETFL=4, O_NONBLOCK=0x800 (Bionic values).
            runCatching {
                val flags = Os.fcntlInt(tun, 3 /* F_GETFL */, 0)
                Os.fcntlInt(tun, 4 /* F_SETFL */, flags and 0x800.inv())
            }.onFailure { Log.w(TAG, "fcntl clear O_NONBLOCK failed: $it") }
        }

        fun shutdown() {
            running = false
            sessions.values.forEach { runCatching { it.close() } }
            sessions.clear()
        }

    // region dispatch

    private fun dispatch(pkt: ByteArray, len: Int) {
        if (len < 20) return
        val ver = pkt[0].toInt() ushr 4
        if (ver == 6) {
            v6Dropped.incrementAndGet()
            return // no v6 support — drop so apps fall back to IPv4
        }
        if (ver != 4) return

        val ihl = (pkt[0].toInt() and 0x0F) * 4
        val totalLen = ((pkt[2].toInt() and 0xFF) shl 8) or (pkt[3].toInt() and 0xFF)
        if (totalLen < ihl || totalLen > len) return

        val proto = pkt[9].toInt() and 0xFF
        val srcIp = ipToLong(pkt, 12)
        val dstIp = ipToLong(pkt, 16)
        val l4 = pkt.copyOfRange(ihl, totalLen)
        if (l4.size < 2) return
        val srcPort = shortOf(l4, 0)
        val dstPort = shortOf(l4, 2)
        when (proto) {
            17 -> {
                when (dstPort) {
                    53 -> {
                        dnsCount.incrementAndGet()
                        // DNS reaches the app: proxy to the real resolver and
                        // answer as the address the app queried (catches
                        // hardcoded 8.8.8.8 too — the :53 match is destination-agnostic).
                        getOrCreate(SessionKey(srcIp, srcPort, dstIp, dstPort, 17)) {
                                                    DnsSession(srcIp, srcPort, dstIp, dstPort)
                                                }?.feed(l4)
                    }
                    in BLACKHOLED_UDP_PORTS -> blackholed.incrementAndGet()
                                        else -> {
                                            val key = SessionKey(srcIp, srcPort, dstIp, dstPort, 17)
                                            if (isBlockedFlow(key, 17, srcIp, srcPort, dstIp, dstPort)) {
                                                blockedDrop.incrementAndGet() // silent UDP drop
                                            } else {
                                                getOrCreate(key) {
                                                                                                    UdpSession(srcIp, srcPort, dstIp, dstPort)
                                                                                                }?.feed(l4)
                                            }
                                        }
                }
            }
            6 -> {
                if (dstPort == DOT_PORT) {
                    // DoT (TCP 853): RST it. (UDP 853 = DoQ, blackholed above.)
                    rstCount.incrementAndGet()
                    val seq = intOf(l4, 4)
                    writeTun(buildTcp(longToIp(dstIp), dstPort, longToIp(srcIp), srcPort,
                        0, (seq + 1) and 0xFFFFFFFFL, 0x14 /* RST|ACK */, ByteArray(0)))
                    return
                }
                val key = SessionKey(srcIp, srcPort, dstIp, dstPort, 6)
                                if (isBlockedFlow(key, 6, srcIp, srcPort, dstIp, dstPort)) {
                                    // Blocked app: RST the connection instead of relaying it.
                                    blockedDrop.incrementAndGet()
                                    val seq = intOf(l4, 4)
                                    writeTun(buildTcp(longToIp(dstIp), dstPort, longToIp(srcIp), srcPort,
                                        0, (seq + 1) and 0xFFFFFFFFL, 0x14 /* RST|ACK */, ByteArray(0)))
                                } else {
                                    getOrCreate(key) {
                                                                            TcpSession(srcIp, srcPort, dstIp, dstPort)
                                                                        }?.feed(l4)
                                }
                            }
                            // ICMP and everything else: drop (PoC).
        }
    }

    /**
     * Lite-mode UID drop. Resolve the app owning this flow once (cache per 5-tuple), then ask
     * the policy whether that app is Blocked. Returns true when the flow is blocked (caller
     * decides RST vs silent drop). Enforcement is skipped entirely while paused.
     */
    private fun isBlockedFlow(
        key: SessionKey,
        proto: Int,
        srcIp: Long, srcPort: Int,
        dstIp: Long, dstPort: Int,
    ): Boolean {
        if (PolicyStore.enforcementPaused.get()) return false
        val uid = uidCache.computeIfAbsent(key) {
            resolveOwnerUid(proto, srcIp, srcPort, dstIp, dstPort)
        }
        if (uid <= 0) return false // system/unknown owner is never a blocked app
        val pm = vpn.packageManager
        val pkgs = try {
            pm.getPackagesForUid(uid)?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        // Task 2.2: full policy decision — explicit state (BLOCKED/OFFLINE) OR Pause Internet /
        // schedule windows / daily limits via StateResolver + EnforcementEngine.
        return pkgs.none { PolicyStore.networkAllowed(it, StateResolver.isSystemApp(pm, it)) }
    }

    private fun resolveOwnerUid(
        proto: Int, srcIp: Long, srcPort: Int, dstIp: Long, dstPort: Int,
    ): Int {
        return try {
            val cm = vpn.getSystemService(ConnectivityManager::class.java)
                ?: return -1
            cm.getConnectionOwnerUid(
                proto,
                InetSocketAddress(InetAddress.getByAddress(longToIp(srcIp)), srcPort),
                InetSocketAddress(InetAddress.getByAddress(longToIp(dstIp)), dstPort),
            )
        } catch (e: Exception) {
            -1
        }
    }

    // LRU: cap thread-blast. Sessions stamp lastSeen on each inbox put; on overflow evict the
            // idle-most entry (RST toward the app for TCP, and close its socket). Cheap linear scan
            // is fine: MAX_SESSIONS is small and the overflow path is rare.
            private fun evictOldest() {
                var oldestKey: SessionKey? = null
                var oldestTs = Long.MAX_VALUE
                var oldestProto = 0
                var oldestDstIp = 0L
                var oldestDstPort = 0
                var oldestSrcIp = 0L
                var oldestSrcPort = 0
                for ((k, s) in sessions) {
                    val t = s.lastSeen
                    if (t < oldestTs) {
                        oldestTs = t
                        oldestKey = k
                        oldestProto = k.proto
                        oldestDstIp = k.dst
                        oldestDstPort = k.dstPort
                        oldestSrcIp = k.src
                        oldestSrcPort = k.srcPort
                    }
                }
                val k = oldestKey ?: return
                val victim = sessions.remove(k) ?: return
                val kk = k
                runCatching { victim.close() }
                active.decrementAndGet()
                if (oldestProto == 6) {
                    // RST toward the app so it doesn't wait for a timeout on the evicted session.
                    writeTun(buildTcp(longToIp(oldestDstIp), oldestDstPort, longToIp(oldestSrcIp), oldestSrcPort,
                        0, 0, 0x04 /* RST */, ByteArray(0)))
                }
                Log.w(TAG, "evicted idle session $kk (oldest ts=$oldestTs)")
            }

            private inline fun getOrCreate(key: SessionKey, create: () -> Session): Session? {
            sessions[key]?.let { return it }
            if (active.get() >= MAX_SESSIONS) {
                evictOldest()
            }
            if (active.get() >= MAX_SESSIONS) return null
            val s = create()
            val prev = sessions.putIfAbsent(key, s)
        if (prev != null) {
            runCatching { s.close() }
            return prev
        }
        active.incrementAndGet()
        thread(start = true, name = "sess-${key.proto}-${key.srcPort}-${key.dstPort}") {
            try {
                s.run()
            } catch (e: Exception) {
                Log.d(TAG, "session ${key}: ${e.message}")
            } finally {
                sessions.remove(key)
                active.decrementAndGet()
            }
        }
        return s
    }

    // endregion

    // region UDP

    private inner class UdpSession(
        private val appIp: Long, private val appPort: Int,
        private val srvIp: Long, private val srvPort: Int
    ) : Session() {
        private var socket: DatagramSocket? = null

        override fun run() {
            val sock = DatagramSocket().apply { soTimeout = SESSION_IDLE_SECS * 1000 }
            vpn.protect(sock) // keep relay traffic OUT of the tunnel
            socket = sock
            while (running) {
                val pkt = try {
                    inbox.poll(SESSION_IDLE_SECS.toLong(), TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    null
                } ?: break
                if (pkt.size < 8) continue
                val payload = pkt.copyOfRange(8, pkt.size)
                sock.send(
                    DatagramPacket(
                        payload, payload.size,
                        InetSocketAddress(InetAddress.getByAddress(longToIp(srvIp)), srvPort)
                    )
                )
                // Sequential model: one response per sent datagram (PoC).
                val rbuf = ByteArray(BUF_SIZE)
                val rp = DatagramPacket(rbuf, rbuf.size)
                try {
                    sock.receive(rp)
                } catch (e: SocketTimeoutException) {
                    break // idle timeout
                }
                writeTun(buildUdp(longToIp(srvIp), srvPort, longToIp(appIp), appPort, rp.data, 0, rp.length))
            }
            sock.close()
        }

        override fun close() {
            socket?.close()
        }
    }

    /**
     * DNS proxy: forwards to the real resolver (1.1.1.1:53) but answers as if
     * the response came from the address the app actually queried, so the
     * app's kernel accepts it.
     */
    private inner class DnsSession(
        private val appIp: Long, private val appPort: Int,
        private val queriedIp: Long, private val queriedPort: Int
    ) : Session() {
        private var socket: DatagramSocket? = null

        override fun run() {
            val sock = DatagramSocket().apply { soTimeout = SESSION_IDLE_SECS * 1000 }
            vpn.protect(sock) // keep relay traffic OUT of the tunnel
            socket = sock
            val upstream =
                InetSocketAddress(InetAddress.getByAddress(longToIp(REAL_RESOLVER_IP)), REAL_RESOLVER_PORT)
            while (running) {
                val pkt = try {
                    inbox.poll(SESSION_IDLE_SECS.toLong(), TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    null
                } ?: break
                if (pkt.size < 8) continue
                val payload = pkt.copyOfRange(8, pkt.size)
                sock.send(DatagramPacket(payload, payload.size, upstream))
                // Sequential model: one response per sent datagram (PoC).
                val rbuf = ByteArray(BUF_SIZE)
                val rp = DatagramPacket(rbuf, rbuf.size)
                try {
                    sock.receive(rp)
                } catch (e: SocketTimeoutException) {
                    break // idle timeout
                }
                writeTun(buildUdp(longToIp(queriedIp), queriedPort, longToIp(appIp), appPort, rp.data, 0, rp.length))
            }
            sock.close()
        }

        override fun close() {
            socket?.close()
        }
    }

    // endregion

    // region TCP

    private inner class TcpSession(
        private val appIp: Long, private val appPort: Int,
        private val srvIp: Long, private val srvPort: Int
    ) : Session() {
        private var socket: Socket? = null
        @Volatile private var appAcked = 0L
        @Volatile private var srvSeq = 0L
        @Volatile private var finSent = false
        private val connectDone = java.util.concurrent.CountDownLatch(1)

        override fun run() {
            val sock = Socket()
            // An unconnected Socket() has no fd yet; bind to create it, otherwise
            // protect() silently fails and the relay loops back into the tunnel.
            sock.bind(null)
            if (!vpn.protect(sock)) Log.e(TAG, "protect(tcp socket) FAILED")
            socket = sock
            val outThread = thread(start = true, name = "tcp-out") { pumpOutbound(sock) }
            pumpInbound(sock)
            runCatching { sock.close() }
            outThread.join()
        }

        override fun close() {
            socket?.close()
        }

        private fun pumpInbound(sock: Socket) {
            var synSeen = false
            try {
                while (running) {
                    val pkt = try {
                        inbox.poll(SESSION_IDLE_SECS.toLong(), TimeUnit.SECONDS)
                    } catch (e: InterruptedException) {
                        null
                    } ?: break
                    if (pkt.size < 20) continue
                    val seq = intOf(pkt, 4)
                    // TCP data offset = high nibble of byte 12, in 32-bit words.
                    val off = ((pkt[12].toInt() and 0xF0) ushr 2)
                    if (off < 20 || off > pkt.size) continue // malformed header
                    val flags = pkt[13].toInt() and 0xFF
                    val payload = if (off < pkt.size) pkt.copyOfRange(off, pkt.size) else ByteArray(0)

                    when {
                        flags and 0x02 != 0 && synSeen -> { /* retransmitted SYN: ignore */ }
                        flags and 0x02 != 0 && payload.isEmpty() -> {
                            // App SYN: fake the handshake toward the app.
                            val appIsn = (seq + 1) and 0xFFFFFFFFL
                            appAcked = appIsn
                            srvSeq = (1 + Random.nextInt(Int.MAX_VALUE - 1)).toLong()
                            writeTun(buildTcp(longToIp(srvIp), srvPort, longToIp(appIp), appPort, srvSeq, appAcked, 0x12, ByteArray(0)))
                            srvSeq = (srvSeq + 1) and 0xFFFFFFFFL
                            synSeen = true
                            thread(start = true, name = "tcp-connect") {
                                try {
                                    sock.connect(InetSocketAddress(InetAddress.getByAddress(longToIp(srvIp)), srvPort), 10_000)
                                    connectDone.countDown()
                                } catch (e: Exception) {
                                    connectDone.countDown()
                                    Log.d(TAG, "tcp connect to :$srvPort failed: ${e.message}")
                                    runCatching {
                                        if (!finSent) {
                                            finSent = true
                                            writeTun(buildTcp(longToIp(srvIp), srvPort, longToIp(appIp), appPort, srvSeq, appAcked, 0x11, ByteArray(0)))
                                            srvSeq = (srvSeq + 1) and 0xFFFFFFFFL
                                        }
                                    }
                                    sock.close()
                                }
                            }
                        }
                        flags and 0x04 != 0 -> { // RST
                            sock.close()
                            break
                        }
                        synSeen && (payload.isNotEmpty() || flags and 0x01 != 0) -> {
                            if (seq != appAcked) {
                                sendAck() // retransmit / out-of-order: dup-ACK, drop
                            } else {
                                try {
                                    if (payload.isNotEmpty()) {
                                        connectDone.await(15, TimeUnit.SECONDS)
                                        sock.getOutputStream().write(payload)
                                        appAcked = (appAcked + payload.size) and 0xFFFFFFFFL
                                    }
                                    if (flags and 0x01 != 0) { // FIN consumes one seq
                                        appAcked = (appAcked + 1) and 0xFFFFFFFFL
                                        runCatching { sock.shutdownOutput() }
                                    }
                                    sendAck()
                                } catch (e: Exception) {
                                    sock.close()
                                    break
                                }
                            }
                        }
                        // Pure ACKs: the real socket's kernel handles its own ACKs.
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "tcp inbound pump ended: $e", e)
            }
        }

        private fun pumpOutbound(sock: Socket) {
            try {
                connectDone.await(15, TimeUnit.SECONDS)
                val inStream = sock.getInputStream()
                val buf = ByteArray(TCP_READ_MAX)
                while (true) {
                    val n = inStream.read(buf)
                    if (n < 0) {
                        sendFin()
                        break
                    }
                    if (n == 0) continue
                    // Split into MSS-sized segments so packets never exceed the tun MTU.
                    var o = 0
                    while (o < n) {
                        val c = minOf(TCP_MSS, n - o)
                        val seg = buildTcp(longToIp(srvIp), srvPort, longToIp(appIp), appPort, srvSeq, appAcked, 0x10, buf.copyOfRange(o, o + c))
                        srvSeq = (srvSeq + c) and 0xFFFFFFFFL
                        writeTun(seg)
                        o += c
                    }
                }
            } catch (e: Exception) {
                sendFin()
            }
        }

        private fun sendAck() {
            runCatching {
                writeTun(buildTcp(longToIp(srvIp), srvPort, longToIp(appIp), appPort, srvSeq, appAcked, 0x10, ByteArray(0)))
            }
        }

        private fun sendFin() {
            if (finSent) return
            finSent = true
            runCatching {
                writeTun(buildTcp(longToIp(srvIp), srvPort, longToIp(appIp), appPort, srvSeq, appAcked, 0x11, ByteArray(0)))
                srvSeq = (srvSeq + 1) and 0xFFFFFFFFL
            }
        }
    }

    // endregion

    // region packet building

    private fun writeTun(pkt: ByteArray) {
            startWriter() // idempotent — starts once on first use
            if (!writerQueue.offer(pkt)) {
                tunWriteDropped.incrementAndGet()
                Log.w(TAG, "tun writer queue full, dropping packet (dropped=${tunWriteDropped.get()})")
            }
        }

    private fun buildUdp(
        srcIp: ByteArray, srcPort: Int,
        dstIp: ByteArray, dstPort: Int,
        payload: ByteArray, payloadOff: Int, payloadLen: Int
    ): ByteArray {
        val udpLen = 8 + payloadLen
        val pkt = ByteArray(20 + udpLen)
        pkt[0] = 0x45
        writeShort(pkt, 2, 20 + udpLen)
        writeShort(pkt, 4, ipId.getAndIncrement() and 0xFFFF)
        writeShort(pkt, 6, 0x4000) // DF
        pkt[8] = 64
        pkt[9] = 17
        System.arraycopy(srcIp, 0, pkt, 12, 4)
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        writeShort(pkt, 20, srcPort)
        writeShort(pkt, 22, dstPort)
        writeShort(pkt, 24, udpLen)
        System.arraycopy(payload, payloadOff, pkt, 28, payloadLen)
        // UDP checksum (pseudo header).
        val pseudo = ByteArray(12)
        System.arraycopy(srcIp, 0, pseudo, 0, 4)
        System.arraycopy(dstIp, 0, pseudo, 4, 4)
        pseudo[9] = 17
        writeShort(pseudo, 10, udpLen)
        val s = cksum(pkt, 20, udpLen, pseudo)
        writeShort(pkt, 26, if (s == 0) 0xFFFF else s)
        writeShort(pkt, 10, cksum(pkt, 0, 20)) // IPv4 header checksum lives at byte 10
        return pkt
    }

    private fun buildTcp(
        srcIp: ByteArray, srcPort: Int,
        dstIp: ByteArray, dstPort: Int,
        seq: Long, ack: Long, flags: Int,
        payload: ByteArray
    ): ByteArray {
        val tcpLen = 20 + payload.size
        val pkt = ByteArray(20 + tcpLen)
        // IP header.
        pkt[0] = 0x45
        writeShort(pkt, 2, 20 + tcpLen)
        writeShort(pkt, 4, ipId.getAndIncrement() and 0xFFFF)
        writeShort(pkt, 6, 0x4000) // DF
        pkt[8] = 64
        pkt[9] = 6
        System.arraycopy(srcIp, 0, pkt, 12, 4)
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        // TCP header.
        writeShort(pkt, 20, srcPort)
        writeShort(pkt, 22, dstPort)
        writeInt(pkt, 24, seq)
        writeInt(pkt, 28, ack)
        pkt[32] = 0x50 // data offset = 5 words, no options
        pkt[33] = flags.toByte()
        writeShort(pkt, 34, 65535) // window
        System.arraycopy(payload, 0, pkt, 40, payload.size)
        // TCP checksum (pseudo header).
        val pseudo = ByteArray(12)
        System.arraycopy(srcIp, 0, pseudo, 0, 4)
        System.arraycopy(dstIp, 0, pseudo, 4, 4)
        pseudo[9] = 6
        writeShort(pseudo, 10, tcpLen)
        writeShort(pkt, 36, cksum(pkt, 20, tcpLen, pseudo))
        writeShort(pkt, 10, cksum(pkt, 0, 20)) // IPv4 header checksum lives at byte 10
        return pkt
    }

    private fun cksum(data: ByteArray, off: Int, len: Int, pseudo: ByteArray? = null): Int {
        var sum = 0L
        var i = off
        val end = off + len
        while (i + 1 < end) {
            sum += ((data[i].toLong() and 0xFF) shl 8) or (data[i + 1].toLong() and 0xFF)
            i += 2
        }
        if (i < end) sum += (data[i].toLong() and 0xFF) shl 8 // odd tail byte is padded low
        if (pseudo != null) {
            // Pseudo-header must be summed as big-endian 16-bit words, like the data.
            var j = 0
            while (j + 1 < pseudo.size) {
                sum += ((pseudo[j].toLong() and 0xFF) shl 8) or (pseudo[j + 1].toLong() and 0xFF)
                j += 2
            }
        }
        while (sum ushr 16 != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    // endregion

    // region ip helpers

    private fun ipToLong(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)

    private fun longToIp(v: Long): ByteArray =
        byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun shortOf(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun intOf(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)

    private fun writeShort(b: ByteArray, off: Int, v: Int) {
        b[off] = (v ushr 8).toByte()
        b[off + 1] = v.toByte()
    }

    private fun writeInt(b: ByteArray, off: Int, v: Long) {
        b[off] = (v ushr 24).toByte()
        b[off + 1] = (v ushr 16).toByte()
        b[off + 2] = (v ushr 8).toByte()
        b[off + 3] = v.toByte()
    }

    // endregion
}
