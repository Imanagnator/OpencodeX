package dev.ocodex.engine

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Loopback-only HTTP CONNECT and HTTP forwarding proxy bound to 127.0.0.1.
 *
 * Allows musl-linked Linux ARM64 binaries (OpenCode / Bun / Git) to resolve DNS via Android's
 * native netd stack without /etc/resolv.conf, root, or PRoot. TLS traffic is tunneled end-to-end
 * without decryption.
 *
 * **WIRING STATUS (v4.5.4 audit, report 3.13): INTENTIONALLY UNWIRED.** This class has unit-test
 * coverage only; no production call site starts it and every `RuntimeEnvironment.prepareEnvironment`
 * call passes `proxyPort = 0`. Since v4.5.3 the runtime resolves DNS directly from
 * `ConnectivityManager` (see `RuntimeEnvironment.dnsServers`), so the proxy is NOT part of the
 * boot path. It is retained as a tested diagnostic/escape-hatch utility for devices where direct
 * DNS resolution fails (e.g. broken private-DNS setups); do not assume it is running —
 * check `RuntimeEnvironment` logs before relying on it.
 */
object LocalNetworkProxy {
  private const val TAG = "OpencodeXProxy"
  private const val CONNECT_TIMEOUT_MS = 15_000
  private const val HEADER_TIMEOUT_MS = 20_000
  private const val MAX_HEADER_BYTES = 64 * 1024

  private val lock = Any()
  private val activeSockets: MutableSet<Socket> =
      Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

  @Volatile private var running = false
  @Volatile private var boundPort = 0
  private var serverSocket: ServerSocket? = null
  private var acceptThread: Thread? = null

  fun start(): Int =
      synchronized(lock) {
        val existing = serverSocket
        if (running && existing != null && !existing.isClosed) {
          return boundPort
        }
        closeQuietly(existing)
        val ss =
            ServerSocket().apply {
              reuseAddress = true
              bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 64)
            }
        serverSocket = ss
        boundPort = ss.localPort
        running = true
        acceptThread =
            Thread({ acceptLoop(ss) }, "opencodex-dns-proxy").apply {
              isDaemon = true
              start()
            }
        Log.i(TAG, "Loopback DNS proxy listening on 127.0.0.1:$boundPort")
        boundPort
      }

  fun port(): Int = boundPort

  fun isRunning(): Boolean = running

  fun stop() {
    val ss: ServerSocket?
    val t: Thread?
    synchronized(lock) {
      running = false
      ss = serverSocket
      serverSocket = null
      t = acceptThread
      acceptThread = null
      boundPort = 0
    }
    closeQuietly(ss)
    activeSockets.toList().forEach { s ->
      closeQuietly(s)
      activeSockets.remove(s)
    }
    if (t != null && t !== Thread.currentThread()) {
      try {
        t.join(1_000)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
    }
    Log.i(TAG, "Loopback DNS proxy stopped")
  }

  private fun acceptLoop(ss: ServerSocket) {
    while (running) {
      try {
        val client = ss.accept()
        activeSockets.add(client)
        Thread({ handleClient(client) }, "opencodex-proxy-conn").apply {
          isDaemon = true
          start()
        }
      } catch (_: IOException) {
        if (running) {
          Log.w(TAG, "Accept loop interrupted while running")
        }
      }
    }
  }

  private fun handleClient(client: Socket) {
    var upstream: Socket? = null
    try {
      client.soTimeout = HEADER_TIMEOUT_MS
      val clientIn = client.getInputStream()
      val clientOut = client.getOutputStream()
      val headerBytes = readHttpHeaderBlock(clientIn) ?: return
      val headerText = String(headerBytes, StandardCharsets.ISO_8859_1)
      val lines = headerText.split("\r\n")
      val requestLine = lines.firstOrNull()?.trim().orEmpty()
      val parts = requestLine.split(" ")
      if (parts.size < 3) {
        writeSimpleResponse(clientOut, "400 Bad Request")
        return
      }
      val method = parts[0].uppercase()
      val target = parts[1]
      val httpVersion = parts[2]

      if (method == "CONNECT") {
        val (host, port) = parseHostPort(target, 443)
        upstream = connectUpstream(host, port)
        client.soTimeout = 0
        upstream.soTimeout = 0
        clientOut.write(
            "$httpVersion 200 Connection Established\r\nProxy-Agent: OpencodeX\r\n\r\n"
                .toByteArray(StandardCharsets.ISO_8859_1)
        )
        clientOut.flush()
        pipeBidirectional(client, upstream)
      } else {
        val uri = URI(target)
        val host = uri.host ?: extractHostHeader(lines)
        if (host.isNullOrBlank()) {
          writeSimpleResponse(clientOut, "400 Bad Request")
          return
        }
        val port = if (uri.port > 0) uri.port else 80
        val pathAndQuery =
            buildString {
              append(if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath)
              if (!uri.rawQuery.isNullOrEmpty()) {
                append('?').append(uri.rawQuery)
              }
            }
        upstream = connectUpstream(host, port)
        client.soTimeout = 0
        upstream.soTimeout = 0
        val rebuilt = buildString {
          append("$method $pathAndQuery $httpVersion\r\n")
          for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            if (line.startsWith("Proxy-Connection:", ignoreCase = true)) continue
            append(line).append("\r\n")
          }
          append("Connection: close\r\n\r\n")
        }
        val upstreamOut = upstream.getOutputStream()
        upstreamOut.write(rebuilt.toByteArray(StandardCharsets.ISO_8859_1))
        upstreamOut.flush()
        pipeBidirectional(client, upstream)
      }
    } catch (_: Exception) {
      // Connection closed or upstream unreachable; ignore noisy teardown logs.
    } finally {
      closeQuietly(upstream)
      if (upstream != null) activeSockets.remove(upstream)
      closeQuietly(client)
      activeSockets.remove(client)
    }
  }

  private fun connectUpstream(host: String, port: Int): Socket {
    val socket = Socket()
    activeSockets.add(socket)
    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
    return socket
  }

  private fun pipeBidirectional(a: Socket, b: Socket) {
    val forward =
        Thread({ copyStream(a, b) }, "opencodex-proxy-up").apply {
          isDaemon = true
          start()
        }
    copyStream(b, a)
    try {
      forward.join(2_000)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
  }

  private fun copyStream(from: Socket, to: Socket) {
    try {
      val input = from.getInputStream()
      val output = to.getOutputStream()
      val buffer = ByteArray(16 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        output.write(buffer, 0, read)
        output.flush()
      }
      try {
        to.shutdownOutput()
      } catch (_: IOException) {
      }
    } catch (_: IOException) {
    }
  }

  private fun readHttpHeaderBlock(input: InputStream): ByteArray? {
    val out = ByteArrayOutputStream(512)
    var state = 0
    while (out.size() < MAX_HEADER_BYTES) {
      val b = input.read()
      if (b == -1) return null
      out.write(b)
      state =
          when {
            state == 0 && b == '\r'.code -> 1
            state == 1 && b == '\n'.code -> 2
            state == 2 && b == '\r'.code -> 3
            state == 3 && b == '\n'.code -> return out.toByteArray()
            b == '\r'.code -> 1
            else -> 0
          }
    }
    return null
  }

  private fun parseHostPort(authority: String, defaultPort: Int): Pair<String, Int> {
    if (authority.startsWith("[")) {
      val closeIdx = authority.indexOf(']')
      if (closeIdx > 0) {
        val host = authority.substring(1, closeIdx)
        val portPart = authority.substring(closeIdx + 1).removePrefix(":")
        return host to (portPart.toIntOrNull() ?: defaultPort)
      }
    }
    val idx = authority.lastIndexOf(':')
    return if (idx > 0) {
      val host = authority.substring(0, idx)
      val port = authority.substring(idx + 1).toIntOrNull() ?: defaultPort
      host to port
    } else {
      authority to defaultPort
    }
  }

  private fun extractHostHeader(lines: List<String>): String? {
    for (line in lines.drop(1)) {
      if (line.startsWith("Host:", ignoreCase = true)) {
        return line.substringAfter(':').trim().substringBefore(':')
      }
    }
    return null
  }

  private fun writeSimpleResponse(out: OutputStream, status: String) {
    try {
      out.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
      out.flush()
    } catch (_: IOException) {
    }
  }

  private fun closeQuietly(closeable: AutoCloseable?) {
    try {
      closeable?.close()
    } catch (_: Exception) {
    }
  }
}
