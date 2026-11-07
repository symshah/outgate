package com.outgate.family.agent.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.util.Log
import android.net.VpnService

/**
 * Task 1.2 — PoC enforcement VPN.
 *
 * Proves the PRD's risk item (userspace VPN packet path):
 *  - DNS rewrites to the app (127.0.0.1) — queries then hit [PacketForwarder]
 *  - UDP 443 (QUIC) + 853 (DoT) blackholed — no bypass around the policy layer
 *  - everything else relayed through userspace sockets
 *
 * Known PoC limits (accepted per PRD): IPv4 only (IPv6 not routed = blocked),
 * QUIC over a userspace UDP relay is the weak link — this task exists to learn
 * exactly where it breaks.
 */
class AgentVpnService : VpnService() {

    companion object {
        private const val TAG = "AgentVpn"
        private const val CHANNEL_ID = "agent-vpn"
        private const val NOTIFICATION_ID = 1
        const val ACTION_START = "com.outgate.family.agent.vpn.START"
        const val ACTION_STOP = "com.outgate.family.agent.vpn.STOP"
    }

    private var tunFd: android.os.ParcelFileDescriptor? = null
    private var forwarder: PacketForwarder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotif()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startVpn()
            ACTION_STOP -> stopVpn()
            else -> Log.w(TAG, "onStartCommand without recognized action; ignoring")
        }
        return START_NOT_STICKY
    }

    private fun startVpn() {
        if (tunFd != null) return

        val builder = Builder()
            // IPv4 only on purpose: no IPv6 address added, so v6 is not routed (= blocked).
            .addAddress("10.8.0.2", 32)
            .addRoute("0.0.0.0", 0)
            // DNS lands in our userspace stack; PacketForwarder answers it.
            .addDnsServer("127.0.0.1")
            .setSession("OutGate Family")

        tunFd = builder.establish()
        forwarder = PacketForwarder(tunFd!!.fileDescriptor, this).also { it.start() }
        Log.i(TAG, "VPN up")
    }

    private fun stopVpn() {
        forwarder?.shutdown()
        forwarder = null
        // Closing the tun fd unblocks the dispatcher's read.
        tunFd?.close()
        tunFd = null
        stopSelf()
        Log.i(TAG, "VPN down")
    }

    private fun startForegroundNotif() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "OutGate Family agent", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OutGate Family agent")
            .setContentText("PoC VPN enforcement active")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        // foregroundServiceType="dataSync" is declared in the manifest (single type => inferred).
        startForeground(NOTIFICATION_ID, notif)
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
