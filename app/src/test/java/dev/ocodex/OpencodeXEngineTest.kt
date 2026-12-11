package dev.ocodex

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.Color
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.engine.ByoakDirectConfig
import dev.ocodex.engine.ByoakHarnessLogger
import dev.ocodex.engine.EngineSnapshot
import dev.ocodex.engine.EngineState
import dev.ocodex.engine.LocalNetworkProxy
import dev.ocodex.engine.LogLevel
import dev.ocodex.engine.OpenCodeEngineManager
import dev.ocodex.engine.ProviderConfig
import dev.ocodex.engine.RuntimeConfigStore
import dev.ocodex.engine.RuntimeEnvironment
import dev.ocodex.engine.RuntimeSetupManager
import dev.ocodex.engine.SetupSnapshot
import dev.ocodex.engine.TermuxBootstrapManager
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.ConnectionIndicatorState
import dev.ocodex.ui.chat.colorFor
import dev.ocodex.ui.chat.resolveConnectionIndicator
import dev.ocodex.ui.theme.AmoledOpencodePalette
import dev.ocodex.ui.theme.DarkAccent
import dev.ocodex.ui.theme.DarkBg
import dev.ocodex.ui.theme.DarkOpencodePalette
import dev.ocodex.ui.theme.LightOpencodePalette
import dev.ocodex.ui.theme.StudioEmeraldPalette
import dev.ocodex.ui.theme.resolveOpencodePalette
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpencodeXEngineTest {

  @After
  fun tearDown() {
    LocalNetworkProxy.stop()
  }

  @Test
  fun `exact 10-byte package relocation patches ELF and script bytes without shifting length`() {
    assertEquals(10, TermuxBootstrapManager.SOURCE_PKG.length)
    assertEquals(10, TermuxBootstrapManager.TARGET_PKG.length)
    assertEquals("dev.ocodex", TermuxBootstrapManager.TARGET_PKG)

    val original = "ELF\u0000/data/data/com.termux/files/usr/lib/libssl.so\u0000/data/data/com.termux/files/home"
    val bytes = original.toByteArray(StandardCharsets.US_ASCII)
    val beforeLen = bytes.size

    val patches = TermuxBootstrapManager.patchBytesInPlace(bytes)
    assertEquals(2, patches)
    assertEquals(beforeLen, bytes.size)
    val patched = String(bytes, StandardCharsets.US_ASCII)
    assertFalse(patched.contains("com.termux"))
    assertTrue(patched.contains("/data/data/dev.ocodex/files/usr/lib/libssl.so"))
    assertTrue(patched.contains("/data/data/dev.ocodex/files/home"))
  }

  @Test
  fun `bootstrap extractor patches files in memory and builds symlinks from SYMLINKS txt`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val testUsr = File(ctx.cacheDir, "test-bootstrap-usr").apply {
      deleteRecursively()
      mkdirs()
    }

    val zipBytes = ByteArrayOutputStream().apply {
      ZipOutputStream(this).use { zos ->
        zos.putNextEntry(ZipEntry("bin/hello"))
        zos.write("#!/data/data/com.termux/files/usr/bin/sh\necho ok\n".toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()

        zos.putNextEntry(ZipEntry("etc/motd"))
        zos.write("Welcome to /data/data/com.termux/files/usr\n".toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()

        zos.putNextEntry(ZipEntry("SYMLINKS.txt"))
        zos.write("hello←bin/hi\n".toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
      }
    }.toByteArray()

    val stats =
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
          TermuxBootstrapManager.extractAndPatchBootstrap(zis, testUsr)
        }

    assertEquals(2, stats.filesExtracted)
    assertEquals(2, stats.bytePatchesApplied)
    assertEquals(1, stats.symlinksCreated)

    val helloContent = File(testUsr, "bin/hello").readText(StandardCharsets.UTF_8)
    assertTrue(helloContent.contains("/data/data/dev.ocodex/files/usr/bin/sh"))
    assertFalse(helloContent.contains("com.termux"))
    assertTrue(File(testUsr, "etc/resolv.conf").isFile)
    testUsr.deleteRecursively()
  }

  @Test
  fun `installAptAndDpkgHooks creates patch-prefix, apt conf hook, and dpkg wrapper`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val testRoot = File(ctx.cacheDir, "test-hooks-root").apply {
      deleteRecursively()
      mkdirs()
    }
    val usr = File(testRoot, "usr").apply { mkdirs() }
    val home = File(testRoot, "home").apply { mkdirs() }
    val binDir = File(usr, "bin").apply { mkdirs() }
    val fakeDpkg = File(binDir, "dpkg").apply { writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())) }
    val fakeBridge = File(testRoot, "libbridge.so").apply { writeText("fake-bridge") }

    TermuxBootstrapManager.installAptAndDpkgHooks(usr, home, fakeBridge)

    // v4.5.3 (P0-1): the source package is stored as the split shell literal
    // `"com.""termux"` so the raw 10 bytes never appear in the script — a
    // stray patch-prefix pass can no longer rewrite the hook into a no-op.
    val patchPrefix = File(binDir, "patch-prefix").readText()
    assertTrue(patchPrefix.contains("patch-prefix --from=\"com.\"\"termux\" --to=\"dev.ocodex\""))
    assertFalse(patchPrefix.contains("--from=\"com.termux\""))
    assertTrue(File(usr, "libexec/ocodex/relocate-debs").readText().contains("relocate-debs --apt"))
    assertTrue(File(usr, "etc/apt/apt.conf.d/99-ocodex-relocate").readText().contains("DPkg::Pre-Install-Pkgs"))
    assertTrue(File(binDir, "dpkg.real").isFile)
    assertTrue(fakeDpkg.readText().contains("OCODEX_DPKG_WRAPPER"))
    // v4.5.4 (P0-1 regression guard): the 4.5.3 build generated
    // `exec ".../dpkg.real" "$@""` — one extra quote, which made `sh -n` fail
    // and broke EVERY apt install after every engine restart. Pin the exact
    // last line AND verify the whole script parses when a shell is available.
    val wrapperText = fakeDpkg.readText()
    val lastLine = wrapperText.trim().lines().last()
    assertEquals("exec \"${fakeDpkg.absolutePath}.real\" \"\$@\"", lastLine)
    assertFalse("unterminated quote must never return", wrapperText.contains("\"\$@\"\""))
    val sh = runCatching { ProcessBuilder("sh", "-n", fakeDpkg.absolutePath) }.getOrNull()
    if (sh != null) {
      val syntax = sh.redirectErrorStream(true).start()
      val syntaxOut = syntax.inputStream.bufferedReader().readText()
      assertEquals(
          "generated dpkg wrapper must be valid shell syntax (sh -n): $syntaxOut",
          0,
          syntax.waitFor(),
      )
    }
    // v4.5.3 (P0-2): hooks exec the stable bridge copy inside $PREFIX, not the
    // APK native-library path that Android rewrites on every update.
    assertTrue(File(usr, "libexec/ocodex/libbridge.so").readText() == "fake-bridge")
    assertTrue(patchPrefix.contains("libexec/ocodex/libbridge.so"))
    assertFalse(patchPrefix.contains("/data/app/"))
    testRoot.deleteRecursively()
  }

  @Test
  fun `loopback DNS proxy starts on ephemeral port and stops cleanly`() {
    val port = LocalNetworkProxy.start()
    assertTrue("Expected bound port > 0", port > 0)
    assertTrue(LocalNetworkProxy.isRunning())
    assertEquals(port, LocalNetworkProxy.port())

    LocalNetworkProxy.stop()
    assertFalse(LocalNetworkProxy.isRunning())
    assertEquals(0, LocalNetworkProxy.port())
  }

  @Test
  fun `runtime config store persists provider keys and workspace path`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val store = RuntimeConfigStore(ctx)
    val expected =
        ProviderConfig(
            anthropicApiKey = "sk-ant-test",
            openAiApiKey = "sk-openai-test",
            geminiApiKey = "AIza-test",
            openRouterApiKey = "sk-or-test",
            remoteServerUrl = "http://192.168.1.10:4096",
            activeWorkspacePath = "/tmp/ws",
        )
    store.save(expected)
    assertEquals(expected, store.load())
  }

  @Test
  fun `runtime config store persists theme mode and setup completion state`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val store = RuntimeConfigStore(ctx)
    store.resetAll()

    assertEquals(AppThemeMode.DARK, store.load().themeMode)
    assertFalse(store.load().setupCompleted)

    store.setThemeMode(AppThemeMode.LIGHT)
    store.markSetupCompleted(true)
    val updated = store.load()
    assertEquals(AppThemeMode.LIGHT, updated.themeMode)
    assertTrue(updated.setupCompleted)
    assertTrue(updated.setupCompletedAtMs > 0L)

    store.markSetupCompleted(false)
    assertFalse(store.load().setupCompleted)
  }

  @Test
  fun `runtime setup manager syncInitialState reports unbundled robolectric runtime honestly`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val store = RuntimeConfigStore(ctx)
    store.resetAll()

    RuntimeSetupManager.syncInitialState(ctx)
    val snap = RuntimeSetupManager.snapshot.value
    assertFalse(snap.isRunning)
    assertFalse(snap.isCompleted)
    assertTrue(snap.needsBundledApk)
    // 6 steps since v4.1.1: verify bridge, bootstrap, apt hooks, OpenCode .deb,
    // opencode-pty process daemon, boot engine.
    assertEquals(6, snap.steps.size)
  }

  @Test
  fun `runtime environment validates opencode json before saving`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val invalid = RuntimeEnvironment.writeOpenCodeConfigText(ctx, "{not-valid-json")
    assertTrue(invalid.isFailure)

    val valid = RuntimeEnvironment.writeOpenCodeConfigText(ctx, """{"autoupdate":false}""")
    assertTrue(valid.isSuccess)
    assertTrue(RuntimeEnvironment.readOpenCodeConfigText(ctx).contains("autoupdate"))
  }

  @Test
  fun `default theme is Max AI dark gray and white and all five theme modes persist cleanly`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val store = RuntimeConfigStore(ctx)
    store.resetAll()

    assertEquals(AppThemeMode.DARK, store.load().themeMode)
    val defaultPalette = resolveOpencodePalette(AppThemeMode.DARK, systemDark = false)
    assertEquals(DarkOpencodePalette, defaultPalette)
    assertEquals(DarkBg, defaultPalette.bg)
    assertEquals(Color(0xFF141414), defaultPalette.bg)
    assertEquals(DarkAccent, defaultPalette.accent)
    assertEquals(Color(0xFFFFFFFF), defaultPalette.accent)

    assertEquals(LightOpencodePalette, resolveOpencodePalette(AppThemeMode.LIGHT, systemDark = true))
    assertEquals(AmoledOpencodePalette, resolveOpencodePalette(AppThemeMode.AMOLED, systemDark = false))
    assertEquals(StudioEmeraldPalette, resolveOpencodePalette(AppThemeMode.STUDIO, systemDark = false))
    assertEquals(DarkOpencodePalette, resolveOpencodePalette(AppThemeMode.SYSTEM, systemDark = true))
    assertEquals(LightOpencodePalette, resolveOpencodePalette(AppThemeMode.SYSTEM, systemDark = false))

    for (mode in listOf(AppThemeMode.AMOLED, AppThemeMode.STUDIO, AppThemeMode.LIGHT, AppThemeMode.SYSTEM, AppThemeMode.DARK)) {
      store.setThemeMode(mode)
      assertEquals(mode, store.load().themeMode)
    }
  }

  @Test
  fun `connection indicator maps strictly to green connected yellow connecting and red disconnected`() {
    val running = EngineState.Running(url = "http://127.0.0.1:4096", port = 4096, proxyPort = 1244, startedAtMs = 1L)
    val starting = EngineState.Starting("Booting local bridge")

    // OpenCode mode
    assertEquals(
        ConnectionIndicatorState.CONNECTED,
        resolveConnectionIndicator(ChatUiState(isServerConnected = true)).state,
    )
    assertEquals(
        ConnectionIndicatorState.CONNECTING,
        resolveConnectionIndicator(ChatUiState(isServerConnected = false, engine = EngineSnapshot(state = starting))).state,
    )
    assertEquals(
        ConnectionIndicatorState.CONNECTING,
        resolveConnectionIndicator(ChatUiState(isServerConnected = false, setup = SetupSnapshot(isRunning = true))).state,
    )
    assertEquals(
        ConnectionIndicatorState.DISCONNECTED,
        resolveConnectionIndicator(ChatUiState(isServerConnected = false, engine = EngineSnapshot(state = EngineState.Stopped))).state,
    )

    // BYOAK Harness mode
    val harnessConfig = ProviderConfig(agentMode = AgentMode.BYOAK_HARNESS)
    assertEquals(
        ConnectionIndicatorState.CONNECTED,
        resolveConnectionIndicator(ChatUiState(providerConfig = harnessConfig, engine = EngineSnapshot(state = running, bridgeOnly = true))).state,
    )
    assertEquals(
        ConnectionIndicatorState.CONNECTING,
        resolveConnectionIndicator(ChatUiState(providerConfig = harnessConfig, engine = EngineSnapshot(state = starting))).state,
    )
    assertEquals(
        ConnectionIndicatorState.DISCONNECTED,
        resolveConnectionIndicator(ChatUiState(providerConfig = harnessConfig, engine = EngineSnapshot(state = EngineState.Stopped))).state,
    )

    // BYOAK Direct mode
    val directConfig = ProviderConfig(agentMode = AgentMode.BYOAK_DIRECT)
    val directEndpoint = ByoakDirectConfig("openai", "OpenAI", "https://api.openai.com/v1", "sk-test", "gpt-4o")
    assertEquals(
        ConnectionIndicatorState.CONNECTED,
        resolveConnectionIndicator(ChatUiState(providerConfig = directConfig, byoakConfig = directEndpoint)).state,
    )
    assertEquals(
        ConnectionIndicatorState.DISCONNECTED,
        resolveConnectionIndicator(ChatUiState(providerConfig = directConfig, byoakConfig = null)).state,
    )

    // Color mapping across traffic-light palette
    assertEquals(DarkOpencodePalette.green, ConnectionIndicatorState.CONNECTED.colorFor(DarkOpencodePalette))
    assertEquals(DarkOpencodePalette.amber, ConnectionIndicatorState.CONNECTING.colorFor(DarkOpencodePalette))
    assertEquals(DarkOpencodePalette.red, ConnectionIndicatorState.DISCONNECTED.colorFor(DarkOpencodePalette))
  }

  @Test
  fun `runtime environment isolates BYOAK API keys from OpenCode process environment`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val byoakOnlyConfig =
        ProviderConfig(
            anthropicApiKey = "sk-ant-byoak",
            openAiApiKey = "sk-openai-byoak",
            geminiApiKey = "AIza-byoak",
            openRouterApiKey = "sk-or-byoak",
            groqApiKey = "gsk-byoak",
            deepseekApiKey = "sk-ds-byoak",
            xaiApiKey = "xai-byoak",
            mistralApiKey = "mistral-byoak",
            togetherApiKey = "together-byoak",
        )

    val env = RuntimeEnvironment.prepareEnvironment(ctx, proxyPort = 0, config = byoakOnlyConfig)
    val forbiddenEnvKeys =
        listOf(
            "ANTHROPIC_API_KEY",
            "OPENAI_API_KEY",
            "GEMINI_API_KEY",
            "GOOGLE_GENERATIVE_AI_API_KEY",
            "OPENROUTER_API_KEY",
            "GROQ_API_KEY",
            "DEEPSEEK_API_KEY",
            "XAI_API_KEY",
            "MISTRAL_API_KEY",
            "TOGETHER_API_KEY",
        )
    for (key in forbiddenEnvKeys) {
      assertFalse("Expected $key NOT to leak into OpenCode env", env.containsKey(key))
    }
    assertTrue(env.containsKey("PREFIX"))
    assertTrue(env.containsKey("HOME"))
  }

  @Test
  fun `byoak harness logger records, formats, bounds, and clears logs independently from OpenCode logs`() {
    ByoakHarnessLogger.clear()
    OpenCodeEngineManager.clearLogs()

    ByoakHarnessLogger.info("Harness run started")
    ByoakHarnessLogger.warn("Key #1 hit 429; rotated to Key #2")
    ByoakHarnessLogger.error("HTTP 401 unauthorized")
    ByoakHarnessLogger.stdout("tool:read_file -> ok")
    ByoakHarnessLogger.info("   ")

    val entries = ByoakHarnessLogger.logs.value
    assertEquals(4, entries.size)
    assertEquals(LogLevel.INFO, entries[0].level)
    assertEquals(LogLevel.WARN, entries[1].level)
    assertEquals(LogLevel.ERROR, entries[2].level)
    assertEquals(LogLevel.STDOUT, entries[3].level)
    assertTrue(OpenCodeEngineManager.snapshot.value.logs.isEmpty())

    val formatted = ByoakHarnessLogger.formatAll()
    assertTrue(formatted.contains("[INFO] Harness run started"))
    assertTrue(formatted.contains("[WARN] Key #1 hit 429; rotated to Key #2"))
    assertTrue(formatted.contains("[ERROR] HTTP 401 unauthorized"))
    assertTrue(formatted.contains("[STDOUT] tool:read_file -> ok"))

    // Verify rolling buffer cap (300 entries)
    repeat(320) { idx -> ByoakHarnessLogger.info("event-$idx") }
    assertEquals(300, ByoakHarnessLogger.logs.value.size)
    assertEquals("event-319", ByoakHarnessLogger.logs.value.last().message)

    ByoakHarnessLogger.clear()
    assertTrue(ByoakHarnessLogger.logs.value.isEmpty())
    assertEquals("(no BYOAK harness logs)", ByoakHarnessLogger.formatAll())
  }
}
