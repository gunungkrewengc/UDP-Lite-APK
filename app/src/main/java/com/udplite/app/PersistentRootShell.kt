package com.udplite.app

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object PersistentRootShell {
    private var proc: Process? = null
    private var writer: BufferedWriter? = null
    private var readerThread: Thread? = null
    private val lineQueue = LinkedBlockingQueue<String>()
    private val seq = AtomicInteger(0)

    @Synchronized
    private fun ensureOpen(): Boolean {
        val p = proc
        if (p != null && p.isAlive && writer != null) return true
        close()
        return try {
            val newProc = ProcessBuilder("su").redirectErrorStream(true).start()
            val newWriter = BufferedWriter(OutputStreamWriter(newProc.outputStream))
            lineQueue.clear()
            val t = Thread({
                try {
                    BufferedReader(InputStreamReader(newProc.inputStream)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            line?.let { lineQueue.offer(it) }
                        }
                    }
                } catch (_: Exception) {
                }
            }, "PingIP-RootReader")
            t.isDaemon = true
            t.start()
            proc = newProc
            writer = newWriter
            readerThread = t
            true
        } catch (e: Exception) {
            LogBus.add("Root shell gagal dibuka: ${e.message}", LogBus.CAT_PING)
            false
        }
    }

    @Synchronized
    fun exec(cmd: String, timeoutMs: Long = 5000L): Pair<Boolean, String> {
        if (!ensureOpen()) return false to "ERR:NO_ROOT"
        val id = seq.incrementAndGet()
        val marker = "__PINGIP_DONE_${id}__"
        return try {
            lineQueue.clear()
            val w = writer ?: return false to "ERR:CLOSED"
            w.write("$cmd\necho $marker\n")
            w.flush()

            val sb = StringBuilder()
            val deadline = System.currentTimeMillis() + timeoutMs
            var done = false
            while (System.currentTimeMillis() < deadline) {
                val remain = (deadline - System.currentTimeMillis()).coerceAtLeast(10L)
                val line = lineQueue.poll(remain, TimeUnit.MILLISECONDS) ?: break
                if (line.contains(marker)) {
                    done = true
                    break
                }
                sb.append(line).append('\n')
            }
            if (!done) {
                close()
                false to "ERR:TIMEOUT"
            } else {
                true to sb.toString().trim()
            }
        } catch (e: Exception) {
            close()
            false to "ERR:${e.message}"
        }
    }

    @Synchronized
    fun close() {
        try { writer?.close() } catch (_: Exception) {}
        try { proc?.destroy() } catch (_: Exception) {}
        writer = null
        proc = null
        readerThread = null
    }
}
