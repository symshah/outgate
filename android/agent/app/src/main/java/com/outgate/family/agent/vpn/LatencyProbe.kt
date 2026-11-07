package com.outgate.family.agent.vpn

import android.net.VpnService
import android.util.Log
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Measures relay-added latency without ICMP (our tun relay drops pings).
 *
 * Samples TCP connect() time to a fixed remote host N times and returns the median. Run once
 * with the VPN off (direct baseline) and once with the VPN on (relayed); the median delta is
 * the relay's added latency. Task 1.4's acceptance is "< 5 ms median added".
 *
 * Target is configurable; default 1.1.1.1:443 (Cloudflare — reachable both directly and via any
 * path). A vpn.protect socket is used when running through the tunnel so the probe's own
 * socket doesn't re-enter the tunnel.
 */
object LatencyProbe {

    private const val TAG = "LatencyProbe"
    private const val SAMPLES = 50
    private const val CONNECT_TIMEOUT_MS = 1500

    fun run(
        host: String = "1.1.1.1",
        port: Int = 443,
        vpn: VpnService? = null,
        onDone: (medianMs: Double) -> Unit = {},
    ) {
        thread(start = true, name = "latency-probe") {
            val times = mutableListOf<Double>()
            val addr = InetSocketAddress(host, port)
            for (i in 0 until SAMPLES) {
                val t0 = System.nanoTime()
                val ok = try {
                    Socket().use { s ->
                        if (vpn != null) vpn.protect(s)
                        s.connect(addr, CONNECT_TIMEOUT_MS)
                        true
                    }
                } catch (e: Exception) {
                    false
                }
                if (ok) {
                    val ms = (System.nanoTime() - t0) / 1_000_000.0
                    times.add(ms)
                }
            }
            val med = median(times)
            Log.i(TAG, "TCP connect median to $host:$port = ${String.format("%.1f", med)} ms (n=${times.size} ok / $SAMPLES)")
            onDone(med)
        }
    }

    private fun median(samples: List<Double>): Double {
        if (samples.isEmpty()) return Double.NaN
        Collections.sort(samples)
        val mid = samples.size / 2
        return if (samples.size % 2 == 1) samples[mid]
        else (samples[mid - 1] + samples[mid]) / 2.0
    }
}