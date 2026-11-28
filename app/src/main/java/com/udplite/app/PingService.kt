package com.udplite.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import rikka.shizuku.Shizuku
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PingService : Service() {

    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val stopping = AtomicBoolean(false)
    private val probePool: ExecutorService = Executors.newCachedThreadPool()

    private var shellService: IShellService? = null
    private var shizukuBound = false
    private val shizukuConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shellService = IShellService.Stub.asInterface(service)
            shizukuBound = true
            LogBus.add("Shizuku UserService terhubung", LogBus.CAT_PING)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            shizukuBound = false
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMonitor()
                return START_NOT_STICKY
            }
            ACTION_TEST_AIRPLANE -> {
                Thread {
                    val cfg = PingConfig.load(this)
                    val oldIp = NetworkUtils.getCellularIpv4()
                    LogBus.add("Tes Mode Pesawat (${cfg.execMode}) | IP awal: $oldIp", LogBus.CAT_PING)
                    val newIp = toggleAirplaneAndWait(cfg, oldIp)
                    LogBus.add("Tes selesai | IP baru: $newIp", LogBus.CAT_PING)
                    if (UdpVpnService.isRunning) {
                        UdpVpnService.notifyNetworkRestored(newIp)
                    }
                }.start()
                if (!isRunning) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_HUNT_IP -> {
                val prefixes = intent.getStringExtra(EXTRA_PREFIXES) ?: ""
                startIpHunt(prefixes)
                return START_NOT_STICKY
            }
            ACTION_STOP_HUNT -> {
                hunting.set(false)
                if (!isRunning) stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startMonitor()
                return START_STICKY
            }
        }
    }

    private fun startMonitor() {
        if (isRunning) return
        stopping.set(false)
        isRunning = true
        failCount = 0
        toggleCount = 0
        currentIp = NetworkUtils.getCellularIpv4()
        statusText = "Memantau..."

        createNotificationChannel()
        startForegroundSafe(buildNotification("PingIP aktif • IP: $currentIp"))
        acquireWakeLock()

        val cfg0 = PingConfig.load(this)
        LogBus.maxLines = cfg0.maxLogLines
        if (cfg0.execMode == PingConfig.MODE_SHIZUKU) {
            bindShizukuIfReady()
        }

        LogBus.add("PingIP v4.7 aktif (${cfg0.execMode} | ${cfg0.pingMethod} | IP: $currentIp)", LogBus.CAT_PING)

        workerThread = Thread({
            var consecutiveToggles = 0
            while (!stopping.get() && isRunning) {
                val cfg = PingConfig.load(this)
                LogBus.maxLines = cfg.maxLogLines
                currentIp = NetworkUtils.getCellularIpv4()

                if (cfg.pauseOnWifi && NetworkUtils.isWifiConnected(this)) {
                    statusText = "Pause (Wi-Fi aktif)"
                    sleepSafe((cfg.watcherSec * 1000).toLong().coerceAtLeast(300L))
                    continue
                }

                val (ok, ms, detail) = runPingCheckWithHardTimeout(cfg)
                if (ok) {
                    failCount = 0
                    consecutiveToggles = 0
                    lastPingMs = ms
                    statusText = "OK ${ms}ms | IP: $currentIp"
                    if (!cfg.compactLog) {
                        LogBus.add("OK ${ms}ms ($detail) | IP: $currentIp", LogBus.CAT_PING)
                    }
                    updateNotification("OK ${ms}ms • IP: $currentIp")
                    sleepSafe((cfg.intervalSec * 1000).toLong().coerceAtLeast(200L))
                } else {
                    failCount++
                    lastPingMs = -1
                    statusText = "TIMEOUT ($failCount/${cfg.failThreshold})"
                    LogBus.add("TIMEOUT ($failCount/${cfg.failThreshold}) [$detail] | IP: $currentIp", LogBus.CAT_PING)
                    updateNotification("Timeout $failCount/${cfg.failThreshold} • IP: $currentIp")

                    if (failCount >= cfg.failThreshold) {
                        if (cfg.antiLoopLimit > 0 && consecutiveToggles >= cfg.antiLoopLimit) {
                            LogBus.add(
                                "Anti-Loop aktif ($consecutiveToggles toggle). Jeda ${cfg.antiLoopCooldownSec}s...",
                                LogBus.CAT_PING
                            )
                            statusText = "Anti-Loop jeda ${cfg.antiLoopCooldownSec}s"
                            sleepSafe((cfg.antiLoopCooldownSec * 1000).toLong())
                            consecutiveToggles = 0
                            failCount = 0
                            continue
                        }

                        val oldIp = currentIp
                        statusText = "Toggle Mode Pesawat..."
                        updateNotification("Mode Pesawat aktif...")
                        val newIp = toggleAirplaneAndWait(cfg, oldIp)
                        currentIp = newIp
                        failCount = 0
                        toggleCount++
                        consecutiveToggles++
                        LogBus.add("Refresh IP #$toggleCount: $oldIp -> $newIp", LogBus.CAT_PING)
                        if (UdpVpnService.isRunning) {
                            UdpVpnService.notifyNetworkRestored(newIp)
                        }
                    } else {
                        sleepSafe((cfg.intervalSec * 1000).toLong().coerceAtLeast(200L))
                    }
                }
            }
        }, "PingIP-Worker").also { it.start() }
    }

    private fun startIpHunt(prefixCsv: String) {
        val prefixes = prefixCsv.split(",", " ", ";").map { it.trim() }.filter { it.isNotEmpty() }
        if (prefixes.isEmpty()) {
            LogBus.add("IP Hunter: Prefix kosong", LogBus.CAT_PING)
            return
        }
        if (hunting.getAndSet(true)) return
        Thread({
            val cfg = PingConfig.load(this)
            var tries = 0
            LogBus.add("IP Hunter dimulai. Target prefix: ${prefixes.joinToString(", ")}", LogBus.CAT_PING)
            while (hunting.get() && tries < 30) {
                val ip = NetworkUtils.getCellularIpv4()
                currentIp = ip
                if (prefixes.any { ip.startsWith(it) }) {
                    LogBus.add("IP Hunter COCOK! IP ditemukan: $ip", LogBus.CAT_PING)
                    if (UdpVpnService.isRunning) {
                        UdpVpnService.notifyNetworkRestored(ip)
                    }
                    break
                }
                tries++
                LogBus.add("IP Hunter #$tries ($ip tidak cocok) -> Mode Pesawat...", LogBus.CAT_PING)
                val nextIp = toggleAirplaneAndWait(cfg, ip)
                currentIp = nextIp
                if (prefixes.any { nextIp.startsWith(it) }) {
                    LogBus.add("IP Hunter BERHASIL! IP baru: $nextIp", LogBus.CAT_PING)
                    if (UdpVpnService.isRunning) {
                        UdpVpnService.notifyNetworkRestored(nextIp)
                    }
                    break
                }
            }
            hunting.set(false)
            LogBus.add("IP Hunter selesai.", LogBus.CAT_PING)
        }, "IP-Hunter").start()
    }

    private fun runPingCheckWithHardTimeout(cfg: PingConfig): Triple<Boolean, Long, String> {
        val timeoutMs = (cfg.timeoutSec * 1000).toInt().coerceAtLeast(300)
        val primary = runSingleHardTimeout(cfg.targetPrimary, cfg.pingMethod, timeoutMs)
        if (primary.first) return primary
        if (cfg.targetBackup.isNotEmpty()) {
            val backup = runSingleHardTimeout(cfg.targetBackup, cfg.pingMethod, timeoutMs)
            if (backup.first) return backup
        }
        return primary
    }

    private fun runSingleHardTimeout(rawTarget: String, method: String, timeoutMs: Int): Triple<Boolean, Long, String> {
        val fut = probePool.submit(Callable { testSingleTarget(rawTarget, method, timeoutMs) })
        return try {
            // Hard timeout mencegah DNS hang memblokir PingIP lebih lama dari timeoutSec
            fut.get(timeoutMs + 250L, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            fut.cancel(true)
            Triple(false, -1L, "HARD_TIMEOUT")
        } catch (e: Exception) {
            fut.cancel(true)
            Triple(false, -1L, e.javaClass.simpleName)
        }
    }

    private fun testSingleTarget(rawTarget: String, method: String, timeoutMs: Int): Triple<Boolean, Long, String> {
        val start = System.currentTimeMillis()
        return try {
            val clean = rawTarget.trim()
            when (method) {
                PingConfig.PING_TCP_443 -> {
                    val hostPort = clean.removePrefix("https://").removePrefix("http://").substringBefore("/")
                    val host = hostPort.substringBefore(":")
                    val port = hostPort.substringAfter(":", "443").toIntOrNull() ?: 443
                    Socket().use { s ->
                        s.soTimeout = timeoutMs
                        s.connect(InetSocketAddress(host, port), timeoutMs)
                    }
                    Triple(true, System.currentTimeMillis() - start, "TCP:$port")
                }
                else -> {
                    val urlStr = if (clean.startsWith("http://") || clean.startsWith("https://")) {
                        clean
                    } else if (method == PingConfig.PING_HTTPS_HEAD) {
                        "https://$clean"
                    } else {
                        "http://$clean"
                    }
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = if (method == PingConfig.PING_HTTPS_HEAD) "HEAD" else "GET"
                        connectTimeout = timeoutMs
                        readTimeout = timeoutMs
                        useCaches = false
                        instanceFollowRedirects = false
                        setRequestProperty("Connection", "close")
                    }
                    val code = conn.responseCode
                    conn.disconnect()
                    val ok = code in 200..399
                    Triple(ok, System.currentTimeMillis() - start, "HTTP $code")
                }
            }
        } catch (e: Exception) {
            Triple(false, -1L, e.javaClass.simpleName)
        }
    }

    private fun toggleAirplaneAndWait(cfg: PingConfig, oldIp: String): String {
        val cmdOn = "(cmd connectivity airplane-mode enable 2>/dev/null || (settings put global airplane_mode_on 1 && am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true))"
        val cmdOff = "(cmd connectivity airplane-mode disable 2>/dev/null || (settings put global airplane_mode_on 0 && am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false))"

        when (cfg.execMode) {
            PingConfig.MODE_ROOT -> {
                if (cfg.airplaneDelaySec <= 0.0) {
                    val (ok, out) = PersistentRootShell.exec("$cmdOn; $cmdOff", 6000)
                    if (!ok) LogBus.add("Root toggle gagal: $out", LogBus.CAT_PING)
                } else {
                    val (ok1, out1) = PersistentRootShell.exec(cmdOn, 4500)
                    if (!ok1) LogBus.add("Root airplane ON gagal: $out1", LogBus.CAT_PING)
                    sleepSafe((cfg.airplaneDelaySec * 1000).toLong())
                    val (ok2, out2) = PersistentRootShell.exec(cmdOff, 4500)
                    if (!ok2) LogBus.add("Root airplane OFF gagal: $out2", LogBus.CAT_PING)
                }
            }
            PingConfig.MODE_SHIZUKU -> {
                if (!shizukuBound || shellService == null) {
                    bindShizukuIfReady()
                    sleepSafe((cfg.shizukuRetrySec * 1000).toLong().coerceAtLeast(500L))
                }
                val svc = shellService
                if (svc != null) {
                    try {
                        if (cfg.airplaneDelaySec <= 0.0) {
                            svc.exec("$cmdOn; $cmdOff")
                        } else {
                            svc.exec(cmdOn)
                            sleepSafe((cfg.airplaneDelaySec * 1000).toLong())
                            svc.exec(cmdOff)
                        }
                    } catch (e: Exception) {
                        LogBus.add("Shizuku exec error: ${e.message}", LogBus.CAT_PING)
                    }
                } else {
                    LogBus.add("Shizuku belum terhubung/diizinkan!", LogBus.CAT_PING)
                }
            }
            PingConfig.MODE_ASSISTANT -> {
                val triggered = PingAssistantService.instance?.triggerAssistToggle() == true
                if (!triggered) {
                    LogBus.add("Asisten Digital belum aktif. Atur UDP Lite sbg Asisten default.", LogBus.CAT_PING)
                }
                sleepSafe(((cfg.airplaneDelaySec + 2.0) * 1000).toLong())
            }
        }

        return if (cfg.postToggleMode == PingConfig.POST_IP_CHANGE) {
            waitForNewCellularIp(oldIp, cfg.ipWaitMaxSec, cfg.ipStabilizeSec)
        } else {
            sleepSafe((cfg.cooldownSec * 1000).toLong())
            NetworkUtils.getCellularIpv4()
        }
    }

    private fun waitForNewCellularIp(oldIp: String, maxWaitSec: Double, stabilizeSec: Double): String {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val latch = CountDownLatch(1)
        val callbackIp = AtomicReference<String>("-")

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                for (la in linkProperties.linkAddresses) {
                    val addr = la.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        callbackIp.set(ip)
                        if (oldIp == "-" || ip != oldIp) {
                            latch.countDown()
                        }
                        break
                    }
                }
            }

            override fun onAvailable(network: Network) {
                val lp = try { cm.getLinkProperties(network) } catch (_: Exception) { null }
                if (lp != null) onLinkPropertiesChanged(network, lp)
            }
        }
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {}

        val deadline = System.currentTimeMillis() + (maxWaitSec * 1000).toLong()
        var foundIp = "-"
        try {
            while (!stopping.get() && System.currentTimeMillis() < deadline) {
                latch.await(250, TimeUnit.MILLISECONDS)
                val cbIp = callbackIp.get()
                val nowIp = if (cbIp != "-") cbIp else NetworkUtils.getCellularIpv4()
                if (nowIp != "-" && (oldIp == "-" || nowIp != oldIp)) {
                    foundIp = nowIp
                    break
                }
                if (nowIp != "-" && System.currentTimeMillis() > deadline - 2500) {
                    foundIp = nowIp
                    break
                }
            }
        } finally {
            try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }

        if (stabilizeSec > 0.0 && !stopping.get()) {
            sleepSafe((stabilizeSec * 1000).toLong())
        }
        return if (foundIp != "-") foundIp else NetworkUtils.getCellularIpv4()
    }

    private fun bindShizukuIfReady() {
        try {
            if (!Shizuku.pingBinder()) {
                LogBus.add("Shizuku service tidak berjalan", LogBus.CAT_PING)
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                LogBus.add("Izin Shizuku belum diberikan", LogBus.CAT_PING)
                return
            }
            val args = Shizuku.UserServiceArgs(ComponentName(packageName, ShellUserService::class.java.name))
                .daemon(false)
                .processNameSuffix("shizuku_shell")
                .debuggable(false)
                .version(1)
            Shizuku.bindUserService(args, shizukuConn)
        } catch (e: Exception) {
            LogBus.add("Bind Shizuku error: ${e.message}", LogBus.CAT_PING)
        }
    }

    private fun stopMonitor() {
        if (!stopping.compareAndSet(false, true)) return
        isRunning = false
        hunting.set(false)
        statusText = "Berhenti"
        try { workerThread?.interrupt() } catch (_: Exception) {}
        workerThread = null
        if (shizukuBound) {
            try {
                val args = Shizuku.UserServiceArgs(ComponentName(packageName, ShellUserService::class.java.name))
                    .processNameSuffix("shizuku_shell")
                Shizuku.unbindUserService(args, shizukuConn, true)
            } catch (_: Exception) {}
            shizukuBound = false
            shellService = null
        }
        releaseWakeLock()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
        LogBus.add("PingIP dihentikan.", LogBus.CAT_PING)
    }

    override fun onDestroy() {
        stopMonitor()
        try { probePool.shutdownNow() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun sleepSafe(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    private fun acquireWakeLock() {
        if (!UdpConfig.load(this).wakeLock) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UDPLite::PingWakeLock").apply {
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
            val ch = NotificationChannel(CHANNEL_ID, "PingIP v4.7 Monitor", NotificationManager.IMPORTANCE_LOW)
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
            this, 10, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 11, Intent(this, PingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn)
            .setContentTitle("PingIP v4.7")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        if (!isRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "com.udplite.app.PING_START"
        const val ACTION_STOP = "com.udplite.app.PING_STOP"
        const val ACTION_TEST_AIRPLANE = "com.udplite.app.PING_TEST_AIRPLANE"
        const val ACTION_HUNT_IP = "com.udplite.app.PING_HUNT_IP"
        const val ACTION_STOP_HUNT = "com.udplite.app.PING_STOP_HUNT"
        const val EXTRA_PREFIXES = "prefixes"

        private const val CHANNEL_ID = "udp_lite_pingip"
        private const val NOTIF_ID = 1002

        @Volatile var isRunning: Boolean = false
        @Volatile var statusText: String = "Berhenti"
        @Volatile var currentIp: String = "-"
        @Volatile var failCount: Int = 0
        @Volatile var toggleCount: Int = 0
        @Volatile var lastPingMs: Long = -1L
        val hunting = AtomicBoolean(false)
    }
}
