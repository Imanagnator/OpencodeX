package com.example.opencode

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive

/**
 * Streams real-time Server-Sent Events from OpenCode v2.4.6 (`GET /api/event`)
 * with automatic exponential backoff reconnect while collected.
 */
class OpenCodeSseClient(
    private val baseUrlProvider: () -> String,
    private val authTokenProvider: () -> String? = { null },
    private val useBridgePrefixProvider: () -> Boolean = { false },
) {

  fun observeEvents(): Flow<OpenCodeSseEvent> =
      flow {
            var backoffMs = 1_000L
            while (currentCoroutineContext().isActive) {
              val eventPath = if (useBridgePrefixProvider()) "/api/opencode/x/event" else "/api/event"
              val urlStr = "${baseUrlProvider().trimEnd('/')}$eventPath"
              var conn: HttpURLConnection? = null
              try {
                conn =
                    (URL(urlStr).openConnection() as HttpURLConnection).apply {
                      requestMethod = "GET"
                      connectTimeout = 8_000
                      readTimeout = 0 // long-lived SSE stream
                      useCaches = false
                      setRequestProperty("Accept", "text/event-stream")
                      setRequestProperty("Cache-Control", "no-cache")
                      val token = authTokenProvider()?.trim().orEmpty()
                      if (token.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $token")
                      }
                    }
                val code = conn.responseCode
                if (code in 200..299) {
                  backoffMs = 1_000L
                  BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    val dataBuf = StringBuilder()
                    var line: String? = null
                    while (currentCoroutineContext().isActive &&
                        reader.readLine().also { line = it } != null) {
                      val current = line ?: break
                      when {
                        current.startsWith("data:") -> {
                          val chunk = current.removePrefix("data:").trimStart()
                          if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                          dataBuf.append(chunk)
                        }
                        current.isEmpty() -> {
                          if (dataBuf.isNotEmpty()) {
                            val payload = dataBuf.toString()
                            dataBuf.setLength(0)
                            OpenCodeJsonParser.parseSseEvent(payload)?.let { emit(it) }
                          }
                        }
                      }
                    }
                  }
                }
              } catch (ce: CancellationException) {
                throw ce
              } catch (_: Exception) {
                // Server restarting or briefly unavailable; retry with backoff
              } finally {
                conn?.disconnect()
              }
              if (currentCoroutineContext().isActive) {
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(8_000L)
              }
            }
          }
          .flowOn(Dispatchers.IO)
}
