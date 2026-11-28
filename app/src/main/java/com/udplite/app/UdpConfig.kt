package com.udplite.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class UdpConfig(
    val account: String = "",
    val obfs: String = "",
    val enableDns: Boolean = true,
    // Default Google DNS
    val dnsPrimary: String = "8.8.8.8",
    val dnsSecondary: String = "8.8.4.4",
    // UDP Tweak Settings (HTTP Custom style)
    val bufferSizeMb: Int = 2,
    val isMByte: Boolean = true,
    val txValue: Int = 40,
    val rxValue: Int = 40,
    // VPN & Utility (MTU 1500 = standar HTTP Custom)
    val mtu: Int = 1500,
    val keepVpnService: Boolean = true,
    val wakeLock: Boolean = true,
    val autoSyncPingIp: Boolean = true,
    val excludedApps: Set<String> = emptySet(),
    // ShareNet
    val shareHotspotRoot: Boolean = false,
    val shareWifiDirectRoot: Boolean = false,
    val shareProxyServer: Boolean = false,
    val shareProxyPort: Int = 7071,
    val shareProxyLog: Boolean = false,
    // Config Lock metadata (.udpl)
    val lockedAccount: Boolean = false,
    val lockedTweak: Boolean = false,
    val configNote: String = "",
    val configExpireDate: String = ""
) {
    data class ParsedAccount(
        val host: String,
        val server: String,
        val auth: String
    )

    fun parseAccount(): ParsedAccount? {
        val raw = account.trim()
        if (raw.isEmpty()) return null
        val atIdx = raw.indexOf('@')
        val serverPart = if (atIdx >= 0) raw.substring(0, atIdx).trim() else raw
        val authPart = if (atIdx >= 0) raw.substring(atIdx + 1).trim() else ""
        if (serverPart.isEmpty()) return null
        val normalizedServer = if (serverPart.contains(':')) serverPart else "$serverPart:1-65535"
        val hostOnly = normalizedServer.substringBefore(':').trim()
        return ParsedAccount(hostOnly, normalizedServer, authPart)
    }

    fun effectiveUpMbps(): Int {
        val raw = txValue.coerceIn(1, 2000)
        return if (isMByte) (raw * 8).coerceIn(1, 2000) else raw
    }

    fun effectiveDownMbps(): Int {
        val raw = rxValue.coerceIn(1, 2000)
        return if (isMByte) (raw * 8).coerceIn(1, 2000) else raw
    }

    fun tweakSummary(): String {
        if (lockedTweak) return "UDP Tweak: Terkunci (Locked)"
        val unit = if (isMByte) "MByte" else "Mbit"
        return "Buf: ${bufferSizeMb}MB | TX: $txValue $unit | RX: $rxValue $unit | MTU: $mtu"
    }

    fun isExpired(): Boolean {
        val exp = configExpireDate.trim()
        if (exp.isEmpty()) return false
        return try {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            sdf.isLenient = false
            val expDate = sdf.parse(exp) ?: return false
            val today = sdf.parse(sdf.format(java.util.Date())) ?: return false
            today.after(expDate)
        } catch (_: Exception) {
            false
        }
    }

    fun secretList(): List<String> {
        val parsed = parseAccount() ?: return emptyList()
        val list = mutableListOf<String>()
        if (parsed.host.isNotEmpty()) list.add(parsed.host)
        if (parsed.server.isNotEmpty()) list.add(parsed.server)
        if (parsed.auth.isNotEmpty()) {
            list.add(parsed.auth)
            parsed.auth.split(':').filter { it.length >= 3 }.forEach { list.add(it) }
        }
        if (obfs.trim().length >= 3) list.add(obfs.trim())
        return list.distinct()
    }

    fun toHysteriaJson(socksPort: Int = 10808): String {
        val parsed = parseAccount() ?: error("Format akun kosong atau tidak valid")
        val bufMb = bufferSizeMb.coerceIn(1, 64)
        val connBytes = bufMb * 1024 * 1024
        val totalBytes = (bufMb * 4).coerceIn(4, 128) * 1024 * 1024
        val cleanDns = dnsPrimary.trim().ifEmpty { "8.8.8.8" }
        val hasPortRange = parsed.server.substringAfter(':', "").contains('-')

        val root = JSONObject().apply {
            put("server", parsed.server)
            put("protocol", "udp")
            put("up_mbps", effectiveUpMbps())
            put("down_mbps", effectiveDownMbps())
            if (parsed.auth.isNotEmpty()) {
                put("auth_str", parsed.auth)
            }
            if (obfs.trim().isNotEmpty()) {
                put("obfs", obfs.trim())
            }
            put("insecure", true)
            put("fast_open", true)
            put("disable_mtu_discovery", true)
            put("quit_on_disconnect", false)
            if (hasPortRange) {
                put("hop_interval", 15)
            }
            put("recv_window_conn", connBytes)
            put("recv_window", totalBytes)
            if (enableDns) {
                put("resolver", "udp://$cleanDns:53")
            }
            put("retry", -1)
            put("retry_interval", 1)
            put("socks5", JSONObject().apply {
                put("listen", "127.0.0.1:$socksPort")
            })
        }
        return root.toString(2)
    }

    companion object {
        private const val PREF = "udplite_prefs_v1"

        fun load(ctx: Context): UdpConfig {
            val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val exSet = try {
                val arr = JSONArray(p.getString("excludedApps", "[]") ?: "[]")
                val out = mutableSetOf<String>()
                for (i in 0 until arr.length()) out.add(arr.getString(i))
                out
            } catch (_: Exception) {
                emptySet()
            }
            return UdpConfig(
                account = p.getString("account", "") ?: "",
                obfs = p.getString("obfs", "") ?: "",
                enableDns = p.getBoolean("enableDns", true),
                dnsPrimary = p.getString("dnsPrimary", "8.8.8.8") ?: "8.8.8.8",
                dnsSecondary = p.getString("dnsSecondary", "8.8.4.4") ?: "8.8.4.4",
                bufferSizeMb = p.getInt("bufferSizeMb", 2).coerceIn(1, 64),
                isMByte = p.getBoolean("isMByte", true),
                txValue = p.getInt("txValue", 40).coerceIn(1, 2000),
                rxValue = p.getInt("rxValue", 40).coerceIn(1, 2000),
                mtu = p.getInt("mtu", 1500).coerceIn(1200, 1500),
                keepVpnService = p.getBoolean("keepVpnService", true),
                wakeLock = p.getBoolean("wakeLock", true),
                autoSyncPingIp = p.getBoolean("autoSyncPingIp", true),
                excludedApps = exSet,
                shareHotspotRoot = p.getBoolean("shareHotspotRoot", false),
                shareWifiDirectRoot = p.getBoolean("shareWifiDirectRoot", false),
                shareProxyServer = p.getBoolean("shareProxyServer", false),
                shareProxyPort = p.getInt("shareProxyPort", 7071).coerceIn(1024, 65535),
                shareProxyLog = p.getBoolean("shareProxyLog", false),
                lockedAccount = p.getBoolean("lockedAccount", false),
                lockedTweak = p.getBoolean("lockedTweak", false),
                configNote = p.getString("configNote", "") ?: "",
                configExpireDate = p.getString("configExpireDate", "") ?: ""
            )
        }

        fun save(ctx: Context, cfg: UdpConfig) {
            val arr = JSONArray()
            cfg.excludedApps.forEach { arr.put(it) }
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("account", cfg.account)
                .putString("obfs", cfg.obfs)
                .putBoolean("enableDns", cfg.enableDns)
                .putString("dnsPrimary", cfg.dnsPrimary)
                .putString("dnsSecondary", cfg.dnsSecondary)
                .putInt("bufferSizeMb", cfg.bufferSizeMb.coerceIn(1, 64))
                .putBoolean("isMByte", cfg.isMByte)
                .putInt("txValue", cfg.txValue.coerceIn(1, 2000))
                .putInt("rxValue", cfg.rxValue.coerceIn(1, 2000))
                .putInt("mtu", cfg.mtu.coerceIn(1200, 1500))
                .putBoolean("keepVpnService", cfg.keepVpnService)
                .putBoolean("wakeLock", cfg.wakeLock)
                .putBoolean("autoSyncPingIp", cfg.autoSyncPingIp)
                .putString("excludedApps", arr.toString())
                .putBoolean("shareHotspotRoot", cfg.shareHotspotRoot)
                .putBoolean("shareWifiDirectRoot", cfg.shareWifiDirectRoot)
                .putBoolean("shareProxyServer", cfg.shareProxyServer)
                .putInt("shareProxyPort", cfg.shareProxyPort.coerceIn(1024, 65535))
                .putBoolean("shareProxyLog", cfg.shareProxyLog)
                .putBoolean("lockedAccount", cfg.lockedAccount)
                .putBoolean("lockedTweak", cfg.lockedTweak)
                .putString("configNote", cfg.configNote)
                .putString("configExpireDate", cfg.configExpireDate)
                .apply()
        }

        fun clearConfig(ctx: Context) {
            val old = load(ctx)
            save(
                ctx,
                old.copy(
                    account = "",
                    obfs = "",
                    dnsPrimary = "8.8.8.8",
                    dnsSecondary = "8.8.4.4",
                    bufferSizeMb = 2,
                    isMByte = true,
                    txValue = 40,
                    rxValue = 40,
                    mtu = 1500,
                    lockedAccount = false,
                    lockedTweak = false,
                    configNote = "",
                    configExpireDate = ""
                )
            )
        }
    }
}
