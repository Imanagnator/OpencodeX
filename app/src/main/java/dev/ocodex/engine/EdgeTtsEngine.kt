package dev.ocodex.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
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
          val parts = locale.split("-")
          val loc =
              if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(locale)
          val lang = loc.getDisplayLanguage(Locale.ENGLISH)
          val country = loc.getDisplayCountry(Locale.ENGLISH)
          if (country.isNotBlank()) "$lang ($country)" else lang.ifBlank { locale }
        }.getOrDefault(locale)
}

data class TtsPlaybackState(
    val speakingMessageId: String? = null,
    val loadingMessageId: String? = null,
    val usingOfflineFallback: Boolean = false,
)

/**
 * Microsoft Edge Neural TTS engine (300+ free realistic neural voices via
 * Microsoft Edge Read Aloud WebSocket service) with automatic clock-skew
 * recovery and honest fallback to Android system TextToSpeech if offline.
 */
class EdgeTtsEngine(
    context: Context,
    private val onNotice: (message: String, isError: Boolean) -> Unit = { _, _ -> },
) {
  private val appContext = context.applicationContext
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val httpClient: OkHttpClient =
      OkHttpClient.Builder()
          .connectTimeout(12, TimeUnit.SECONDS)
          .readTimeout(25, TimeUnit.SECONDS)
          .writeTimeout(15, TimeUnit.SECONDS)
          .pingInterval(20, TimeUnit.SECONDS)
          .build()

  private val _state = MutableStateFlow(TtsPlaybackState())
  val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

  private val _voices = MutableStateFlow<List<EdgeVoiceInfo>>(CURATED_FALLBACK_VOICES)
  val voices: StateFlow<List<EdgeVoiceInfo>> = _voices.asStateFlow()

  private val _voicesLoading = MutableStateFlow(false)
  val voicesLoading: StateFlow<Boolean> = _voicesLoading.asStateFlow()

  @Volatile private var clockSkewSeconds: Double = 0.0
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
    stop()
    val voice = voiceShortName.trim().ifBlank { DEFAULT_VOICE }
    val clampedRate = ratePercent.coerceIn(-40, 60)

    _state.value = TtsPlaybackState(speakingMessageId = null, loadingMessageId = messageId)
    activeJob =
        scope.launch {
          val mp3Result =
              withContext(Dispatchers.IO) {
                runCatching { synthesizeAllChunks(clean, voice, clampedRate) }
              }
          mp3Result
              .onSuccess { mp3Bytes ->
                if (mp3Bytes.isEmpty()) {
                  fallbackToSystemTts(messageId, clean, voice, clampedRate, "Empty neural audio")
                } else {
                  playMp3Bytes(messageId, mp3Bytes)
                }
              }
              .onFailure { err ->
                Log.w(TAG, "Microsoft Edge Neural TTS failed, falling back to device TTS", err)
                fallbackToSystemTts(
                    messageId = messageId,
                    text = clean,
                    voiceShortName = voice,
                    ratePercent = clampedRate,
                    reason = err.message ?: "network error",
                )
              }
        }
  }

  fun stop() {
    activeJob?.cancel()
    activeJob = null
    runCatching { activeWebSocket?.cancel() }
    activeWebSocket = null
    releaseMediaPlayer()
    runCatching { systemTts?.stop() }
    _state.value = TtsPlaybackState()
  }

  fun release() {
    stop()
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
              .header("Authority", "speech.platform.bing.com")
              .header("Sec-CH-UA", SEC_CH_UA)
              .header("Sec-CH-UA-Mobile", "?0")
              .header("Cookie", "muid=${generateMuid()};")
              .build()
      httpClient.newCall(req).execute().use { resp ->
        if (resp.code == 403 && attempt == 1) {
          val dateHdr = resp.header("Date")
          if (!dateHdr.isNullOrBlank() && adjustClockSkewFromDateHeader(dateHdr)) {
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

  private suspend fun synthesizeAllChunks(
      text: String,
      voiceShortName: String,
      ratePercent: Int,
  ): ByteArray {
    val chunks = splitIntoSpeechChunks(text, MAX_CHUNK_CHARS)
    val merged = ByteArrayOutputStream()
    for (chunk in chunks) {
      val part = synthesizeChunkWithRetry(chunk, voiceShortName, ratePercent)
      merged.write(part)
    }
    return merged.toByteArray()
  }

  private suspend fun synthesizeChunkWithRetry(
      chunk: String,
      voiceShortName: String,
      ratePercent: Int,
  ): ByteArray {
    return try {
      synthesizeSingleChunk(chunk, voiceShortName, ratePercent)
    } catch (e: EdgeClockSkewException) {
      if (e.dateHeader != null && adjustClockSkewFromDateHeader(e.dateHeader)) {
        synthesizeSingleChunk(chunk, voiceShortName, ratePercent)
      } else {
        throw e
      }
    }
  }

  private suspend fun synthesizeSingleChunk(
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
            .header("Accept-Encoding", "gzip, deflate, br")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=${generateMuid()};")
            .build()

    val deferred = CompletableDeferred<ByteArray>()
    val audioBuffer = ByteArrayOutputStream()
    val finished = AtomicBoolean(false)

    val ws =
        httpClient.newWebSocket(
            req,
            object : WebSocketListener() {
              override fun onOpen(webSocket: WebSocket, response: Response) {
                val ts = jsDateTimestamp()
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
                            "Microsoft Edge TTS rejected handshake (HTTP 403)",
                            response.header("Date"),
                        ),
                    )
                  } else {
                    val code = response?.code?.let { " (HTTP $it)" }.orEmpty()
                    deferred.completeExceptionally(
                        IOException("Edge TTS connection failed$code: ${t.message ?: "unknown"}", t),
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
                        IOException("Edge TTS closed without audio ($code: $reason)"),
                    )
                  }
                }
              }
            },
        )
    activeWebSocket = ws

    return try {
      withTimeout(25_000L) { deferred.await() }
    } finally {
      if (activeWebSocket === ws) activeWebSocket = null
      runCatching { ws.close(1000, "finished") }
    }
  }

  private fun playMp3Bytes(messageId: String, mp3Bytes: ByteArray) {
    releaseMediaPlayer()
    val tmpFile = File(appContext.cacheDir, "opencodex_tts_${System.currentTimeMillis()}.mp3")
    // Clean up older temp mp3 files so cache never grows unbounded
    appContext.cacheDir
        .listFiles { f -> f.name.startsWith("opencodex_tts_") && f.name.endsWith(".mp3") }
        ?.forEach { old -> runCatching { old.delete() } }

    try {
      tmpFile.writeBytes(mp3Bytes)
      val player =
          MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            setDataSource(tmpFile.absolutePath)
            setOnPreparedListener { mp ->
              _state.value =
                  TtsPlaybackState(
                      speakingMessageId = messageId,
                      loadingMessageId = null,
                      usingOfflineFallback = false,
                  )
              mp.start()
            }
            setOnCompletionListener {
              releaseMediaPlayer()
              runCatching { tmpFile.delete() }
              _state.update {
                if (it.speakingMessageId == messageId) TtsPlaybackState() else it
              }
            }
            setOnErrorListener { _, what, extra ->
              Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
              releaseMediaPlayer()
              runCatching { tmpFile.delete() }
              _state.value = TtsPlaybackState()
              onNotice("Could not play neural voice audio", true)
              true
            }
            prepareAsync()
          }
      mediaPlayer = player
    } catch (e: Exception) {
      Log.e(TAG, "Failed to start MediaPlayer", e)
      runCatching { tmpFile.delete() }
      _state.value = TtsPlaybackState()
      onNotice("Audio playback failed: ${e.message ?: "unknown"}", true)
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
      messageId: String,
      text: String,
      voiceShortName: String,
      ratePercent: Int,
      reason: String,
  ) {
    Log.i(TAG, "Falling back to Android system TTS ($reason)")
    onNotice("Microsoft Neural TTS unreachable ($reason) — using device voice", false)

    val speechRate = (1.0f + ratePercent / 100f).coerceIn(0.6f, 1.8f)
    val locale = parseLocaleFromVoiceShortName(voiceShortName)

    fun speakNow(tts: TextToSpeech) {
      tts.language = locale
      tts.setSpeechRate(speechRate)
      tts.setOnUtteranceProgressListener(
          object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
              _state.value =
                  TtsPlaybackState(
                      speakingMessageId = messageId,
                      loadingMessageId = null,
                      usingOfflineFallback = true,
                  )
            }

            override fun onDone(utteranceId: String?) {
              _state.update {
                if (it.speakingMessageId == messageId) TtsPlaybackState() else it
              }
            }

            @Deprecated("Deprecated in Android API")
            override fun onError(utteranceId: String?) {
              _state.value = TtsPlaybackState()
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
    created =
        TextToSpeech(appContext) { status ->
          if (status == TextToSpeech.SUCCESS) {
            systemTtsReady = true
            created?.let { speakNow(it) }
          } else {
            _state.value = TtsPlaybackState()
            onNotice("Device TTS engine is unavailable", true)
          }
        }
    systemTts = created
  }

  private fun currentAdjustedEpochSeconds(): Double =
      System.currentTimeMillis() / 1000.0 + clockSkewSeconds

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

  companion object {
    private const val TAG = "OpencodeXEdgeTts"
    const val DEFAULT_VOICE = "en-US-AndrewMultilingualNeural"

    const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val CHROMIUM_MAJOR_VERSION = "143"
    private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
    const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
    private const val EDGE_ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
    private const val EDGE_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36 Edg/$CHROMIUM_MAJOR_VERSION.0.0.0"
    private const val SEC_CH_UA =
        "\" Not;A Brand\";v=\"99\", \"Microsoft Edge\";v=\"$CHROMIUM_MAJOR_VERSION\", \"Chromium\";v=\"$CHROMIUM_MAJOR_VERSION\""

    private const val VOICES_LIST_URL =
        "https://speech.platform.bing.com/consumer/speech/synthesize/readaloud/voices/list?trustedclienttoken=$TRUSTED_CLIENT_TOKEN"
    private const val WSS_BASE_URL =
        "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
    private const val WIN_EPOCH_SECONDS = 11644473600.0
    private const val S_TO_NS_TICKS = 10_000_000.0 // 100ns intervals per second
    private const val MAX_CHUNK_CHARS = 1500
    private const val VOICES_CACHE_FILENAME = "edge_tts_voices_v1.json"

    /**
     * Generates Microsoft Edge's `Sec-MS-GEC` SHA-256 DRM token:
     * Unix epoch seconds -> Windows FILETIME -> floored to 5-min window ->
     * 100ns ticks integer + TrustedClientToken -> SHA-256 uppercase hex.
     */
    fun generateSecMsGec(epochSeconds: Double): String {
      var ticks = epochSeconds + WIN_EPOCH_SECONDS
      ticks -= ticks % 300.0
      val ticks100Ns = (ticks * S_TO_NS_TICKS).toLong()
      val strToHash = "${ticks100Ns}$TRUSTED_CLIENT_TOKEN"
      val digest =
          MessageDigest.getInstance("SHA-256")
              .digest(strToHash.toByteArray(StandardCharsets.US_ASCII))
      val sb = StringBuilder(digest.size * 2)
      for (b in digest) {
        sb.append(String.format(Locale.US, "%02X", b))
      }
      return sb.toString()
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

    fun jsDateTimestamp(): String {
      val fmt =
          SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
          }
      return fmt.format(Date())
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
      val ssml =
          "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
              "<voice name='${xmlEscape(voiceShortName)}'>" +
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
      return if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale.US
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
