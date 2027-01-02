package com.akimidy.dnsvpn.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.akimidy.dnsvpn.MainActivity
import com.akimidy.dnsvpn.account.AccountStore
import com.akimidy.dnsvpn.account.VpnAccount
import java.util.concurrent.Executors

class VpnTunnelService : VpnService() {
    companion object {
        const val ACTION_START = "com.akimidy.dnsvpn.START"
        const val ACTION_STOP = "com.akimidy.dnsvpn.STOP"
        const val EXTRA_ACCOUNT_JSON = "account_json"
        private const val CHANNEL_ID = "akimidy_vpn"
        private const val NOTIFICATION_ID = 7201
        private const val MTU = 1500
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val expiryHandler = Handler(Looper.getMainLooper())
    @Volatile private var activeExpiryMillis = AccountStore.NO_EXPIRY
    private val expiryCheck = object : Runnable {
        override fun run() {
            val remaining = activeExpiryMillis - System.currentTimeMillis()
            if (activeExpiryMillis == AccountStore.NO_EXPIRY) return
            if (remaining <= 0) {
                executor.execute {
                    VpnStatus.log("Locked profile expired; disconnecting tunnel")
                    ConnectionHistory.record(this@VpnTunnelService, "Locked profile expired; disconnected")
                    shutdown()
                }
            } else {
                expiryHandler.postDelayed(this, remaining)
            }
        }
    }
    private var tun: ParcelFileDescriptor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var supervisor: TunnelSupervisor? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var lastNetwork: Network? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> executor.execute {
                ConnectionHistory.record(this, "Disconnected by user")
                shutdown()
            }
            ACTION_START -> {
                startForeground(NOTIFICATION_ID, notification("Starting VPN"))
                val json = intent.getStringExtra(EXTRA_ACCOUNT_JSON)
                executor.execute { startTunnel(json) }
            }
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(accountJson: String?) {
        try {
            shutdownQuietly()
            val accountStore = AccountStore(this)
            if (accountStore.isLocked() && accountStore.isExpired()) {
                error("This locked configuration has expired.")
            }
            activeExpiryMillis = if (accountStore.isLocked()) accountStore.expiresAtMillis()
                else AccountStore.NO_EXPIRY
            val account = accountJson?.let { VpnAccount.fromJson(it) }
                ?: accountStore.load()
                ?: error("No account configured.")
            account.validate()?.let { error(it) }
            ConnectionHistory.record(this, "VPN service started for profile “${account.name}”")

            val builder = Builder()
                .setSession("Akimidy tunnel")
                .setMtu(MTU)
                .addAddress("10.77.0.2", 32)
                .addRoute("0.0.0.0", 0)
                // IPv6 is routed into the tunnel and dropped there, so it cannot leak around the VPN.
                .addAddress("fd00:77::2", 128)
                .addRoute("::", 0)
                // A real resolver address: DNS goes through tun2socks -> Xray -> server, no leak.
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
            // The app (and the engines it launches) must bypass its own VPN, or the DNS tunnel would loop.
            try { builder.addDisallowedApplication(packageName) } catch (ignored: Exception) {}
            val iface = builder.establish() ?: error("Android did not grant a VPN interface.")
            tun = iface

            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AkimidyDnsVpn:cpu").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }

            val sup = TunnelSupervisor(applicationContext, account, iface.fd, MTU) { state, _ ->
                updateNotification(state)
            }
            supervisor = sup
            sup.start()
            registerNetworkCallback()
            if (activeExpiryMillis != AccountStore.NO_EXPIRY) {
                expiryHandler.postDelayed(
                    expiryCheck,
                    (activeExpiryMillis - System.currentTimeMillis()).coerceAtLeast(0)
                )
            }
        } catch (e: Exception) {
            VpnStatus.log("Not connected: ${e.message}")
            ConnectionHistory.record(this, "Could not start VPN: ${e.message ?: e.javaClass.simpleName}")
            VpnStatus.set("Error: ${e.message ?: "engine error"}", "")
            updateNotification("Not connected: ${e.message ?: "engine error"}")
            shutdownQuietly()
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        lastNetwork = null
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val previous = lastNetwork
                lastNetwork = network
                // The first event is just the current network; later ones mean it changed.
                if (previous != null && previous != network) supervisor?.onNetworkChanged()
            }
        }
        netCallback = cb
        try { cm.registerDefaultNetworkCallback(cb) } catch (ignored: Exception) { netCallback = null }
    }

    private fun shutdownQuietly() {
        expiryHandler.removeCallbacks(expiryCheck)
        activeExpiryMillis = AccountStore.NO_EXPIRY
        val cm = getSystemService(ConnectivityManager::class.java)
        netCallback?.let { runCatching { cm?.unregisterNetworkCallback(it) } }
        netCallback = null
        runCatching { supervisor?.stop() }
        supervisor = null
        runCatching { tun?.close() }
        tun = null
        runCatching { wakeLock?.release() }
        wakeLock = null
    }

    private fun shutdown() {
        shutdownQuietly()
        VpnStatus.set("Disconnected", "")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        ConnectionHistory.record(this, "VPN permission revoked by Android")
        executor.execute { shutdown() }
        super.onRevoke()
    }

    override fun onDestroy() {
        shutdownQuietly()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "VPN status", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(status: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_warning)
        .setContentTitle("Akimidy tunnel")
        .setContentText(status)
        .setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )).build()

    private fun updateNotification(status: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(status))
    }
}
