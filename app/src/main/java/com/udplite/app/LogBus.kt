package com.udplite.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object LogBus {
    const val CAT_ALL = "ALL"
    const val CAT_UDP = "UDP"
    const val CAT_PING = "PING"
    const val CAT_PSS = "PSS"

    data class Entry(val cat: String, val line: String)

    @Volatile
    var maxLines: Int = 200

    @Volatile
    var redactSecrets: Boolean = false

    @Volatile
    var secretTokens: List<String> = emptyList()

    private val ansiRegex = Regex("\u001B\\[[;\\d]*[ -/]*[@-~]")
    private val entries = CopyOnWriteArrayList<Entry>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun add(msg: String, cat: String = CAT_UDP) {
        var clean = ansiRegex.replace(msg, "").trim()
        if (clean.isEmpty()) return

        if (cat == CAT_UDP && clean.contains("Client configuration loaded") && clean.contains("[config:")) {
            clean = "Client configuration loaded"
        }

        if (redactSecrets) {
            for (token in secretTokens) {
                if (token.length >= 3 && clean.contains(token, ignoreCase = true)) {
                    clean = clean.replace(token, "[HIDDEN]", ignoreCase = true)
                }
            }
        }
        val tag = when (cat) {
            CAT_PING -> "PING"
            CAT_PSS -> "PSS"
            else -> "UDP"
        }
        entries.add(Entry(cat, "[${fmt.format(Date())}][$tag] $clean"))
        val limit = maxLines.coerceIn(50, 600)
        while (entries.size > limit) {
            entries.removeAt(0)
        }
    }

    fun clear() {
        entries.clear()
    }

    fun dump(filter: String = CAT_ALL): String {
        return entries.asSequence()
            .filter { filter == CAT_ALL || it.cat == filter }
            .joinToString("\n") { it.line }
    }
}
