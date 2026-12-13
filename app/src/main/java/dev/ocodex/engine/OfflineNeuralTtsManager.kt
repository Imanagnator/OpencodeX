package dev.ocodex.engine

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class OfflineNeuralVoice(
    val id: String,
    val displayName: String,
    val locale: String,
    val languageLabel: String,
    val gender: String,
    val archiveName: String,
    val extractedDirName: String,
    val onnxFileName: String,
    val sizeMb: Int,
) {
  val voiceKey: String
    get() = "$OFFLINE_VOICE_PREFIX$id"

  val downloadUrl: String
    get() = "$VOICE_MODELS_BASE_URL/$archiveName"

  companion object {
    const val OFFLINE_VOICE_PREFIX = "offline:"
    const val VOICE_MODELS_BASE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"
  }
}

data class OfflineTtsCatalogState(
    val engineInstalled: Boolean = false,
    val installedVoiceIds: Set<String> = emptySet(),
    val downloadingId: String? = null,
    val downloadProgress: Float = 0f,
    val statusMessage: String = "",
    val totalDiskMb: Float = 0f,
    val hasLibCppShared: Boolean = false,
    val arm64Supported: Boolean = true,
    val lastError: String? = null,
)

/**
 * Real on-demand Native Offline Natural Neural TTS manager backed by official
 * Sherpa-ONNX (v1.13.8 Android ARM64) + Piper VITS int8 neural voice packs.
 *
 * Zero APK bloat: nothing is bundled in the APK. When the user taps Download on
 * any voice pack in Settings, this manager downloads the Sherpa-ONNX ARM64
 * runtime once (~15.7 MB) and the chosen Piper VITS neural voice (~20 MB),
 * unpacks them safely via `libbridge.so extract-tbz2`, and synthesizes natural
 * neural `.wav` audio 100% locally on-device with zero internet usage.
 */
class OfflineNeuralTtsManager(context: Context) {
  private val appContext = context.applicationContext
  private val installMutex = Mutex()
  @Volatile private var activeSynthProcess: Process? = null

  private val httpClient: OkHttpClient =
      OkHttpClient.Builder()
          .connectTimeout(20, TimeUnit.SECONDS)
          .readTimeout(60, TimeUnit.SECONDS)
          .writeTimeout(20, TimeUnit.SECONDS)
          .followRedirects(true)
          .followSslRedirects(true)
          .build()

  private val baseDir = File(appContext.filesDir, "offline_tts")
  private val engineRootDir = File(baseDir, "engine")
  private val voicesRootDir = File(baseDir, "voices")
  private val tmpDir = File(baseDir, "tmp")

  private val engineDir = File(engineRootDir, ENGINE_EXTRACTED_DIR)
  private val engineBin = File(engineDir, "bin/sherpa-onnx-offline-tts")
  private val engineLibDir = File(engineDir, "lib")
  private val usrLibDir = File(appContext.filesDir, "usr/lib")

  private val _state = MutableStateFlow(OfflineTtsCatalogState())
  val state: StateFlow<OfflineTtsCatalogState> = _state.asStateFlow()

  init {
    refreshState()
  }

  fun refreshState(statusMessage: String = "", lastError: String? = null) {
    val installed =
        CATALOG.filter { isVoiceInstalled(it.id) }.map { it.id }.toSet()
    val engineReady = isEngineInstalled()
    val diskBytes = computeDirBytes(baseDir)
    _state.update { cur ->
      cur.copy(
          engineInstalled = engineReady,
          installedVoiceIds = installed,
          totalDiskMb = diskBytes / (1024f * 1024f),
          hasLibCppShared = hasLibCppShared(),
          arm64Supported = isArm64Device(),
          statusMessage = if (statusMessage.isNotBlank()) statusMessage else cur.statusMessage,
          lastError = lastError,
      )
    }
  }

  fun isEngineInstalled(): Boolean =
      engineBin.isFile &&
          File(engineLibDir, "libonnxruntime.so").isFile &&
          File(engineLibDir, "libsherpa-onnx-c-api.so").isFile

  fun isVoiceInstalled(voiceId: String): Boolean {
    val cleanId = stripPrefix(voiceId)
    val voice = CATALOG.firstOrNull { it.id == cleanId } ?: return false
    val dir = File(voicesRootDir, voice.extractedDirName)
    return File(dir, voice.onnxFileName).isFile &&
        File(dir, "tokens.txt").isFile &&
        File(dir, "espeak-ng-data").isDirectory
  }

  fun hasLibCppShared(): Boolean {
    if (File(usrLibDir, "libc++_shared.so").isFile) return true
    val nativeDir = appContext.applicationInfo.nativeLibraryDir
    if (!nativeDir.isNullOrBlank() && File(nativeDir, "libc++_shared.so").isFile) return true
    return false
  }

  fun firstInstalledVoiceKey(): String? {
    if (!isEngineInstalled() || !hasLibCppShared()) return null
    val installed = CATALOG.firstOrNull { isVoiceInstalled(it.id) } ?: return null
    return installed.voiceKey
  }

  fun findVoice(voiceKeyOrId: String): OfflineNeuralVoice? {
    val cleanId = stripPrefix(voiceKeyOrId)
    return CATALOG.firstOrNull { it.id == cleanId }
  }

  suspend fun downloadAndInstallVoice(voiceId: String): Result<OfflineNeuralVoice> =
      withContext(Dispatchers.IO) {
        val cleanId = stripPrefix(voiceId)
        val voice =
            CATALOG.firstOrNull { it.id == cleanId }
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Unknown offline voice: $voiceId")
                )

        if (!isArm64Device()) {
          val msg = "Offline Sherpa-ONNX neural engine requires a 64-bit ARM64 Android device."
          _state.update { it.copy(lastError = msg, statusMessage = msg) }
          return@withContext Result.failure(UnsupportedOperationException(msg))
        }

        val bridgeBin = File(appContext.applicationInfo.nativeLibraryDir, "libbridge.so")
        if (!bridgeBin.isFile) {
          val msg = "Native extractor (libbridge.so) not found in app library directory."
          _state.update { it.copy(lastError = msg, statusMessage = msg) }
          return@withContext Result.failure(IOException(msg))
        }

        installMutex.withLock {
          try {
            tmpDir.mkdirs()
            engineRootDir.mkdirs()
            voicesRootDir.mkdirs()

            val needEngine = !isEngineInstalled()
            _state.update {
              it.copy(
                  downloadingId = voice.id,
                  downloadProgress = 0.02f,
                  statusMessage =
                      if (needEngine) "Downloading Sherpa-ONNX engine (~15.7 MB)..."
                      else "Downloading ${voice.displayName} (~${voice.sizeMb} MB)...",
                  lastError = null,
              )
            }

            if (needEngine) {
              val engineArchive = File(tmpDir, "sherpa-onnx-engine.tar.bz2")
              try {
                downloadFileWithProgress(
                    url = ENGINE_RELEASE_URL,
                    dest = engineArchive,
                    progressStart = 0.02f,
                    progressEnd = 0.40f,
                    label = "Downloading Sherpa-ONNX engine",
                )
                _state.update {
                  it.copy(
                      downloadProgress = 0.44f,
                      statusMessage = "Extracting Sherpa-ONNX neural runtime...",
                  )
                }
                extractTarBz2(bridgeBin, engineArchive, engineRootDir)
                engineBin.setExecutable(true, false)
                engineLibDir.listFiles()?.forEach { f ->
                  if (f.isFile) {
                    f.setReadable(true, false)
                    f.setExecutable(true, false)
                  }
                }
                if (!isEngineInstalled()) {
                  throw IOException(
                      "Sherpa-ONNX engine archive extracted, but expected binary/libraries are missing."
                  )
                }
              } finally {
                engineArchive.delete()
              }
            }

            if (!isVoiceInstalled(voice.id)) {
              val voiceArchive = File(tmpDir, voice.archiveName)
              val dlStart = if (needEngine) 0.48f else 0.04f
              val dlEnd = 0.88f
              try {
                downloadFileWithProgress(
                    url = voice.downloadUrl,
                    dest = voiceArchive,
                    progressStart = dlStart,
                    progressEnd = dlEnd,
                    label = "Downloading ${voice.displayName}",
                )
                _state.update {
                  it.copy(
                      downloadProgress = 0.92f,
                      statusMessage = "Extracting ${voice.displayName} neural voice...",
                  )
                }
                extractTarBz2(bridgeBin, voiceArchive, voicesRootDir)
                if (!isVoiceInstalled(voice.id)) {
                  throw IOException(
                      "Voice archive extracted, but ${voice.onnxFileName} or espeak-ng-data was not found."
                  )
                }
              } finally {
                voiceArchive.delete()
              }
            }

            _state.update {
              it.copy(
                  downloadingId = null,
                  downloadProgress = 1f,
                  statusMessage = "${voice.displayName} (${voice.languageLabel}) ready offline",
                  lastError = null,
              )
            }
            refreshState(
                statusMessage = "${voice.displayName} (${voice.languageLabel}) ready offline",
                lastError = null,
            )
            Result.success(voice)
          } catch (ce: CancellationException) {
            _state.update {
              it.copy(downloadingId = null, downloadProgress = 0f, statusMessage = "Download cancelled")
            }
            throw ce
          } catch (t: Throwable) {
            Log.e(TAG, "Offline neural voice install failed for ${voice.id}", t)
            val errMsg = t.message?.take(200) ?: t.javaClass.simpleName
            _state.update {
              it.copy(
                  downloadingId = null,
                  downloadProgress = 0f,
                  statusMessage = "Download failed: $errMsg",
                  lastError = errMsg,
              )
            }
            refreshState(lastError = errMsg)
            Result.failure(t)
          }
        }
      }

  suspend fun deleteVoice(voiceId: String): Boolean =
      withContext(Dispatchers.IO) {
        val cleanId = stripPrefix(voiceId)
        val voice = CATALOG.firstOrNull { it.id == cleanId } ?: return@withContext false
        installMutex.withLock {
          val dir = File(voicesRootDir, voice.extractedDirName)
          val ok = !dir.exists() || dir.deleteRecursively()
          refreshState(
              statusMessage =
                  if (ok) "Removed offline voice ${voice.displayName}" else "Failed to remove ${voice.displayName}",
              lastError = null,
          )
          ok
        }
      }

  suspend fun deleteEngineAndAllVoices() =
      withContext(Dispatchers.IO) {
        installMutex.withLock {
          stopActiveSynthesis()
          baseDir.deleteRecursively()
          refreshState(statusMessage = "Cleared offline neural TTS storage", lastError = null)
        }
      }

  fun stopActiveSynthesis() {
    runCatching { activeSynthProcess?.destroyForcibly() }
    activeSynthProcess = null
  }

  /**
   * Synthesizes `text` using the installed Piper VITS ONNX voice pack and
   * returns the generated `.wav` file inside `cacheDir`.
   */
  suspend fun synthesizeToWav(
      text: String,
      voiceKeyOrId: String,
      ratePercent: Int = 0,
  ): File =
      withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
          throw IOException("Empty text for offline neural TTS")
        }
        val cleanId = stripPrefix(voiceKeyOrId)
        val voice =
            CATALOG.firstOrNull { it.id == cleanId }
                ?: throw IOException("Offline neural voice '$cleanId' is not in catalog")

        if (!isEngineInstalled()) {
          throw IOException(
              "Offline neural engine is not downloaded yet. Download a voice in Settings → Voice."
          )
        }
        if (!isVoiceInstalled(voice.id)) {
          throw IOException(
              "Offline voice '${voice.displayName}' is not downloaded yet."
          )
        }
        if (!hasLibCppShared()) {
          throw IOException(
              "Base runtime library (libc++_shared.so) is missing. Run Runtime Setup once to enable native offline voices."
          )
        }

        val voiceDir = File(voicesRootDir, voice.extractedDirName)
        val onnxFile = File(voiceDir, voice.onnxFileName)
        val tokensFile = File(voiceDir, "tokens.txt")
        val dataDir = File(voiceDir, "espeak-ng-data")
        val lengthScale = computeLengthScale(ratePercent)

        val outWav = File(appContext.cacheDir, "offline_tts_${UUID.randomUUID()}.wav")
        val args =
            listOf(
                engineBin.absolutePath,
                "--vits-model=${onnxFile.absolutePath}",
                "--vits-tokens=${tokensFile.absolutePath}",
                "--vits-data-dir=${dataDir.absolutePath}",
                "--vits-length-scale=${String.format(Locale.US, "%.2f", lengthScale)}",
                "--num-threads=2",
                "--output-filename=${outWav.absolutePath}",
                cleanText,
            )

        val pb = ProcessBuilder(args)
        pb.redirectErrorStream(true)
        val ldPaths =
            buildList {
              add(engineLibDir.absolutePath)
              if (usrLibDir.isDirectory) add(usrLibDir.absolutePath)
              val nativeDir = appContext.applicationInfo.nativeLibraryDir
              if (!nativeDir.isNullOrBlank()) add(nativeDir)
            }.joinToString(":")
        pb.environment()["LD_LIBRARY_PATH"] = ldPaths

        val proc = pb.start()
        activeSynthProcess = proc
        val outputBuf = StringBuilder()
        val readerThread =
            Thread {
                  runCatching {
                    proc.inputStream.bufferedReader().useLines { lines ->
                      lines.forEach { ln ->
                        if (outputBuf.length < 1500) {
                          outputBuf.append(ln).append('\n')
                        }
                      }
                    }
                  }
                }
                .apply { isDaemon = true; start() }

        try {
          val finished = proc.waitFor(SYNTH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          currentCoroutineContext().ensureActive()
          if (!finished) {
            proc.destroyForcibly()
            outWav.delete()
            throw IOException("Offline neural synthesis timed out after ${SYNTH_TIMEOUT_SECONDS}s")
          }
          readerThread.join(1000L)
          val exitCode = proc.exitValue()
          if (exitCode != 0 || !outWav.isFile || outWav.length() <= 44L) {
            outWav.delete()
            val detail = outputBuf.toString().trim().take(240)
            throw IOException(
                "Offline neural TTS exited $exitCode${if (detail.isNotBlank()) ": $detail" else ""}"
            )
          }
          outWav
        } catch (ce: CancellationException) {
          proc.destroyForcibly()
          outWav.delete()
          throw ce
        } finally {
          if (activeSynthProcess === proc) {
            activeSynthProcess = null
          }
        }
      }

  private suspend fun downloadFileWithProgress(
      url: String,
      dest: File,
      progressStart: Float,
      progressEnd: Float,
      label: String,
  ) {
    val req =
        Request.Builder()
            .url(url)
            .header("User-Agent", "OpencodeX-Android/5.0.3")
            .get()
            .build()
    httpClient.newCall(req).execute().use { resp ->
      if (!resp.isSuccessful) {
        throw IOException("HTTP ${resp.code} downloading $label")
      }
      val body = resp.body ?: throw IOException("Empty response downloading $label")
      val totalBytes = body.contentLength()
      val buf = ByteArray(32 * 1024)
      var downloaded = 0L
      var lastReportMs = 0L

      FileOutputStream(dest).use { fos ->
        body.byteStream().use { ins ->
          while (true) {
            currentCoroutineContext().ensureActive()
            val read = ins.read(buf)
            if (read == -1) break
            fos.write(buf, 0, read)
            downloaded += read
            val now = System.currentTimeMillis()
            if (now - lastReportMs >= 180L) {
              lastReportMs = now
              val frac =
                  if (totalBytes > 0L) (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                  else 0.5f
              val mapped = progressStart + (progressEnd - progressStart) * frac
              val dlMb = downloaded / (1024f * 1024f)
              val msg =
                  if (totalBytes > 0L) {
                    val totMb = totalBytes / (1024f * 1024f)
                    String.format(Locale.US, "%s (%.1f / %.1f MB)", label, dlMb, totMb)
                  } else {
                    String.format(Locale.US, "%s (%.1f MB)", label, dlMb)
                  }
              _state.update { it.copy(downloadProgress = mapped, statusMessage = msg) }
            }
          }
        }
      }
      if (downloaded < 64 * 1024L) {
        throw IOException("Downloaded archive looks truncated ($downloaded bytes)")
      }
    }
  }

  private fun extractTarBz2(bridgeBin: File, srcArchive: File, dstDir: File) {
    val pb =
        ProcessBuilder(
            bridgeBin.absolutePath,
            "extract-tbz2",
            "--src",
            srcArchive.absolutePath,
            "--dst",
            dstDir.absolutePath,
        )
    pb.redirectErrorStream(true)
    val proc = pb.start()
    val out = proc.inputStream.bufferedReader().use { it.readText() }
    val done = proc.waitFor(120, TimeUnit.SECONDS)
    if (!done) {
      proc.destroyForcibly()
      throw IOException("Archive extraction timed out")
    }
    if (proc.exitValue() != 0) {
      throw IOException(
          "Archive extraction failed (exit ${proc.exitValue()}): ${out.trim().take(200)}"
      )
    }
  }

  private fun computeDirBytes(dir: File): Long {
    if (!dir.exists()) return 0L
    var sum = 0L
    dir.walkTopDown().forEach { f -> if (f.isFile) sum += f.length() }
    return sum
  }

  private fun isArm64Device(): Boolean =
      Build.SUPPORTED_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) }

  companion object {
    private const val TAG = "OfflineNeuralTts"
    private const val SYNTH_TIMEOUT_SECONDS = 35L
    const val ENGINE_RELEASE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-v1.13.8-android-aarch64-termux-shared.tar.bz2"
    const val ENGINE_EXTRACTED_DIR = "sherpa-onnx-v1.13.8-android-aarch64-termux-shared"
    const val ENGINE_SIZE_MB = 16

    fun isOfflineVoiceKey(voiceName: String): Boolean =
        voiceName.startsWith(OfflineNeuralVoice.OFFLINE_VOICE_PREFIX)

    fun stripPrefix(voiceKeyOrId: String): String =
        voiceKeyOrId.removePrefix(OfflineNeuralVoice.OFFLINE_VOICE_PREFIX).trim()

    /**
     * Converts UI rate percentage (`-50..+100`) to Sherpa-ONNX VITS `length_scale`.
     * Smaller `length_scale` speaks faster; larger speaks slower.
     */
    fun computeLengthScale(ratePercent: Int): Float {
      val speed = (1.0f + ratePercent / 100f).coerceIn(0.6f, 1.8f)
      return (1.0f / speed).coerceIn(0.55f, 1.65f)
    }

    val CATALOG: List<OfflineNeuralVoice> =
        listOf(
            OfflineNeuralVoice(
                id = "en_US-lessac-medium",
                displayName = "Lessac (Natural US)",
                locale = "en-US",
                languageLabel = "English (United States)",
                gender = "Female",
                archiveName = "vits-piper-en_US-lessac-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-en_US-lessac-medium-int8",
                onnxFileName = "en_US-lessac-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "en_US-ryan-medium",
                displayName = "Ryan (Natural US)",
                locale = "en-US",
                languageLabel = "English (United States)",
                gender = "Male",
                archiveName = "vits-piper-en_US-ryan-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-en_US-ryan-medium-int8",
                onnxFileName = "en_US-ryan-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "en_US-amy-medium",
                displayName = "Amy (Warm US)",
                locale = "en-US",
                languageLabel = "English (United States)",
                gender = "Female",
                archiveName = "vits-piper-en_US-amy-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-en_US-amy-medium-int8",
                onnxFileName = "en_US-amy-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "en_US-bryce-medium",
                displayName = "Bryce (Crisp US)",
                locale = "en-US",
                languageLabel = "English (United States)",
                gender = "Male",
                archiveName = "vits-piper-en_US-bryce-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-en_US-bryce-medium-int8",
                onnxFileName = "en_US-bryce-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "en_GB-cori-medium",
                displayName = "Cori (Natural UK)",
                locale = "en-GB",
                languageLabel = "English (United Kingdom)",
                gender = "Female",
                archiveName = "vits-piper-en_GB-cori-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-en_GB-cori-medium-int8",
                onnxFileName = "en_GB-cori-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "en_GB-alan-medium",
                displayName = "Alan (Natural UK)",
                locale = "en-GB",
                languageLabel = "English (United Kingdom)",
                gender = "Male",
                archiveName = "vits-piper-en_GB-alan-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-en_GB-alan-medium-int8",
                onnxFileName = "en_GB-alan-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "hi_IN-priyamvada-medium",
                displayName = "Priyamvada (Hindi)",
                locale = "hi-IN",
                languageLabel = "Hindi (India)",
                gender = "Female",
                archiveName = "vits-piper-hi_IN-priyamvada-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-hi_IN-priyamvada-medium-int8",
                onnxFileName = "hi_IN-priyamvada-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "hi_IN-rohan-medium",
                displayName = "Rohan (Hindi)",
                locale = "hi-IN",
                languageLabel = "Hindi (India)",
                gender = "Male",
                archiveName = "vits-piper-hi_IN-rohan-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-hi_IN-rohan-medium-int8",
                onnxFileName = "hi_IN-rohan-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "es_ES-davefx-medium",
                displayName = "DaveFX (Spanish)",
                locale = "es-ES",
                languageLabel = "Spanish (Spain)",
                gender = "Male",
                archiveName = "vits-piper-es_ES-davefx-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-es_ES-davefx-medium-int8",
                onnxFileName = "es_ES-davefx-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "fr_FR-siwis-medium",
                displayName = "Siwis (French)",
                locale = "fr-FR",
                languageLabel = "French (France)",
                gender = "Female",
                archiveName = "vits-piper-fr_FR-siwis-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-fr_FR-siwis-medium-int8",
                onnxFileName = "fr_FR-siwis-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "de_DE-thorsten-medium",
                displayName = "Thorsten (German)",
                locale = "de-DE",
                languageLabel = "German (Germany)",
                gender = "Male",
                archiveName = "vits-piper-de_DE-thorsten-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-de_DE-thorsten-medium-int8",
                onnxFileName = "de_DE-thorsten-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "pt_BR-faber-medium",
                displayName = "Faber (Portuguese)",
                locale = "pt-BR",
                languageLabel = "Portuguese (Brazil)",
                gender = "Male",
                archiveName = "vits-piper-pt_BR-faber-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-pt_BR-faber-medium-int8",
                onnxFileName = "pt_BR-faber-medium.onnx",
                sizeMb = 20,
            ),
            OfflineNeuralVoice(
                id = "ar_JO-kareem-medium",
                displayName = "Kareem (Arabic)",
                locale = "ar-JO",
                languageLabel = "Arabic (Jordan)",
                gender = "Male",
                archiveName = "vits-piper-ar_JO-kareem-medium-int8.tar.bz2",
                extractedDirName = "vits-piper-ar_JO-kareem-medium-int8",
                onnxFileName = "ar_JO-kareem-medium.onnx",
                sizeMb = 20,
            ),
        )
  }
}
