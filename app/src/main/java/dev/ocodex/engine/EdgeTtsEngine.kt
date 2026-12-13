package dev.ocodex.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray

data class EdgeVoiceInfo(
    val shortName: String,
    val friendlyName: String,
    val locale: String,
    val gender: String,
) {
  val displayName: String
    get() =
        friendlyName
            .removePrefix("Microsoft ")
            .replace(" Online (Natural)", "")
            .trim()
            .ifBlank { shortName }

  val languageLabel: String
    get() =
        runCatching {
          val loc = Locale.forLanguageTag(locale)
          val lang = loc.getDisplayLanguage(Locale.ENGLISH)
          val country = loc.getDisplayCountry(Locale.ENGLISH)
          if (country.isNotBlank()) "$lang ($country)" else lang.ifBlank { locale }
        }.getOrDefault(locale)
}

data class TtsPlaybackState(
    val speakingMessageId: String? = null,
    val loadingMessageId: String? = null,
    val usingOfflineFallback: Boolean = false,
    val lastEngineLabel: String = "",
    val lastError: String? = null,
)

/**
 * Unified Neural TTS engine supporting:
 * 1. Native Offline Natural Neural Voices (downloadable Sherpa-ONNX + Piper VITS
 *    int8 models synthesized 100% locally on-device with zero network usage),
 * 2. Microsoft Edge Read Aloud Online Neural Voices (300+ free voices via
 *    Direct TLS RFC-6455 first + OkHttp HTTP/1.1 fallback, IPv4-first DNS,
 *    automatic clock-skew recovery, and chunk-by-chunk streaming playback), and
 * 3. Honest fallback to Android system TextToSpeech only when neural engines
 *    are unavailable.
 */
class EdgeTtsEngine(
    context: Context,
    val offlineManager: OfflineNeuralTtsManager = OfflineNeuralTtsManager(context),
    private val onNotice: (message: String, isError: Boolean) -> Unit = { _, _ -> },
) {
  private val appContext = context.applicationContext
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val ipv4FirstDns =
      object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
          val resolved = Dns.SYSTEM.lookup(hostname)
          val v4 = resolved.filterIsInstance<Inet4Address>()
          val rest = resolved.filterNot { it is Inet4Address }
          return if (v4.isNotEmpty()) v4 + rest else resolved
        }
      }

  private val httpClient: OkHttpClient =
      OkHttpClient.Builder()
          .dns(ipv4FirstDns)
          .connectTimeout(8, TimeUnit.SECONDS)
          .readTimeout(15, TimeUnit.SECONDS)
          .writeTimeout(10, TimeUnit.SECONDS)
          .build()

  // Dedicated HTTP/1.1 client for Edge TTS WebSocket without unsolicited ping frames.
  private val wsClient: OkHttpClient =
      httpClient.newBuilder()
          .protocols(listOf(Protocol.HTTP_1_1))
          .build()

  private val _state = MutableStateFlow(TtsPlaybackState())
  val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

  private val _voices = MutableStateFlow<List<EdgeVoiceInfo>>(CURATED_FALLBACK_VOICES)
  val voices: StateFlow<List<EdgeVoiceInfo>> = _voices.asStateFlow()

  private val _voicesLoading = MutableStateFlow(false)
  val voicesLoading: StateFlow<Boolean> = _voicesLoading.asStateFlow()

  @Volatile private var clockSkewSeconds: Double = 0.0
  @Volatile private var activeRawSocket: SSLSocket? = null
  private val playbackSeq = AtomicLong(0L)
  private var activeJob: Job? = null
  private var mediaPlayer: MediaPlayer? = null
  private var activeWebSocket: WebSocket? = null
  private var systemTts: TextToSpeech? = null
  private var systemTtsReady: Boolean = false

  init {
    loadCachedVoicesFromDisk()
  }

  fun toggleSpeak(
      messageId: String,
      rawText: String,
      voiceShortName: String = DEFAULT_VOICE,
      ratePercent: Int = 0,
  ) {
    val cur = _state.value
    if (cur.speakingMessageId == messageId || cur.loadingMessageId == messageId) {
      stop()
      return
    }
    speak(
        messageId = messageId,
        rawText = rawText,
        voiceShortName = voiceShortName,
        ratePercent = ratePercent,
    )
  }

  fun speak(
      messageId: String,
      rawText: String,
      voiceShortName: String = DEFAULT_VOICE,
      ratePercent: Int = 0,
  ) {
    val clean = cleanTextForSpeech(rawText)
    if (clean.isBlank()) {
      onNotice("Nothing readable in this message", true)
      return
    }
    stop(clearDiagnostics = true)
    val seq = playbackSeq.incrementAndGet()
    val voice = voiceShortName.trim().ifBlank { DEFAULT_VOICE }
    val clampedRate = ratePercent.coerceIn(-40, 60)

    val isOfflineSelected = OfflineNeuralTtsManager.isOfflineVoiceKey(voice)
    val offlineVoiceInfo = if (isOfflineSelected) offlineManager.findVoice(voice) else null
    val initialLabel =
        if (isOfflineSelected) {
          "Synthesizing Offline Neural (${offlineVoiceInfo?.displayName ?: "Piper"})…"
        } else {
          "Connecting to Microsoft Neural TTS…"
        }

    _state.value =
        TtsPlaybackState(
            speakingMessageId = null,
            loadingMessageId = messageId,
            usingOfflineFallback = false,
            lastEngineLabel = initialLabel,
            lastError = null,
        )
    activeJob =
        scope.launch {
          val chunks = splitIntoSpeechChunks(clean, MAX_CHUNK_CHARS)
          if (isOfflineSelected) {
            runOfflineNeuralPlayback(
                seq = seq,
                messageId = messageId,
                fullText = clean,
                chunks = chunks,
                voiceKey = voice,
                ratePercent = clampedRate,
                isFallbackFromOnline = false,
                onlineFailureReason = null,
            )
          } else {
            runOnlineNeuralPlayback(
                seq = seq,
                messageId = messageId,
                fullText = clean,
                chunks = chunks,
                voiceShortName = voice,
                ratePercent = clampedRate,
            )
          }
        }
  }

  private suspend fun runOfflineNeuralPlayback(
      seq: Long,
      messageId: String,
      fullText: String,
      chunks: List<String>,
      voiceKey: String,
      ratePercent: Int,
      isFallbackFromOnline: Boolean,
      onlineFailureReason: String?,
  ) {
    val voiceInfo = offlineManager.findVoice(voiceKey)
    val label =
        if (isFallbackFromOnline) {
          "Offline Neural Fallback (${voiceInfo?.displayName ?: "Piper"})"
        } else {
          "Offline Neural (${voiceInfo?.displayName ?: "Piper"})"
        }
    try {
      var nextPrefetch: Deferred<File>? = null
      for (i in chunks.indices) {
        if (seq != playbackSeq.get()) return
        val wavFile =
            if (nextPrefetch != null) {
              val ready = nextPrefetch.await()
              nextPrefetch = null
              ready
            } else {
              offlineManager.synthesizeToWav(chunks[i], voiceKey, ratePercent)
            }
        if (seq != playbackSeq.get()) {
          withContext(Dispatchers.IO) { runCatching { wavFile.delete() } }
          return
        }
        if (i + 1 < chunks.size) {
          val nextChunk = chunks[i + 1]
          nextPrefetch = scope.async(Dispatchers.IO) {
            offlineManager.synthesizeToWav(nextChunk, voiceKey, ratePercent)
          }
        }
        try {
          playAudioFileBlocking(
              seq = seq,
              messageId = messageId,
              audioFile = wavFile,
              engineLabel = label,
              usingOfflineFallback = isFallbackFromOnline,
              lastError = onlineFailureReason,
          )
        } finally {
          withContext(Dispatchers.IO) { runCatching { wavFile.delete() } }
        }
      }
      if (seq == playbackSeq.get()) {
        _state.update {
          if (it.speakingMessageId == messageId || it.loadingMessageId == messageId) {
            it.copy(speakingMessageId = null, loadingMessageId = null)
          } else it
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (err: Throwable) {
      if (seq != playbackSeq.get()) return
      Log.w(TAG, "Offline neural voice failed (${err.message}); falling back to Android device TTS", err)
      val reason = err.message?.take(180)?.ifBlank { err.javaClass.simpleName } ?: "offline neural error"
      fallbackToSystemTts(
          seq = seq,
          messageId = messageId,
          text = fullText,
          voiceShortName = voiceInfo?.locale ?: DEFAULT_VOICE,
          ratePercent = ratePercent,
          reason = reason,
      )
    }
  }

  private suspend fun runOnlineNeuralPlayback(
      seq: Long,
      messageId: String,
      fullText: String,
      chunks: List<String>,
      voiceShortName: String,
      ratePercent: Int,
  ) {
    try {
      var nextPrefetch: Deferred<Pair<ByteArray, String>>? = null
      for (i in chunks.indices) {
        if (seq != playbackSeq.get()) return
        val (mp3Bytes, engineLabel) =
            if (nextPrefetch != null) {
              val ready = nextPrefetch.await()
              nextPrefetch = null
              ready
            } else {
              withContext(Dispatchers.IO) {
                synthesizeChunkWithFallbackTransport(chunks[i], voiceShortName, ratePercent)
              }
            }
        if (seq != playbackSeq.get()) return
        if (mp3Bytes.isEmpty()) {
          throw IOException("Empty neural audio stream")
        }
        val tmpFile =
            withContext(Dispatchers.IO) {
              appContext.cacheDir
                  .listFiles { f -> f.name.startsWith("opencodex_tts_") && f.name.endsWith(".mp3") }
                  ?.filter { System.currentTimeMillis() - it.lastModified() > 60_000L }
                  ?.forEach { old -> runCatching { old.delete() } }
              val file = File(appContext.cacheDir, "opencodex_tts_${System.currentTimeMillis()}_$i.mp3")
              file.writeBytes(mp3Bytes)
              file
            }
        if (i + 1 < chunks.size) {
          val nextChunk = chunks[i + 1]
          nextPrefetch = scope.async(Dispatchers.IO) {
            synthesizeChunkWithFallbackTransport(nextChunk, voiceShortName, ratePercent)
          }
        }
        try {
          playAudioFileBlocking(
              seq = seq,
              messageId = messageId,
              audioFile = tmpFile,
              engineLabel = engineLabel,
              usingOfflineFallback = false,
              lastError = null,
          )
        } finally {
          withContext(Dispatchers.IO) { runCatching { tmpFile.delete() } }
        }
      }
      if (seq == playbackSeq.get()) {
        _state.update {
          if (it.speakingMessageId == messageId || it.loadingMessageId == messageId) {
            it.copy(speakingMessageId = null, loadingMessageId = null)
          } else it
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (err: Throwable) {
      if (seq != playbackSeq.get()) return
      Log.w(TAG, "Microsoft Edge Neural TTS failed", err)
      val reason = err.message?.take(180)?.ifBlank { err.javaClass.simpleName } ?: "network error"

      // Prefer any downloaded Native Offline Natural Neural voice before Android robotic TTS!
      val downloadedOfflineKey = offlineManager.firstInstalledVoiceKey()
      if (downloadedOfflineKey != null) {
        val vName = offlineManager.findVoice(downloadedOfflineKey)?.displayName ?: "Offline Neural"
        onNotice("Online TTS unavailable ($reason) — using downloaded $vName neural voice", false)
        runOfflineNeuralPlayback(
            seq = seq,
            messageId = messageId,
            fullText = fullText,
            chunks = chunks,
            voiceKey = downloadedOfflineKey,
            ratePercent = ratePercent,
            isFallbackFromOnline = true,
            onlineFailureReason = reason,
        )
      } else {
        fallbackToSystemTts(
            seq = seq,
            messageId = messageId,
            text = fullText,
            voiceShortName = voiceShortName,
            ratePercent = ratePercent,
            reason = reason,
        )
      }
    }
  }

  fun stop(clearDiagnostics: Boolean = false) {
    playbackSeq.incrementAndGet()
    activeJob?.cancel()
    activeJob = null
    runCatching { activeWebSocket?.cancel() }
    activeWebSocket = null
    runCatching { activeRawSocket?.close() }
    activeRawSocket = null
    offlineManager.stopActiveSynthesis()
    releaseMediaPlayer()
    runCatching { systemTts?.stop() }
    _state.update { prev ->
      if (clearDiagnostics) {
        TtsPlaybackState()
      } else {
        prev.copy(speakingMessageId = null, loadingMessageId = null)
      }
    }
  }

  fun release() {
    stop(clearDiagnostics = true)
    runCatching { systemTts?.shutdown() }
    systemTts = null
    systemTtsReady = false
    scope.cancel()
  }

  suspend fun fetchVoices(forceRefresh: Boolean = false): List<EdgeVoiceInfo> {
    if (!forceRefresh && _voices.value.size > 50) {
      return _voices.value
    }
    _voicesLoading.value = true
    return try {
      val fetched =
          withContext(Dispatchers.IO) {
            fetchVoicesFromMicrosoft()
          }
      if (fetched.isNotEmpty()) {
        _voices.value = fetched
        saveVoicesToDisk(fetched)
        fetched
      } else {
        _voices.value
      }
    } catch (e: Exception) {
      Log.w(TAG, "Could not fetch Microsoft Neural voices list: ${e.message}")
      _voices.value
    } finally {
      _voicesLoading.value = false
    }
  }

  private fun fetchVoicesFromMicrosoft(): List<EdgeVoiceInfo> {
    var attempt = 0
    while (attempt < 2) {
      attempt++
      val nowSec = currentAdjustedEpochSeconds()
      val gec = generateSecMsGec(nowSec)
      val url =
          "$VOICES_LIST_URL&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
      val req =
          Request.Builder()
              .url(url)
              .header("User-Agent", EDGE_USER_AGENT)
              .header("Accept", "*/*")
              .header("Accept-Language", "en-US,en;q=0.9")
              .header("Sec-CH-UA", SEC_CH_UA)
              .header("Sec-CH-UA-Mobile", "?0")
              .header("Sec-Fetch-Site", "none")
              .header("Sec-Fetch-Mode", "cors")
              .header("Sec-Fetch-Dest", "empty")
              .header("Cookie", "muid=${generateMuid()};")
              .build()
      httpClient.newCall(req).execute().use { resp ->
        if (resp.code == 403 && attempt == 1) {
          val dateHdr = resp.header("Date")
          if ((!dateHdr.isNullOrBlank() && adjustClockSkewFromDateHeader(dateHdr)) || syncClockSkewViaHead()) {
            continue
          }
        }
        if (!resp.isSuccessful) {
          throw IOException("Voice list HTTP ${resp.code}")
        }
        val body = resp.body?.string().orEmpty()
        return parseVoicesJson(body)
      }
    }
    return emptyList()
  }

  /**
   * Tries clean Direct TLS RFC-6455 WebSocket FIRST (zero `permessage-deflate`,
   * IPv4-first socket, fast 8s connect / 12s read timeout — verified sub-second
   * against Microsoft Edge Read Aloud), then automatically falls back to OkHttp
   * HTTP/1.1 WebSocket (10s timeout) if Direct TLS is blocked by a proxy.
   */
  private suspend fun synthesizeChunkWithFallbackTransport(
      chunk: String,
      voiceShortName: String,
      ratePercent: Int,
  ): Pair<ByteArray, String> {
    var firstError: Throwable? = null
    try {
      val audio = synthesizeViaRawTlsWithRetry(chunk, voiceShortName, ratePercent)
      if (audio.isNotEmpty()) return audio to "Microsoft Edge Neural"
      firstError = IOException("Direct TLS returned empty audio")
    } catch (e: Throwable) {
      firstError = e
      Log.w(TAG, "Direct TLS Edge TTS failed (${e.message}); trying OkHttp HTTP/1.1 WebSocket")
    }

    return try {
      val audio = synthesizeViaOkHttpWithRetry(chunk, voiceShortName, ratePercent)
      if (audio.isEmpty()) {
        throw IOException("OkHttp returned empty audio")
      }
      audio to "Microsoft Edge Neural (HTTP/1.1)"
    } catch (e2: Throwable) {
      val msg1 = firstError?.message ?: firstError?.javaClass?.simpleName ?: "unknown"
      val msg2 = e2.message ?: e2.javaClass.simpleName
      throw IOException("DirectTLS: $msg1 | OkHttp: $msg2", e2)
    }
  }

  private suspend fun synthesizeViaOkHttpWithRetry(
      chunk: String,
      voiceShortName: String,
      ratePercent: Int,
  ): ByteArray {
    return try {
      synthesizeViaOkHttp(chunk, voiceShortName, ratePercent)
    } catch (e: EdgeClockSkewException) {
      val synced =
          (!e.dateHeader.isNullOrBlank() && adjustClockSkewFromDateHeader(e.dateHeader)) ||
              syncClockSkewViaHead()
      if (synced) {
        synthesizeViaOkHttp(chunk, voiceShortName, ratePercent)
      } else {
        throw e
      }
    }
  }

  private suspend fun synthesizeViaOkHttp(
      chunk: String,
      voiceShortName: String,
      ratePercent: Int,
  ): ByteArray {
    val connectionId = UUID.randomUUID().toString().replace("-", "")
    val requestId = UUID.randomUUID().toString().replace("-", "")
    val nowSec = currentAdjustedEpochSeconds()
    val gec = generateSecMsGec(nowSec)
    val wssUrl =
        "$WSS_BASE_URL?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=$gec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"

    val req =
        Request.Builder()
            .url(wssUrl)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", EDGE_ORIGIN)
            .header("User-Agent", EDGE_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=${generateMuid()};")
            .build()

    val deferred = CompletableDeferred<ByteArray>()
    val audioBuffer = ByteArrayOutputStream()
    val finished = AtomicBoolean(false)

    val ws =
        wsClient.newWebSocket(
            req,
            object : WebSocketListener() {
              override fun onOpen(webSocket: WebSocket, response: Response) {
                val ts = jsDateTimestamp(currentAdjustedEpochSeconds())
                val configFrame = buildSpeechConfigFrame(ts)
                val ssmlFrame = buildSsmlFrame(requestId, ts, voiceShortName, ratePercent, chunk)
                webSocket.send(configFrame)
                webSocket.send(ssmlFrame)
              }

              override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end")) {
                  if (finished.compareAndSet(false, true)) {
                    deferred.complete(audioBuffer.toByteArray())
                    webSocket.close(1000, "done")
                  }
                }
              }

              override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val raw = bytes.toByteArray()
                val audioSlice = extractAudioPayload(raw)
                if (audioSlice != null && audioSlice.isNotEmpty()) {
                  audioBuffer.write(audioSlice)
                }
              }

              override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (finished.compareAndSet(false, true)) {
                  if (response?.code == 403) {
                    deferred.completeExceptionally(
                        EdgeClockSkewException(
                            "HTTP 403",
                            response.header("Date"),
                        ),
                    )
                  } else {
                    val code = response?.code?.let { "HTTP $it " }.orEmpty()
                    deferred.completeExceptionally(
                        IOException("${code}${t.javaClass.simpleName}: ${t.message ?: "failed"}", t),
                    )
                  }
                }
              }

              override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (finished.compareAndSet(false, true)) {
                  val out = audioBuffer.toByteArray()
                  if (out.isNotEmpty()) {
                    deferred.complete(out)
                  } else {
                    deferred.completeExceptionally(
                        IOException("Closed without audio ($code: $reason)"),
                    )
                  }
                }
              }
            },
        )
    activeWebSocket = ws

    return try {
      withTimeout(10_000L) { deferred.await() }
    } finally {
      if (activeWebSocket === ws) activeWebSocket = null
      runCatching { ws.close(1000, "finished") }
    }
  }

  private fun synthesizeViaRawTlsWithRetry(
      chunk: String,
      voiceShortName: String,
      ratePercent: Int,
  ): ByteArray {
    return try {
      synthesizeViaRawTlsSocket(chunk, voiceShortName, ratePercent)
    } catch (e: EdgeClockSkewException) {
      val synced =
          (!e.dateHeader.isNullOrBlank() && adjustClockSkewFromDateHeader(e.dateHeader)) ||
              syncClockSkewViaHead()
      if (synced) {
        synthesizeViaRawTlsSocket(chunk, voiceShortName, ratePercent)
      } else {
        throw e
      }
    }
  }

  /**
   * Direct RFC-6455 WebSocket over TLS without `permessage-deflate` or HTTP/2
   * ALPN negotiation. Resolves carrier/CDN proxy rejections on real Android
   * networks where OkHttp's default WebSocket extensions fail.
   */
  private fun synthesizeViaRawTlsSocket(
      chunk: String,
      voiceShortName: String,
      ratePercent: Int,
  ): ByteArray {
    val connectionId = UUID.randomUUID().toString().replace("-", "")
    val requestId = UUID.randomUUID().toString().replace("-", "")
    val nowSec = currentAdjustedEpochSeconds()
    val gec = generateSecMsGec(nowSec)
    val path =
        "$WSS_PATH?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=$gec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"

    val addresses = ipv4FirstDns.lookup(EDGE_HOST)
    val targetAddr = addresses.firstOrNull() ?: InetAddress.getByName(EDGE_HOST)
    val tcpSocket = Socket()
    tcpSocket.soTimeout = 12_000
    tcpSocket.connect(InetSocketAddress(targetAddr, 443), 8_000)
    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
    val socket = factory.createSocket(tcpSocket, EDGE_HOST, 443, true) as SSLSocket
    activeRawSocket = socket
    try {
      socket.soTimeout = 12_000
      socket.startHandshake()
      if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(EDGE_HOST, socket.session)) {
        throw SSLPeerUnverifiedException("TLS hostname mismatch for $EDGE_HOST")
      }

      val rand = SecureRandom()
      val keyBytes = ByteArray(16).also { rand.nextBytes(it) }
      val wsKey = keyBytes.toByteString().base64()

      val handshake =
          "GET $path HTTP/1.1\r\n" +
              "Host: $EDGE_HOST\r\n" +
              "Upgrade: websocket\r\n" +
              "Connection: Upgrade\r\n" +
              "Sec-WebSocket-Key: $wsKey\r\n" +
              "Sec-WebSocket-Version: 13\r\n" +
              "Pragma: no-cache\r\n" +
              "Cache-Control: no-cache\r\n" +
              "Origin: $EDGE_ORIGIN\r\n" +
              "User-Agent: $EDGE_USER_AGENT\r\n" +
              "Accept-Language: en-US,en;q=0.9\r\n" +
              "Cookie: muid=${generateMuid()};\r\n\r\n"

      val out = socket.outputStream
      val input = socket.inputStream
      out.write(handshake.toByteArray(StandardCharsets.US_ASCII))
      out.flush()

      val headerBlock = readHttpHeaderBlock(input)
      val lines = headerBlock.split("\r\n")
      val statusLine = lines.firstOrNull().orEmpty()
      if (!statusLine.contains(" 101")) {
        val dateHdr =
            lines.firstOrNull { it.startsWith("Date:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
        if (statusLine.contains(" 403")) {
          throw EdgeClockSkewException("HTTP 403", dateHdr)
        }
        throw IOException("Handshake failed: ${statusLine.ifBlank { "empty response" }}")
      }

      val ts = jsDateTimestamp(currentAdjustedEpochSeconds())
      writeWsClientFrame(out, 0x1, buildSpeechConfigFrame(ts).toByteArray(StandardCharsets.UTF_8), rand)
      writeWsClientFrame(
          out,
          0x1,
          buildSsmlFrame(requestId, ts, voiceShortName, ratePercent, chunk).toByteArray(StandardCharsets.UTF_8),
          rand,
      )
      out.flush()

      val dataIn = DataInputStream(input)
      val audioBuffer = ByteArrayOutputStream()
      var fragOpcode = -1
      val fragBuf = ByteArrayOutputStream()

      while (true) {
        val b0 = try {
          dataIn.readUnsignedByte()
        } catch (_: EOFException) {
          break
        }
        val b1 = dataIn.readUnsignedByte()
        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var payloadLen = (b1 and 0x7F).toLong()
        if (payloadLen == 126L) {
          payloadLen = dataIn.readUnsignedShort().toLong()
        } else if (payloadLen == 127L) {
          payloadLen = dataIn.readLong()
        }
        if (payloadLen < 0 || payloadLen > 8L * 1024L * 1024L) {
          throw IOException("Invalid WebSocket frame length: $payloadLen")
        }
        val maskKey = if (masked) ByteArray(4).also { dataIn.readFully(it) } else null
        val payload = ByteArray(payloadLen.toInt())
        if (payload.isNotEmpty()) {
          dataIn.readFully(payload)
          if (maskKey != null) {
            for (i in payload.indices) {
              payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
            }
          }
        }

        when (opcode) {
          0x8 -> break // Close frame
          0x9 -> { // Ping -> Pong
            writeWsClientFrame(out, 0xA, payload, rand)
            out.flush()
          }
          0xA -> Unit // Pong
          0x1, 0x2 -> {
            if (fin) {
              if (opcode == 0x1) {
                val txt = String(payload, StandardCharsets.UTF_8)
                if (txt.contains("Path:turn.end")) {
                  runCatching { writeWsClientFrame(out, 0x8, byteArrayOf(0x03, 0xE8.toByte()), rand); out.flush() }
                  break
                }
              } else {
                extractAudioPayload(payload)?.let { if (it.isNotEmpty()) audioBuffer.write(it) }
              }
            } else {
              fragOpcode = opcode
              fragBuf.reset()
              fragBuf.write(payload)
            }
          }
          0x0 -> {
            if (fragOpcode != -1) {
              fragBuf.write(payload)
              if (fin) {
                val full = fragBuf.toByteArray()
                val op = fragOpcode
                fragOpcode = -1
                fragBuf.reset()
                if (op == 0x1) {
                  if (String(full, StandardCharsets.UTF_8).contains("Path:turn.end")) {
                    break
                  }
                } else if (op == 0x2) {
                  extractAudioPayload(full)?.let { if (it.isNotEmpty()) audioBuffer.write(it) }
                }
              }
            }
          }
        }
      }
      return audioBuffer.toByteArray()
    } finally {
      if (activeRawSocket === socket) activeRawSocket = null
      runCatching { socket.close() }
    }
  }

  private fun readHttpHeaderBlock(input: InputStream): String {
    val buf = ByteArrayOutputStream(512)
    var state = 0
    var count = 0
    while (count < 16_384) {
      val b = input.read()
      if (b < 0) break
      buf.write(b)
      count++
      state =
          when {
            state == 0 && b == '\r'.code -> 1
            state == 1 && b == '\n'.code -> 2
            state == 2 && b == '\r'.code -> 3
            state == 3 && b == '\n'.code -> return buf.toString(StandardCharsets.ISO_8859_1.name())
            b == '\r'.code -> 1
            else -> 0
          }
    }
    return buf.toString(StandardCharsets.ISO_8859_1.name())
  }

  private fun writeWsClientFrame(
      out: OutputStream,
      opcode: Int,
      payload: ByteArray,
      rand: SecureRandom,
  ) {
    val len = payload.size
    val mask = ByteArray(4).also { rand.nextBytes(it) }
    val frame = ByteArrayOutputStream(len + 14)
    frame.write(0x80 or (opcode and 0x0F))
    when {
      len <= 125 -> frame.write(0x80 or len)
      len <= 65_535 -> {
        frame.write(0x80 or 126)
        frame.write((len ushr 8) and 0xFF)
        frame.write(len and 0xFF)
      }
      else -> {
        frame.write(0x80 or 127)
        val l = len.toLong()
        for (shift in 56 downTo 0 step 8) {
          frame.write(((l ushr shift) and 0xFFL).toInt())
        }
      }
    }
    frame.write(mask)
    val masked = ByteArray(len)
    for (i in 0 until len) {
      masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
    }
    frame.write(masked)
    out.write(frame.toByteArray())
  }

  /**
   * Prepares an audio file (.mp3 or .wav) safely on Dispatchers.IO via
   * synchronous `MediaPlayer.prepare()` (never closing a FileDescriptor before
   * async prepare finishes, which can silently stall on MIUI/ColorOS/Samsung
   * ROMs), then plays it to completion on the main thread.
   */
  private suspend fun playAudioFileBlocking(
      seq: Long,
      messageId: String,
      audioFile: File,
      engineLabel: String,
      usingOfflineFallback: Boolean,
      lastError: String?,
  ) {
    if (seq != playbackSeq.get()) return
    releaseMediaPlayer()

    val completion = CompletableDeferred<Unit>()
    val preparedPlayer =
        withContext(Dispatchers.IO) {
          withTimeout(8_000L) {
            val mp = MediaPlayer()
            try {
              mp.setAudioAttributes(
                  AudioAttributes.Builder()
                      .setUsage(AudioAttributes.USAGE_MEDIA)
                      .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                      .build(),
              )
              mp.setDataSource(audioFile.absolutePath)
              mp.setOnCompletionListener {
                completion.complete(Unit)
              }
              mp.setOnErrorListener { _, what, extra ->
                completion.completeExceptionally(IOException("MediaPlayer error ($what/$extra)"))
                true
              }
              mp.prepare()
              mp
            } catch (t: Throwable) {
              runCatching { mp.reset(); mp.release() }
              throw t
            }
          }
        }

    if (seq != playbackSeq.get()) {
      runCatching { preparedPlayer.reset(); preparedPlayer.release() }
      return
    }

    mediaPlayer = preparedPlayer
    _state.value =
        TtsPlaybackState(
            speakingMessageId = messageId,
            loadingMessageId = null,
            usingOfflineFallback = usingOfflineFallback,
            lastEngineLabel = engineLabel,
            lastError = lastError,
        )

    try {
      preparedPlayer.start()
      completion.await()
    } finally {
      if (mediaPlayer === preparedPlayer) {
        releaseMediaPlayer()
      } else {
        runCatching { preparedPlayer.reset(); preparedPlayer.release() }
      }
    }
  }

  private fun releaseMediaPlayer() {
    val mp = mediaPlayer
    mediaPlayer = null
    if (mp != null) {
      runCatching {
        if (mp.isPlaying) mp.stop()
        mp.reset()
        mp.release()
      }
    }
  }

  private fun fallbackToSystemTts(
      seq: Long,
      messageId: String,
      text: String,
      voiceShortName: String,
      ratePercent: Int,
      reason: String,
  ) {
    if (seq != playbackSeq.get()) return
    Log.i(TAG, "Falling back to Android system TTS ($reason)")
    onNotice("Microsoft Neural TTS failed ($reason) — using device voice", true)

    val speechRate = (1.0f + ratePercent / 100f).coerceIn(0.6f, 1.8f)
    val locale = parseLocaleFromVoiceShortName(voiceShortName)
    val desiredGender =
        _voices.value.firstOrNull { it.shortName == voiceShortName }?.gender?.lowercase(Locale.US).orEmpty()

    _state.value =
        TtsPlaybackState(
            speakingMessageId = null,
            loadingMessageId = messageId,
            usingOfflineFallback = true,
            lastEngineLabel = "Android Device TTS (Fallback)",
            lastError = reason,
        )

    fun speakNow(tts: TextToSpeech) {
      if (seq != playbackSeq.get()) return
      tts.language = locale
      // Pick best matching local Android voice by locale & gender when available
      runCatching {
        val candidates =
            tts.voices
                ?.filter { !it.isNetworkConnectionRequired && it.locale.language.equals(locale.language, ignoreCase = true) }
                .orEmpty()
        if (candidates.isNotEmpty()) {
          val regionMatches = candidates.filter { it.locale.country.equals(locale.country, ignoreCase = true) }
          val pool = regionMatches.ifEmpty { candidates }
          val genderMatched =
              if (desiredGender.isNotBlank()) {
                pool.firstOrNull { v ->
                  val n = v.name.lowercase(Locale.US)
                  (desiredGender == "female" && (n.contains("female") || n.contains("-f-") || n.contains("sfg"))) ||
                      (desiredGender == "male" && (n.contains("male") || n.contains("-m-") || n.contains("iom")))
                }
              } else null
          (genderMatched ?: pool.firstOrNull())?.let { tts.voice = it }
        }
      }
      tts.setSpeechRate(speechRate)
      tts.setOnUtteranceProgressListener(
          object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
              if (seq != playbackSeq.get()) return
              _state.value =
                  TtsPlaybackState(
                      speakingMessageId = messageId,
                      loadingMessageId = null,
                      usingOfflineFallback = true,
                      lastEngineLabel = "Android Device TTS (Fallback)",
                      lastError = reason,
                  )
            }

            override fun onDone(utteranceId: String?) {
              if (seq != playbackSeq.get()) return
              _state.update {
                if (it.speakingMessageId == messageId) {
                  it.copy(speakingMessageId = null, loadingMessageId = null)
                } else it
              }
            }

            @Deprecated("Deprecated in Android API")
            override fun onError(utteranceId: String?) {
              if (seq == playbackSeq.get()) {
                _state.update { it.copy(speakingMessageId = null, loadingMessageId = null) }
              }
            }
          },
      )
      val bounded = text.take(3800)
      tts.speak(bounded, TextToSpeech.QUEUE_FLUSH, null, messageId)
    }

    val existing = systemTts
    if (existing != null && systemTtsReady) {
      speakNow(existing)
      return
    }
    var created: TextToSpeech? = null
    val initCompleted = AtomicBoolean(false)
    created =
        TextToSpeech(appContext) { status ->
          initCompleted.set(true)
          if (status == TextToSpeech.SUCCESS) {
            systemTtsReady = true
            if (seq == playbackSeq.get()) {
              created?.let { speakNow(it) }
            }
          } else if (seq == playbackSeq.get()) {
            _state.value =
                TtsPlaybackState(
                    usingOfflineFallback = true,
                    lastEngineLabel = "TTS Unavailable",
                    lastError = "$reason · Device TTS unavailable",
                )
            onNotice("Device TTS engine is unavailable", true)
          }
        }
    systemTts = created
    // Safety watchdog: never leave loadingMessageId spinning if OEM TTS init stalls.
    scope.launch {
      delay(5_000L)
      if (!initCompleted.get() && seq == playbackSeq.get() && _state.value.loadingMessageId == messageId) {
        _state.value =
            TtsPlaybackState(
                usingOfflineFallback = true,
                lastEngineLabel = "TTS Init Timeout",
                lastError = "$reason · Android TextToSpeech did not initialize within 5s",
            )
        onNotice("Voice playback timed out — download an Offline Neural Voice in Settings", true)
      }
    }
  }

  private fun currentAdjustedEpochSeconds(): Double =
      System.currentTimeMillis() / 1000.0 + clockSkewSeconds

  private fun syncClockSkewViaHead(): Boolean = runCatching {
    val headReq = Request.Builder().url("https://$EDGE_HOST/").head().build()
    httpClient.newCall(headReq).execute().use { resp ->
      val dateHdr = resp.header("Date")
      if (!dateHdr.isNullOrBlank() && adjustClockSkewFromDateHeader(dateHdr)) return true
    }
    val getReq = Request.Builder().url("https://$EDGE_HOST/").get().build()
    httpClient.newCall(getReq).execute().use { resp ->
      val dateHdr = resp.header("Date")
      !dateHdr.isNullOrBlank() && adjustClockSkewFromDateHeader(dateHdr)
    }
  }.getOrDefault(false)

  private fun adjustClockSkewFromDateHeader(dateHeader: String): Boolean {
    val parsed = parseRfc1123EpochSeconds(dateHeader) ?: return false
    val localSec = System.currentTimeMillis() / 1000.0
    clockSkewSeconds = parsed - localSec
    Log.i(TAG, "Adjusted Edge TTS clock skew by ${clockSkewSeconds.toLong()}s")
    return true
  }

  private fun voicesCacheFile(): File = File(appContext.filesDir, VOICES_CACHE_FILENAME)

  private fun loadCachedVoicesFromDisk() {
    runCatching {
      val f = voicesCacheFile()
      if (!f.isFile) return
      val parsed = parseVoicesJson(f.readText(StandardCharsets.UTF_8))
      if (parsed.isNotEmpty()) {
        _voices.value = parsed
      }
    }
  }

  private fun saveVoicesToDisk(list: List<EdgeVoiceInfo>) {
    runCatching {
      val arr = JSONArray()
      list.forEach { v ->
        arr.put(
            org.json.JSONObject()
                .put("ShortName", v.shortName)
                .put("FriendlyName", v.friendlyName)
                .put("Locale", v.locale)
                .put("Gender", v.gender),
        )
      }
      voicesCacheFile().writeText(arr.toString(), StandardCharsets.UTF_8)
    }
  }

  private class EdgeClockSkewException(
      message: String,
      val dateHeader: String?,
  ) : IOException(message)

  /**
   * Exact Kotlin implementation of Microsoft Edge Read Aloud's Sec-MS-GEC v2
   * DRM token generator (CS64 + custom-initialized SHA-256 digest).
   */
  private object EdgeDrmV2 {
    private const val U32_MASK = 0xFFFFFFFFL

    private val SHA256_INITIAL =
        longArrayOf(
            0x6A09E667L, 0xBB67AE85L, 0x3C6EF372L, 0xA54FF53AL,
            0x510E527FL, 0x9B05688CL, 0x1F83D9ABL, 0x5BE0CD19L,
        )

    private val SHA256_STATE =
        longArrayOf(
            0xFD9FBEA2L, 0x91243CE7L, 0xBE499094L, 0xCD2E1E0AL,
            0x6C006F49L, 0x04BD35ABL, 0xFEB0A7E4L, 0x03EFFBD2L,
        )

    private val SHA256_SCHEDULE =
        longArrayOf(
            0xEB24BF9EL, 0x1558691FL, 0xA0C09EE2L, 0x0CFA32BAL,
            0xA622EE8CL, 0xD1DD9491L, 0xC0DD25A0L, 0xF9E70AB6L,
            0xF0C31573L, 0x7058CE4EL, 0x7188E606L, 0x00E5AB33L,
            0xD258B060L, 0x72766564L,
        )

    private val SHA256_ROUND_CONSTANTS =
        longArrayOf(
            0x428A2F98L, 0x71374491L, 0xB5C0FBCFL, 0xE9B5DBA5L,
            0x3956C25BL, 0x59F111F1L, 0x923F82A4L, 0xAB1C5ED5L,
            0xD807AA98L, 0x12835B01L, 0x243185BEL, 0x550C7DC3L,
            0x72BE5D74L, 0x80DEB1FEL, 0x9BDC06A7L, 0xC19BF174L,
            0xE49B69C1L, 0xEFBE4786L, 0x0FC19DC6L, 0x240CA1CCL,
            0x2DE92C6FL, 0x4A7484AAL, 0x5CB0A9DCL, 0x76F988DAL,
            0x983E5152L, 0xA831C66DL, 0xB00327C8L, 0xBF597FC7L,
            0xC6E00BF3L, 0xD5A79147L, 0x06CA6351L, 0x14292967L,
            0x27B70A85L, 0x2E1B2138L, 0x4D2C6DFCL, 0x53380D13L,
            0x650A7354L, 0x766A0ABBL, 0x81C2C92EL, 0x92722C85L,
            0xA2BFE8A1L, 0xA81A664BL, 0xC24B8B70L, 0xC76C51A3L,
            0xD192E819L, 0xD6990624L, 0xF40E3585L, 0x106AA070L,
            0x19A4C116L, 0x1E376C08L, 0x2748774CL, 0x34B0BCB5L,
            0x391C0CB3L, 0x4ED8AA4AL, 0x5B9CCA4FL, 0x682E6FF3L,
            0x748F82EEL, 0x78A5636FL, 0x84C87814L, 0x8CC70208L,
            0x90BEFFFAL, 0xA4506CEBL, 0xBEF9A3F7L, 0xC67178F2L,
        )

    private const val SHA256_ADJUSTMENT = 0xC9DC06A7L
    private const val SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80L
    private const val SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0L

    private val SHA256_BLOCK_CONSTANTS =
        LongArray(64) { i ->
          if (i == 14) SHA256_ADJUSTMENT else SHA256_ROUND_CONSTANTS[i]
        }

    private val CS64_COEFF_A =
        longArrayOf(
            0xE82E91B1L, 0x44DE24C6L, 0x3BEB65BCL, 0xC89C5933L,
            0x8D1EC211L, 0x314EF5D5L, 0xE92491B1L, 0xF0A5B9D5L,
            0x06064CF3L, 0xDA79FA60L, 0xBED20560L, 0x89F9C9F8L,
            0x35FA38C6L, 0xCB49E3C6L,
        )

    private val CS64_COEFF_B =
        longArrayOf(
            0xB32700D0L, 0x88DFF51DL, 0x29514038L, 0xB328CBDFL,
            0xD405B4D5L, 0x26E55F3CL, 0x607801C6L, 0x82B2C1FBL,
            0xFA51A3DAL, 0x207CC464L, 0x3C3C74F3L, 0xD2D14B61L,
            0xBB04A2C1L, 0xC5626167L,
        )

    private const val CS64_FACTOR = 0x82893933L
    private const val CS64_ADJUSTMENT0 = 0xF2F90B1AL
    private const val CS64_ADJUSTMENT1 = 0x0B1A0000L

    private fun rotr32(value: Long, bits: Int): Long {
      val v = value and U32_MASK
      return ((v ushr bits) or (v shl (32 - bits))) and U32_MASK
    }

    private fun rol16(value: Long): Long {
      val v = value and U32_MASK
      return ((v shl 16) or (v ushr 16)) and U32_MASK
    }

    private fun sigma0(value: Long): Long {
      val v = value and U32_MASK
      return (rotr32(v, 7) xor rotr32(v, 18) xor (v ushr 3)) and U32_MASK
    }

    private fun sigma1(value: Long): Long {
      val v = value and U32_MASK
      return (rotr32(v, 17) xor rotr32(v, 19) xor (v ushr 10)) and U32_MASK
    }

    private fun expandSchedule(words: LongArray, firstWord: Int) {
      for (i in firstWord until 64) {
        val s1 = sigma1(words[i - 2])
        val s0 = sigma0(words[i - 15])
        words[i] = (s1 + words[i - 7] + s0 + words[i - 16]) and U32_MASK
      }
    }

    private fun sha256Rounds(state: LongArray, words: LongArray, firstRound: Int): LongArray {
      var a = state[0]
      var b = state[1]
      var c = state[2]
      var d = state[3]
      var e = state[4]
      var f = state[5]
      var g = state[6]
      var h = state[7]
      val constants = if (firstRound == 14) SHA256_BLOCK_CONSTANTS else SHA256_ROUND_CONSTANTS

      for (i in firstRound until 64) {
        val bigSigma1 = rotr32(e, 6) xor rotr32(e, 11) xor rotr32(e, 25)
        val ch = g xor (e and (f xor g))
        val t1 = (h + bigSigma1 + ch + constants[i] + words[i]) and U32_MASK
        val bigSigma0 = rotr32(a, 2) xor rotr32(a, 13) xor rotr32(a, 22)
        val maj = (a and b) or (c and (a or b))
        val t2 = (bigSigma0 + maj) and U32_MASK
        h = g
        g = f
        f = e
        e = (d + t1) and U32_MASK
        d = c
        c = b
        b = a
        a = (t1 + t2) and U32_MASK
      }
      return longArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun sha256Init(prefix7: ByteArray): LongArray {
      val words = LongArray(64)
      words[14] =
          ((prefix7[0].toLong() and 0xFFL) shl 16) or
              ((prefix7[1].toLong() and 0xFFL) shl 8) or
              (prefix7[2].toLong() and 0xFFL)
      words[15] =
          ((prefix7[3].toLong() and 0xFFL) shl 24) or
              ((prefix7[4].toLong() and 0xFFL) shl 16) or
              ((prefix7[5].toLong() and 0xFFL) shl 8) or
              (prefix7[6].toLong() and 0xFFL)

      for (i in 16 until 30) {
        var value = SHA256_SCHEDULE[i - 16]
        if (i - 2 >= 14) {
          val s1 = sigma1(words[i - 2])
          value += if (i == 16) (s1 xor SHA256_SIGMA1_ADJUSTMENT) else s1
        }
        if (i - 7 >= 14) {
          value += words[i - 7]
        }
        if (i - 15 >= 14) {
          val s0 = sigma0(words[i - 15])
          value += if (i == 29) (s0 xor SHA256_SIGMA0_ADJUSTMENT) else s0
        }
        words[i] = value and U32_MASK
      }

      words[30] =
          (sigma1(words[28]) +
              words[23] +
              sigma0(words[15]) +
              words[14] +
              SHA256_ADJUSTMENT -
              SHA256_ROUND_CONSTANTS[14]) and U32_MASK

      expandSchedule(words, 31)
      val working = sha256Rounds(SHA256_STATE, words, 14)
      return LongArray(8) { i -> (SHA256_INITIAL[i] + working[i]) and U32_MASK }
    }

    private fun sha256Digest(data: ByteArray): ByteArray {
      require(data.size >= 7) { "Token data must contain at least 7 bytes" }
      val totalLen = 57 + data.size
      val tailLen = data.size - 7
      val zeroPad = ((55 - totalLen) % 64 + 64) % 64
      val padded = ByteArray(tailLen + 1 + zeroPad + 8)
      System.arraycopy(data, 7, padded, 0, tailLen)
      padded[tailLen] = 0x80.toByte()
      val bitLen = totalLen.toLong() * 8L
      val lenOffset = padded.size - 8
      for (i in 0 until 8) {
        padded[lenOffset + i] = ((bitLen ushr ((7 - i) * 8)) and 0xFFL).toByte()
      }

      var state = sha256Init(data.copyOfRange(0, 7))
      val words = LongArray(64)
      var offset = 0
      while (offset < padded.size) {
        for (w in 0 until 16) {
          val p = offset + w * 4
          words[w] =
              ((padded[p].toLong() and 0xFFL) shl 24) or
                  ((padded[p + 1].toLong() and 0xFFL) shl 16) or
                  ((padded[p + 2].toLong() and 0xFFL) shl 8) or
                  (padded[p + 3].toLong() and 0xFFL)
        }
        expandSchedule(words, 16)
        val working = sha256Rounds(state, words, 0)
        state = LongArray(8) { i -> (state[i] + working[i]) and U32_MASK }
        offset += 64
      }

      val out = ByteArray(32)
      for (i in 0 until 8) {
        val v = state[i]
        out[i * 4] = ((v ushr 24) and 0xFFL).toByte()
        out[i * 4 + 1] = ((v ushr 16) and 0xFFL).toByte()
        out[i * 4 + 2] = ((v ushr 8) and 0xFFL).toByte()
        out[i * 4 + 3] = (v and 0xFFL).toByte()
      }
      return out
    }

    private fun unpackLeU32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun wordsLe4Even(data: ByteArray): LongArray {
      if (data.isEmpty()) return LongArray(0)
      val paddedLen = ((data.size + 3) / 4) * 4
      val padded = ByteArray(paddedLen)
      System.arraycopy(data, 0, padded, 0, data.size)
      val rawCount = paddedLen / 4
      val evenCount = if (rawCount % 2 == 1) rawCount + 1 else rawCount
      return LongArray(evenCount) { i ->
        if (i < rawCount) unpackLeU32(padded, i * 4) else 0L
      }
    }

    private fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<Long, Long> {
      val keyA = (unpackLeU32(digest, 0) or 1L) and U32_MASK
      val keyB = (unpackLeU32(digest, 4) or 1L) and U32_MASK
      val factor0 = (keyA * CS64_FACTOR) and U32_MASK
      val factor1 = (keyB * CS64_FACTOR) and U32_MASK

      val prefixed = ByteArray(1 + data.size)
      prefixed[0] = 0
      System.arraycopy(data, 0, prefixed, 1, data.size)
      val dataWords = wordsLe4Even(prefixed)

      val totalPairs = CS64_COEFF_A.size + dataWords.size
      val terms = LongArray(totalPairs)
      val offsets = LongArray(totalPairs)

      for (i in CS64_COEFF_A.indices) {
        val f = if (i % 2 == 0) factor0 else factor1
        terms[i] = (CS64_COEFF_A[i] * f) and U32_MASK
        offsets[i] = CS64_COEFF_B[i]
      }
      for (i in dataWords.indices) {
        val word = dataWords[i]
        var term = word * (if (i % 2 == 0) keyA else keyB)
        var offset = rol16(word) * (if (i % 2 == 0) 0xEF0569FBL else 0xC31713DBL)
        if (i == 0) {
          term += CS64_ADJUSTMENT0 * factor0
          offset += CS64_ADJUSTMENT1
        }
        terms[CS64_COEFF_A.size + i] = term and U32_MASK
        offsets[CS64_COEFF_A.size + i] = offset and U32_MASK
      }

      var swapAcc = 0L
      var swapLast = 0L
      var state = 0L
      var acc = 0L

      var i = 0
      while (i < totalPairs) {
        val x = terms[i]
        val y = terms[i + 1]

        var t = rol16((offsets[i] + x) and U32_MASK)
        var q = (t * 0x76F50F34L) and U32_MASK
        swapAcc = (swapAcc + ((rol16(q) * 0xC3EFEA97L + q) and U32_MASK)) and U32_MASK

        t = rol16((offsets[i + 1] + y) and U32_MASK)
        q = (t * 0x1881CE3CL) and U32_MASK
        swapLast = (rol16(q) * 0x35BD1EC9L + q) and U32_MASK
        swapAcc = (swapAcc + swapLast) and U32_MASK

        state = (state * keyA + x) and U32_MASK
        state = (rol16(state) * 0xCF98B111L) and U32_MASK
        state = (rol16(state) * 0x87085B9FL) and U32_MASK
        state = (rol16(state) * 0x12CEB96DL) and U32_MASK
        state = (rol16(state) * 0x257E1D83L) and U32_MASK
        acc = (acc + state) and U32_MASK

        t = (state * keyB + y) and U32_MASK
        t = (rol16(t) * 0xA27416F5L) and U32_MASK
        t = (rol16(t) * 0xD38396FFL) and U32_MASK
        state = (rol16((rol16(t) * 0x7C932B89L) and U32_MASK) * 0xBFA49F69L) and U32_MASK
        acc = (acc + state) and U32_MASK

        i += 2
      }
      return Pair((swapLast xor state) and U32_MASK, (swapAcc xor acc) and U32_MASK)
    }

    fun tokenHash(data: ByteArray): String {
      val digest = sha256Digest(data)
      val (w0, w1) = cs64Digest(data, digest)
      val cs64Bytes =
          byteArrayOf(
              (w0 and 0xFFL).toByte(),
              ((w0 ushr 8) and 0xFFL).toByte(),
              ((w0 ushr 16) and 0xFFL).toByte(),
              ((w0 ushr 24) and 0xFFL).toByte(),
              (w1 and 0xFFL).toByte(),
              ((w1 ushr 8) and 0xFFL).toByte(),
              ((w1 ushr 16) and 0xFFL).toByte(),
              ((w1 ushr 24) and 0xFFL).toByte(),
          )
      return "${toUpperHex(cs64Bytes)}-${toUpperHex(digest)}"
    }

    private fun toUpperHex(bytes: ByteArray): String {
      val hexChars = "0123456789ABCDEF"
      val sb = StringBuilder(bytes.size * 2)
      for (b in bytes) {
        val v = b.toInt() and 0xFF
        sb.append(hexChars[v ushr 4])
        sb.append(hexChars[v and 0x0F])
      }
      return sb.toString()
    }
  }

  companion object {
    private const val TAG = "OpencodeXEdgeTts"
    const val DEFAULT_VOICE = "en-US-AndrewMultilingualNeural"

    const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val CHROMIUM_MAJOR_VERSION = "143"
    private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
    const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"
    private const val EDGE_ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
    private const val EDGE_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36 Edg/$CHROMIUM_MAJOR_VERSION.0.0.0"
    private const val SEC_CH_UA =
        "\" Not;A Brand\";v=\"99\", \"Microsoft Edge\";v=\"$CHROMIUM_MAJOR_VERSION\", \"Chromium\";v=\"$CHROMIUM_MAJOR_VERSION\""

    private const val EDGE_HOST = "speech.platform.bing.com"
    private const val WSS_PATH = "/consumer/speech/synthesize/readaloud/edge/v1"
    private const val VOICES_LIST_URL =
        "https://$EDGE_HOST/consumer/speech/synthesize/readaloud/voices/list?trustedclienttoken=$TRUSTED_CLIENT_TOKEN"
    private const val WSS_BASE_URL = "wss://$EDGE_HOST$WSS_PATH"
    private const val WIN_EPOCH_SECONDS = 11644473600.0
    private const val S_TO_NS_TICKS = 10_000_000.0 // 100ns intervals per second
    private const val MAX_CHUNK_CHARS = 1500
    private const val VOICES_CACHE_FILENAME = "edge_tts_voices_v1.json"

    private val SHORT_VOICE_REGEX =
        Regex("^([a-z]{2,}(?:-[A-Z][a-z]{3})?)-([A-Z]{2,})-(.+Neural)$")

    /**
     * Generates Microsoft Edge's `Sec-MS-GEC` v2 DRM token (`<16-char CS64>-<64-char SHA256>`):
     * Unix epoch seconds -> Windows FILETIME -> floored to 5-min window ->
     * 100ns ticks integer + TrustedClientToken -> Edge v2 CS64 + SHA-256 uppercase hex.
     */
    fun generateSecMsGec(epochSeconds: Double): String {
      var ticks = epochSeconds + WIN_EPOCH_SECONDS
      ticks -= ticks % 300.0
      val ticks100Ns = (ticks * S_TO_NS_TICKS).toLong()
      val strToHash = "${ticks100Ns}$TRUSTED_CLIENT_TOKEN"
      return EdgeDrmV2.tokenHash(strToHash.toByteArray(StandardCharsets.US_ASCII))
    }

    /**
     * Formats short voice identifiers (e.g. `en-US-AndrewMultilingualNeural`,
     * `bn-IN-TanishaaNeural`, `zh-CN-liaoning-XiaobeiNeural`,
     * `iu-Latn-CA-TaqqiqNeural`) into Microsoft Edge's canonical server voice
     * attribute string used inside SSML `<voice name='...'>`.
     */
    fun formatServerVoiceName(voiceShortName: String): String {
      val trimmed = voiceShortName.trim()
      if (trimmed.startsWith("Microsoft Server Speech Text to Speech Voice (")) {
        return trimmed
      }
      val m = SHORT_VOICE_REGEX.matchEntire(trimmed) ?: return trimmed
      val lang = m.groupValues[1]
      var region = m.groupValues[2]
      var name = m.groupValues[3]
      val dashIdx = name.indexOf('-')
      if (dashIdx >= 0) {
        region = "$region-${name.substring(0, dashIdx)}"
        name = name.substring(dashIdx + 1)
      }
      return "Microsoft Server Speech Text to Speech Voice ($lang-$region, $name)"
    }

    fun generateMuid(): String =
        UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)

    fun parseRfc1123EpochSeconds(dateHeader: String): Double? {
      val fmt =
          SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
          }
      return runCatching { fmt.parse(dateHeader.trim())?.time?.div(1000.0) }.getOrNull()
    }

    fun jsDateTimestamp(epochSeconds: Double = System.currentTimeMillis() / 1000.0): String {
      val fmt =
          SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
          }
      return fmt.format(Date((epochSeconds * 1000.0).toLong()))
    }

    fun buildSpeechConfigFrame(timestamp: String): String =
        "X-Timestamp:$timestamp\r\n" +
            "Content-Type:application/json; charset=utf-8\r\n" +
            "Path:speech.config\r\n\r\n" +
            "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"}," +
            "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"

    fun buildSsmlFrame(
        requestId: String,
        timestamp: String,
        voiceShortName: String,
        ratePercent: Int,
        text: String,
    ): String {
      val rateStr = if (ratePercent >= 0) "+${ratePercent}%" else "${ratePercent}%"
      val escaped = xmlEscape(text)
      val serverVoice = formatServerVoiceName(voiceShortName)
      val ssml =
          "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
              "<voice name='${xmlEscape(serverVoice)}'>" +
              "<prosody pitch='+0Hz' rate='$rateStr' volume='+0%'>$escaped</prosody>" +
              "</voice></speak>"
      return "X-RequestId:$requestId\r\n" +
          "Content-Type:application/ssml+xml\r\n" +
          "X-Timestamp:${timestamp}Z\r\n" +
          "Path:ssml\r\n\r\n$ssml"
    }

    /**
     * Parses a binary WebSocket message from Edge TTS. Format:
     * [2-byte big-endian unsigned header length][UTF-8 headers][raw MP3 audio bytes].
     */
    fun extractAudioPayload(raw: ByteArray): ByteArray? {
      if (raw.size <= 2) return null
      val headerLen = ((raw[0].toInt() and 0xFF) shl 8) or (raw[1].toInt() and 0xFF)
      val audioOffset = 2 + headerLen
      if (audioOffset >= raw.size) return null
      val headerText = String(raw, 2, headerLen, StandardCharsets.UTF_8)
      val isAudioPath =
          headerText.lineSequence().any { line ->
            val trimmed = line.trim()
            trimmed.equals("Path:audio", ignoreCase = true) ||
                trimmed.equals("Path: audio", ignoreCase = true)
          }
      if (!isAudioPath) return null
      return raw.copyOfRange(audioOffset, raw.size)
    }

    fun parseVoicesJson(rawJson: String): List<EdgeVoiceInfo> = runCatching {
      val arr = JSONArray(rawJson)
      val out = ArrayList<EdgeVoiceInfo>(arr.length())
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val shortName = o.optString("ShortName").trim()
        if (shortName.isEmpty()) continue
        out.add(
            EdgeVoiceInfo(
                shortName = shortName,
                friendlyName = o.optString("FriendlyName", shortName).trim(),
                locale = o.optString("Locale", "en-US").trim(),
                gender = o.optString("Gender", "").trim(),
            ),
        )
      }
      out.sortedWith(compareBy<EdgeVoiceInfo> { it.locale }.thenBy { it.displayName })
    }.getOrDefault(emptyList())

    /**
     * Strips Markdown formatting, fenced code blocks, and URLs so natural TTS
     * voices read chat messages cleanly without spelling out punctuation.
     */
    fun cleanTextForSpeech(raw: String): String {
      var s = raw
      // Replace fenced code blocks with a concise spoken cue
      s = s.replace(Regex("```[\\s\\S]*?```"), " Code block. ")
      // Markdown links [label](url) -> label
      s = s.replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
      // Inline code backticks
      s = s.replace("`", "")
      // Headings, list bullets, blockquotes, emphasis markers
      s = s.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
      s = s.replace(Regex("(?m)^\\s*>\\s?"), "")
      s = s.replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
      s = s.replace(Regex("[*_~]{1,3}"), "")
      // Strip raw long URLs so voice doesn't read https slash slash
      s = s.replace(Regex("https?://\\S+"), "link")
      // Remove control chars (except whitespace)
      s = s.replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]"), " ")
      return s.replace(Regex("\\s+"), " ").trim()
    }

    fun splitIntoSpeechChunks(text: String, maxChars: Int = MAX_CHUNK_CHARS): List<String> {
      val trimmed = text.trim()
      if (trimmed.length <= maxChars) return listOf(trimmed)
      val out = mutableListOf<String>()
      var idx = 0
      while (idx < trimmed.length) {
        val end = (idx + maxChars).coerceAtMost(trimmed.length)
        if (end == trimmed.length) {
          out.add(trimmed.substring(idx).trim())
          break
        }
        val slice = trimmed.substring(idx, end)
        val splitAt =
            maxOf(
                slice.lastIndexOf(". "),
                slice.lastIndexOf("! "),
                slice.lastIndexOf("? "),
                slice.lastIndexOf('\n'),
            ).let { pos ->
              if (pos >= maxChars / 3) pos + 1
              else slice.lastIndexOf(' ').takeIf { it > 0 } ?: slice.length
            }
        val part = trimmed.substring(idx, idx + splitAt).trim()
        if (part.isNotEmpty()) out.add(part)
        idx += splitAt
        while (idx < trimmed.length && trimmed[idx].isWhitespace()) idx++
      }
      return out.ifEmpty { listOf(trimmed) }
    }

    fun xmlEscape(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    fun parseLocaleFromVoiceShortName(shortName: String): Locale {
      val parts = shortName.split("-")
      return if (parts.size >= 2) Locale.forLanguageTag("${parts[0]}-${parts[1]}") else Locale.US
    }

    val CURATED_FALLBACK_VOICES: List<EdgeVoiceInfo> =
        listOf(
            EdgeVoiceInfo("en-US-AndrewMultilingualNeural", "Microsoft Andrew Multilingual Online (Natural) - English (United States)", "en-US", "Male"),
            EdgeVoiceInfo("en-US-AvaMultilingualNeural", "Microsoft Ava Multilingual Online (Natural) - English (United States)", "en-US", "Female"),
            EdgeVoiceInfo("en-US-EmmaMultilingualNeural", "Microsoft Emma Multilingual Online (Natural) - English (United States)", "en-US", "Female"),
            EdgeVoiceInfo("en-US-BrianMultilingualNeural", "Microsoft Brian Multilingual Online (Natural) - English (United States)", "en-US", "Male"),
            EdgeVoiceInfo("en-US-AriaNeural", "Microsoft Aria Online (Natural) - English (United States)", "en-US", "Female"),
            EdgeVoiceInfo("en-US-GuyNeural", "Microsoft Guy Online (Natural) - English (United States)", "en-US", "Male"),
            EdgeVoiceInfo("en-US-JennyNeural", "Microsoft Jenny Online (Natural) - English (United States)", "en-US", "Female"),
            EdgeVoiceInfo("en-GB-SoniaNeural", "Microsoft Sonia Online (Natural) - English (United Kingdom)", "en-GB", "Female"),
            EdgeVoiceInfo("en-GB-RyanNeural", "Microsoft Ryan Online (Natural) - English (United Kingdom)", "en-GB", "Male"),
            EdgeVoiceInfo("en-IN-NeerjaNeural", "Microsoft Neerja Online (Natural) - English (India)", "en-IN", "Female"),
            EdgeVoiceInfo("en-IN-PrabhatNeural", "Microsoft Prabhat Online (Natural) - English (India)", "en-IN", "Male"),
            EdgeVoiceInfo("bn-IN-TanishaaNeural", "Microsoft Tanishaa Online (Natural) - Bengali (India)", "bn-IN", "Female"),
            EdgeVoiceInfo("bn-IN-BashkarNeural", "Microsoft Bashkar Online (Natural) - Bengali (India)", "bn-IN", "Male"),
            EdgeVoiceInfo("bn-BD-NabanitaNeural", "Microsoft Nabanita Online (Natural) - Bengali (Bangladesh)", "bn-BD", "Female"),
            EdgeVoiceInfo("hi-IN-SwaraNeural", "Microsoft Swara Online (Natural) - Hindi (India)", "hi-IN", "Female"),
            EdgeVoiceInfo("hi-IN-MadhurNeural", "Microsoft Madhur Online (Natural) - Hindi (India)", "hi-IN", "Male"),
            EdgeVoiceInfo("es-ES-ElviraNeural", "Microsoft Elvira Online (Natural) - Spanish (Spain)", "es-ES", "Female"),
            EdgeVoiceInfo("fr-FR-DeniseNeural", "Microsoft Denise Online (Natural) - French (France)", "fr-FR", "Female"),
            EdgeVoiceInfo("de-DE-KatjaNeural", "Microsoft Katja Online (Natural) - German (Germany)", "de-DE", "Female"),
            EdgeVoiceInfo("ja-JP-NanamiNeural", "Microsoft Nanami Online (Natural) - Japanese (Japan)", "ja-JP", "Female"),
            EdgeVoiceInfo("ko-KR-SunHiNeural", "Microsoft Sun-Hi Online (Natural) - Korean (Korea)", "ko-KR", "Female"),
            EdgeVoiceInfo("zh-CN-XiaoxiaoNeural", "Microsoft Xiaoxiao Online (Natural) - Chinese (Mainland)", "zh-CN", "Female"),
            EdgeVoiceInfo("pt-BR-FranciscaNeural", "Microsoft Francisca Online (Natural) - Portuguese (Brazil)", "pt-BR", "Female"),
            EdgeVoiceInfo("ar-SA-ZariyahNeural", "Microsoft Zariyah Online (Natural) - Arabic (Saudi Arabia)", "ar-SA", "Female"),
        )
  }
}
