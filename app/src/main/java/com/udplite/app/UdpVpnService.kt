package com.udplite.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import hev.sockstun.TProxyService
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean

class UdpVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    private var hysteriaProcess: Process? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val stopping = AtomicBoolean(false)
    private var lostOnce = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_SHARENET -> {
                if (isRunning) {
                    ShareNetManager.applyFromConfig(UdpConfig.load(this), SOCKS_PORT)
                }
                return START_STICKY
            }
            else -> {
                startTunnel()
                return START_STICKY
            }
        }
    }

    private fun startTunnel() {
        if (isRunning) return
        stopping.set(false)
        lostOnce = false
        activeInstance = this

        val cfg = UdpConfig.load(this)
        if (cfg.isExpired()) {
            LogBus.add("GAGAL: Config sudah kedaluwarsa (${cfg.configExpireDate})", LogBus.CAT_UDP)
            statusText = "Config Expired"
            stopSelf()
            return
        }

        val parsed = cfg.parseAccount()
        if (parsed == null) {
            LogBus.add("ERROR: Format akun kosong. Gunakan host:port@user:pass", LogBus.CAT_UDP)
            statusText = "Akun kosong"
            stopSelf()
            return
        }

        LogBus.redactSecrets = cfg.lockedAccount
        LogBus.secretTokens = if (cfg.lockedAccount) cfg.secretList() else emptyList()

        val displaySrv = if (cfg.lockedAccount) "[LOCKED SERVER]" else parsed.server

        createNotificationChannel()
        startForegroundSafe(buildNotification("Menghubungkan ke $displaySrv..."))
        if (cfg.wakeLock) acquireWakeLock()

        Thread {
            try {
                isRunning = true
                statusText = "Menghubungkan..."
                LogBus.add("Memulai UDP Lite -> $displaySrv (${cfg.tweakSummary()})", LogBus.CAT_UDP)

                val hyJsonFile = File(filesDir, "hysteria.json")
                hyJsonFile.writeText(cfg.toHysteriaJson(SOCKS_PORT))
                hyJsonFile.setReadable(true, true)

                val tproxyFile = File(filesDir, "tproxy.conf")
                tproxyFile.writeText(
                    """
                    tunnel:
                      mtu: ${cfg.mtu}
                      ipv4: 10.10.10.2
                    socks5:
                      port: $SOCKS_PORT
                      address: 127.0.0.1
                      udp: 'udp'
                    misc:
                      task-stack-size: 81920
                      connect-timeout: 5000
                      read-write-timeout: 60000
                      log-level: warn
                    """.trimIndent()
                )

                startHysteriaProcess(hyJsonFile)
                Thread.sleep(450)

                val builder = Builder()
                    .setSession("UDP Lite")
                    .setMtu(cfg.mtu)
                    .addAddress("10.10.10.2", 30)
                    .addRoute("0.0.0.0", 0)

                if (cfg.enableDns) {
                    val d1 = cfg.dnsPrimary.trim().ifEmpty { "1.1.1.1" }
                    val d2 = cfg.dnsSecondary.trim()
                    builder.addDnsServer(d1)
                    if (d2.isNotEmpty() && d2 != d1) {
                        try { builder.addDnsServer(d2) } catch (_: Exception) {}
                    }
                } else {
                    builder.addDnsServer("1.1.1.1")
                }

                try {
                    builder.addDisallowedApplication(packageName)
                } catch (e: Exception) {
                    LogBus.add("Warn bypass self: ${e.message}", LogBus.CAT_UDP)
                }

                for (pkg in cfg.excludedApps) {
                    if (pkg != packageName) {
                        try { builder.addDisallowedApplication(pkg) } catch (_: Exception) {}
                    }
                }

                val pfd = builder.establish()
                if (pfd == null) {
                    LogBus.add("ERROR: Gagal membuat tun0 (izin VPN ditolak)", LogBus.CAT_UDP)
                    stopTunnel()
                    return@Thread
                }
                tunInterface = pfd

                TProxyService.TProxyStartService(tproxyFile.absolutePath, pfd.fd)
                statusText = "Terhubung ($displaySrv)"
                LogBus.add("tun0 aktif (MTU=${cfg.mtu}) -> SOCKS5 127.0.0.1:$SOCKS_PORT", LogBus.CAT_UDP)
                updateNotification("Aktif • $displaySrv")

                ShareNetManager.applyFromConfig(cfg, SOCKS_PORT)
                registerNetworkWatcher()

                if (cfg.autoSyncPingIp && !PingService.isRunning) {
                    val pi = Intent(this, PingService::class.java).apply { action = PingService.ACTION_START }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(pi) else startService(pi)
                }
            } catch (e: Exception) {
                LogBus.add("FATAL: ${e.message}", LogBus.CAT_UDP)
                stopTunnel()
            }
        }.start()
    }

    @Synchronized
    private fun startHysteriaProcess(configFile: File) {
        try { hysteriaProcess?.destroy() } catch (_: Exception) {}
        val bin = File(applicationInfo.nativeLibraryDir, "libhysteria.so")
        if (!bin.exists()) {
            throw IllegalStateException("Binary libhysteria.so tidak ditemukan di ${bin.absolutePath}")
        }
        val pb = ProcessBuilder(bin.absolutePath, "client", "-c", configFile.absolutePath)
            .directory(filesDir)
            .redirectErrorStream(true)
        val proc = pb.start()
        hysteriaProcess = proc
        LogBus.add("Core libhysteria.so dijalankan", LogBus.CAT_UDP)

        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        line?.let { LogBus.add(it, LogBus.CAT_UDP) }
                    }
                }
            } catch (_: Exception) {
            }
            if (!stopping.get() && isRunning) {
                LogBus.add("Core UDP berhenti, mencoba ulang...", LogBus.CAT_UDP)
            }
        }.start()
    }

    fun restartCoreOnNewIp(newIp: String) {
        if (!isRunning || stopping.get()) return
        Thread {
            try {
                val cfg = UdpConfig.load(this)
                val hyJsonFile = File(filesDir, "hysteria.json")
                if (!hyJsonFile.exists()) {
                    hyJsonFile.writeText(cfg.toHysteriaJson(SOCKS_PORT))
                }
                LogBus.add("IP baru ($newIp) -> Restart instan core UDP (Keep VPNService=${cfg.keepVpnService})", LogBus.CAT_UDP)
                startHysteriaProcess(hyJsonFile)
                val srv = if (cfg.lockedAccount) "[LOCKED SERVER]" else (cfg.parseAccount()?.server ?: "")
                statusText = "Terhubung ($srv)"
                updateNotification("Aktif • $srv • IP $newIp")
            } catch (e: Exception) {
                LogBus.add("Gagal restart core: ${e.message}", LogBus.CAT_UDP)
            }
        }.start()
    }

    private fun registerNetworkWatcher() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (isRunning && !stopping.get()) {
                    lostOnce = true
                    val cfg = UdpConfig.load(this@UdpVpnService)
                    if (cfg.keepVpnService) {
                        LogBus.add("Jaringan fisik terputus (Keep VPNService menahan tun0)...", LogBus.CAT_UDP)
                        statusText = "Menunggu jaringan (tun0 standby)..."
                    } else {
                        LogBus.add("Jaringan terputus, menghentikan tunnel...", LogBus.CAT_UDP)
                        stopTunnel()
                    }
                }
            }

            override fun onAvailable(network: Network) {
                if (isRunning && !stopping.get() && lostOnce) {
                    lostOnce = false
                    Thread {
                        try {
                            Thread.sleep(500)
                            if (isRunning && !stopping.get()) {
                                restartCoreOnNewIp(NetworkUtils.getCellularIpv4())
                            }
                        } catch (_: Exception) {}
                    }.start()
                }
            }
        }
        netCallback = cb
        try {
            cm.registerNetworkCallback(req, cb)
        } catch (e: Exception) {
            LogBus.add("NetworkCallback error: ${e.message}", LogBus.CAT_UDP)
        }
    }

    private fun stopTunnel() {
        if (!stopping.compareAndSet(false, true)) return
        LogBus.add("Menghentikan UDP Lite...", LogBus.CAT_UDP)

        val cfg = UdpConfig.load(this)
        if (cfg.autoSyncPingIp && PingService.isRunning) {
            startService(Intent(this, PingService::class.java).apply { action = PingService.ACTION_STOP })
        }

        ShareNetManager.stopAll()

        netCallback?.let { cb ->
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(cb)
            } catch (_: Exception) {}
        }
        netCallback = null

        try { TProxyService.TProxyStopService() } catch (_: Exception) {}
        try { hysteriaProcess?.destroy() } catch (_: Exception) {}
        hysteriaProcess = null
        try { tunInterface?.close() } catch (_: Exception) {}
        tunInterface = null

        // Wipe temporary config file for security
        try { File(filesDir, "hysteria.json").delete() } catch (_: Exception) {}

        releaseWakeLock()
        isRunning = false
        activeInstance = null
        statusText = "Terputus"
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        LogBus.add("Tunnel dihentikan.", LogBus.CAT_UDP)
    }

    override fun onRevoke() {
        LogBus.add("Izin VPN dicabut oleh sistem.", LogBus.CAT_UDP)
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UDPLite::TunnelWakeLock").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "UDP Lite VPN", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun startForegroundSafe(notif: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, UdpVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn)
            .setContentTitle("UDP Lite")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Putus", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        if (!isRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "com.udplite.app.START"
        const val ACTION_STOP = "com.udplite.app.STOP"
        const val ACTION_REFRESH_SHARENET = "com.udplite.app.REFRESH_SHARENET"
        private const val CHANNEL_ID = "udp_lite_vpn"
        private const val NOTIF_ID = 1001
        const val SOCKS_PORT = 10808

        @Volatile var isRunning: Boolean = false
        @Volatile var statusText: String = "Terputus"
        @Volatile private var activeInstance: UdpVpnService? = null

        fun notifyNetworkRestored(newIp: String) {
            activeInstance?.restartCoreOnNewIp(newIp)
        }

        fun getTrafficStats(): Pair<Long, Long> {
            return try {
                if (!isRunning) return 0L to 0L
                val s = TProxyService.TProxyGetStats()
                if (s != null && s.size >= 4) s[1] to s[3] else 0L to 0L
            } catch (_: Exception) {
                0L to 0L
            }
        }
    }
}
