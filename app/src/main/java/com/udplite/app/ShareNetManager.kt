package com.udplite.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object ShareNetManager {
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val proxyRunning = AtomicBoolean(false)
    @Volatile private var rootTetherApplied = false
    @Volatile private var rootP2pApplied = false
    @Volatile var enablePssLog: Boolean = false

    fun applyFromConfig(cfg: UdpConfig, socksPort: Int) {
        enablePssLog = cfg.shareProxyLog
        if (cfg.shareProxyServer) {
            startProxyServer(cfg.shareProxyPort, socksPort)
        } else {
            stopProxyServer()
        }

        if (cfg.shareHotspotRoot) {
            applyRootTether(true)
        } else if (rootTetherApplied) {
            applyRootTether(false)
        }

        if (cfg.shareWifiDirectRoot) {
            applyRootP2p(true)
        } else if (rootP2pApplied) {
            applyRootP2p(false)
        }
    }

    fun stopAll() {
        stopProxyServer()
        if (rootTetherApplied) applyRootTether(false)
        if (rootP2pApplied) applyRootP2p(false)
    }

    private fun applyRootTether(enable: Boolean) {
        Thread {
            val ifaces = listOf("wlan+", "ap+", "swlan+", "rndis+", "bt-pan")
            val script = StringBuilder()
            if (enable) {
                script.append("echo 1 > /proc/sys/net/ipv4/ip_forward; ")
                script.append("ip rule del from all lookup main pref 99 2>/dev/null; ")
                script.append("iptables -t nat -C POSTROUTING -o tun0 -j MASQUERADE 2>/dev/null || iptables -t nat -A POSTROUTING -o tun0 -j MASQUERADE; ")
                for (i in ifaces) {
                    script.append("iptables -C FORWARD -i $i -o tun0 -j ACCEPT 2>/dev/null || iptables -I FORWARD 1 -i $i -o tun0 -j ACCEPT; ")
                    script.append("iptables -C FORWARD -i tun0 -o $i -m state --state RELATED,ESTABLISHED -j ACCEPT 2>/dev/null || iptables -I FORWARD 1 -i tun0 -o $i -m state --state RELATED,ESTABLISHED -j ACCEPT; ")
                }
                val (ok, out) = PersistentRootShell.exec(script.toString(), 5000)
                rootTetherApplied = ok
                LogBus.add(if (ok) "ShareNet Hotspot (Root) aktif -> tun0" else "ShareNet Hotspot gagal: $out", LogBus.CAT_PSS)
            } else {
                script.append("iptables -t nat -D POSTROUTING -o tun0 -j MASQUERADE 2>/dev/null; ")
                for (i in ifaces) {
                    script.append("iptables -D FORWARD -i $i -o tun0 -j ACCEPT 2>/dev/null; ")
                    script.append("iptables -D FORWARD -i tun0 -o $i -m state --state RELATED,ESTABLISHED -j ACCEPT 2>/dev/null; ")
                }
                PersistentRootShell.exec(script.toString(), 4000)
                rootTetherApplied = false
                LogBus.add("ShareNet Hotspot (Root) dimatikan", LogBus.CAT_PSS)
            }
        }.start()
    }

    private fun applyRootP2p(enable: Boolean) {
        Thread {
            val cmd = if (enable) {
                "echo 1 > /proc/sys/net/ipv4/ip_forward; " +
                    "iptables -t nat -C POSTROUTING -o tun0 -j MASQUERADE 2>/dev/null || iptables -t nat -A POSTROUTING -o tun0 -j MASQUERADE; " +
                    "iptables -C FORWARD -i p2p+ -o tun0 -j ACCEPT 2>/dev/null || iptables -I FORWARD 1 -i p2p+ -o tun0 -j ACCEPT; " +
                    "iptables -C FORWARD -i tun0 -o p2p+ -m state --state RELATED,ESTABLISHED -j ACCEPT 2>/dev/null || iptables -I FORWARD 1 -i tun0 -o p2p+ -m state --state RELATED,ESTABLISHED -j ACCEPT"
            } else {
                "iptables -D FORWARD -i p2p+ -o tun0 -j ACCEPT 2>/dev/null; " +
                    "iptables -D FORWARD -i tun0 -o p2p+ -m state --state RELATED,ESTABLISHED -j ACCEPT 2>/dev/null"
            }
            val (ok, out) = PersistentRootShell.exec(cmd, 4000)
            rootP2pApplied = enable && ok
            LogBus.add(
                if (enable) (if (ok) "ShareNet Wi-Fi Direct P2P (Root) aktif" else "P2P Root gagal: $out")
                else "ShareNet Wi-Fi Direct P2P dimatikan",
                LogBus.CAT_PSS
            )
        }.start()
    }

    @Synchronized
    fun startProxyServer(listenPort: Int, socksPort: Int) {
        if (proxyRunning.get()) return
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("0.0.0.0", listenPort))
            serverSocket = ss
            val pool = Executors.newCachedThreadPool()
            executor = pool
            proxyRunning.set(true)
            val lanIp = NetworkUtils.getLocalLanIpv4()
            LogBus.add("Proxy Socket Server (PSS) aktif di $lanIp:$listenPort", LogBus.CAT_PSS)

            pool.execute {
                while (proxyRunning.get()) {
                    try {
                        val client = ss.accept()
                        pool.execute { handleClient(client, socksPort) }
                    } catch (_: Exception) {
                        if (!proxyRunning.get()) break
                    }
                }
            }
        } catch (e: Exception) {
            LogBus.add("PSS gagal bind port $listenPort: ${e.message}", LogBus.CAT_PSS)
            stopProxyServer()
        }
    }

    @Synchronized
    fun stopProxyServer() {
        if (!proxyRunning.compareAndSet(true, false)) return
        try { serverSocket?.close() } catch (_: Exception) {}
        try { executor?.shutdownNow() } catch (_: Exception) {}
        serverSocket = null
        executor = null
        LogBus.add("Proxy Socket Server (PSS) dihentikan", LogBus.CAT_PSS)
    }

    private fun handleClient(client: Socket, socksPort: Int) {
        try {
            client.soTimeout = 30000
            val cin = BufferedInputStream(client.getInputStream())
            val cout = BufferedOutputStream(client.getOutputStream())
            cin.mark(4)
            val firstByte = cin.read()
            if (firstByte == -1) {
                client.close()
                return
            }
            cin.reset()

            // Direct SOCKS5 passthrough if client speaks SOCKS5
            if (firstByte == 0x05) {
                if (enablePssLog) {
                    LogBus.add("PSS SOCKS5 dari ${client.inetAddress.hostAddress}", LogBus.CAT_PSS)
                }
                val upstream = Socket()
                upstream.connect(InetSocketAddress("127.0.0.1", socksPort), 5000)
                pipeBidirectional(client, cin, cout, upstream)
                return
            }

            // HTTP Proxy (CONNECT or plain HTTP)
            val headerBytes = readHttpHeader(cin)
            if (headerBytes.isEmpty()) {
                client.close()
                return
            }
            val headerText = String(headerBytes, Charsets.ISO_8859_1)
            val firstLine = headerText.lineSequence().firstOrNull()?.trim() ?: ""
            val parts = firstLine.split(" ")
            if (parts.size < 2) {
                client.close()
                return
            }
            val method = parts[0].uppercase()
            val target = parts[1]

            var host = ""
            var port = 80
            if (method == "CONNECT") {
                val hp = target.split(":")
                host = hp[0]
                port = hp.getOrNull(1)?.toIntOrNull() ?: 443
            } else {
                val noProto = target.removePrefix("http://").removePrefix("https://")
                val hostPort = noProto.substringBefore("/")
                val hp = hostPort.split(":")
                host = hp[0]
                port = hp.getOrNull(1)?.toIntOrNull() ?: 80
                if (host.isEmpty()) {
                    for (line in headerText.lineSequence()) {
                        if (line.startsWith("Host:", ignoreCase = true)) {
                            val h = line.substringAfter(":").trim().split(":")
                            host = h[0]
                            port = h.getOrNull(1)?.toIntOrNull() ?: 80
                            break
                        }
                    }
                }
            }

            if (host.isEmpty()) {
                client.close()
                return
            }

            if (enablePssLog) {
                LogBus.add("PSS $method $host:$port (${client.inetAddress.hostAddress})", LogBus.CAT_PSS)
            }

            val upstream = openViaSocks5(socksPort, host, port)
            val uout = upstream.getOutputStream()
            if (method == "CONNECT") {
                cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                cout.flush()
            } else {
                uout.write(headerBytes)
                uout.flush()
            }
            pipeBidirectional(client, cin, cout, upstream)
        } catch (e: Exception) {
            if (enablePssLog) {
                LogBus.add("PSS error: ${e.message}", LogBus.CAT_PSS)
            }
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun readHttpHeader(input: InputStream): ByteArray {
        val buf = java.io.ByteArrayOutputStream()
        var state = 0
        while (buf.size() < 16384) {
            val b = input.read()
            if (b == -1) break
            buf.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else 0
                else -> 0
            }
            if (state == 4) break
        }
        return buf.toByteArray()
    }

    private fun openViaSocks5(socksPort: Int, host: String, port: Int): Socket {
        val s = Socket()
        s.connect(InetSocketAddress("127.0.0.1", socksPort), 6000)
        val out = s.getOutputStream()
        val inp = s.getInputStream()

        // Greeting: NO AUTH
        out.write(byteArrayOf(0x05, 0x01, 0x00))
        out.flush()
        val greet = ByteArray(2)
        readFully(inp, greet)
        if (greet[0].toInt() != 5 || greet[1].toInt() != 0) {
            s.close()
            error("SOCKS5 greeting gagal")
        }

        // CONNECT with DOMAINNAME
        val hostBytes = host.toByteArray(Charsets.UTF_8)
        val req = ByteArray(4 + 1 + hostBytes.size + 2)
        req[0] = 0x05
        req[1] = 0x01
        req[2] = 0x00
        req[3] = 0x03
        req[4] = hostBytes.size.toByte()
        System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
        req[5 + hostBytes.size] = ((port shr 8) and 0xFF).toByte()
        req[6 + hostBytes.size] = (port and 0xFF).toByte()
        out.write(req)
        out.flush()

        val respHead = ByteArray(4)
        readFully(inp, respHead)
        if (respHead[1].toInt() != 0) {
            s.close()
            error("SOCKS5 connect ditolak (${respHead[1]})")
        }
        when (respHead[3].toInt()) {
            1 -> readFully(inp, ByteArray(6))
            3 -> {
                val len = inp.read()
                if (len > 0) readFully(inp, ByteArray(len + 2))
            }
            4 -> readFully(inp, ByteArray(18))
        }
        return s
    }

    private fun readFully(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val r = inp.read(buf, off, buf.size - off)
            if (r == -1) error("EOF")
            off += r
        }
    }

    private fun pipeBidirectional(client: Socket, cin: InputStream, cout: OutputStream, upstream: Socket) {
        val uin = upstream.getInputStream()
        val uout = upstream.getOutputStream()
        val t = Thread {
            try {
                copyStream(cin, uout)
            } catch (_: Exception) {
            } finally {
                try { upstream.shutdownOutput() } catch (_: Exception) {}
            }
        }
        t.start()
        try {
            copyStream(uin, cout)
        } catch (_: Exception) {
        } finally {
            try { client.close() } catch (_: Exception) {}
            try { upstream.close() } catch (_: Exception) {}
        }
    }

    private fun copyStream(inp: InputStream, out: OutputStream) {
        val buf = ByteArray(8192)
        while (true) {
            val n = inp.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            out.flush()
        }
    }
}
