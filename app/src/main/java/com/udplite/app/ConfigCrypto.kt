package com.udplite.app

import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object ConfigCrypto {
    private const val PREFIX_LOCK = "UDPL1_LOCK:"
    private const val PREFIX_OPEN = "UDPL1_OPEN:"
    private const val KEY_SEED = "UDPLite#PingIP4.7!Aes256GcmKey@2026"

    data class ExportOptions(
        val lockAccount: Boolean,
        val lockTweak: Boolean,
        val includePingIp: Boolean,
        val note: String,
        val expireDate: String
    )

    data class ImportResult(
        val udpConfig: UdpConfig,
        val pingConfig: PingConfig?,
        val isLocked: Boolean
    )

    private fun deriveKey(): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        return SecretKeySpec(digest, "AES")
    }

    fun exportConfig(udp: UdpConfig, ping: PingConfig, opt: ExportOptions): String {
        val root = JSONObject().apply {
            put("v", 1)
            put("lockAccount", opt.lockAccount)
            put("lockTweak", opt.lockTweak)
            put("note", opt.note.trim())
            put("expireDate", opt.expireDate.trim())
            put("account", udp.account)
            put("obfs", udp.obfs)
            put("enableDns", udp.enableDns)
            put("dnsPrimary", udp.dnsPrimary)
            put("dnsSecondary", udp.dnsSecondary)
            put("bufferSizeMb", udp.bufferSizeMb)
            put("isMByte", udp.isMByte)
            put("txValue", udp.txValue)
            put("rxValue", udp.rxValue)
            put("mtu", udp.mtu)
            if (opt.includePingIp) {
                put("pingIp", ping.toJson())
            }
        }
        val plainBytes = root.toString().toByteArray(Charsets.UTF_8)
        return if (opt.lockAccount || opt.lockTweak) {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(), GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(plainBytes)
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            PREFIX_LOCK + Base64.encodeToString(combined, Base64.NO_WRAP)
        } else {
            PREFIX_OPEN + root.toString(2)
        }
    }

    fun importConfig(rawText: String, currentUdp: UdpConfig, currentPing: PingConfig): ImportResult {
        val trimmed = rawText.trim()
        val jsonStr = when {
            trimmed.startsWith(PREFIX_LOCK) -> {
                val b64 = trimmed.removePrefix(PREFIX_LOCK).trim()
                val combined = Base64.decode(b64, Base64.DEFAULT)
                if (combined.size < 28) error("Format file .udpl terkunci tidak valid")
                val iv = combined.copyOfRange(0, 12)
                val cipherText = combined.copyOfRange(12, combined.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, deriveKey(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(cipherText), Charsets.UTF_8)
            }
            trimmed.startsWith(PREFIX_OPEN) -> {
                trimmed.removePrefix(PREFIX_OPEN).trim()
            }
            trimmed.startsWith("{") -> trimmed
            else -> error("Format file bukan config .udpl yang valid")
        }

        val root = JSONObject(jsonStr)
        val lockAcc = root.optBoolean("lockAccount", false)
        val lockTwk = root.optBoolean("lockTweak", false)
        val note = root.optString("note", "")
        val expire = root.optString("expireDate", "")

        val newUdp = currentUdp.copy(
            account = root.optString("account", ""),
            obfs = root.optString("obfs", ""),
            enableDns = root.optBoolean("enableDns", currentUdp.enableDns),
            dnsPrimary = root.optString("dnsPrimary", currentUdp.dnsPrimary),
            dnsSecondary = root.optString("dnsSecondary", currentUdp.dnsSecondary),
            bufferSizeMb = root.optInt("bufferSizeMb", currentUdp.bufferSizeMb).coerceIn(1, 64),
            isMByte = root.optBoolean("isMByte", currentUdp.isMByte),
            txValue = root.optInt("txValue", currentUdp.txValue).coerceIn(1, 2000),
            rxValue = root.optInt("rxValue", currentUdp.rxValue).coerceIn(1, 2000),
            mtu = root.optInt("mtu", currentUdp.mtu).coerceIn(1200, 1500),
            lockedAccount = lockAcc,
            lockedTweak = lockTwk,
            configNote = note,
            configExpireDate = expire
        )

        val importedPing = if (root.has("pingIp")) {
            PingConfig.fromJson(root.getJSONObject("pingIp"), currentPing)
        } else {
            null
        }

        return ImportResult(newUdp, importedPing, lockAcc || lockTwk)
    }
}
