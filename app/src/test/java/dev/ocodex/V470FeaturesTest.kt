package dev.ocodex

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.ocodex.engine.AgentClockItem
import dev.ocodex.engine.AgentClockScheduler
import dev.ocodex.engine.AgentClockStatus
import dev.ocodex.engine.AgentClockStore
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AgentSleepMode
import dev.ocodex.engine.RuntimeConfigStore
import dev.ocodex.engine.RuntimeEnvironment
import dev.ocodex.engine.TermuxBootstrapManager
import dev.ocodex.engine.WorkspaceExporter
import dev.ocodex.opencode.BridgeWorkspaceClient
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class V470FeaturesTest {

  private lateinit var ctx: Context
  private lateinit var homeWorkspace: File
  private lateinit var exportOutDir: File

  @Before
  fun setUp() {
    ctx = ApplicationProvider.getApplicationContext()
    homeWorkspace = File(RuntimeEnvironment.defaultWorkspaceDir(ctx), "v470-test-ws").apply {
      deleteRecursively()
      mkdirs()
    }
    exportOutDir = File(ctx.cacheDir, "v470-exports").apply {
      deleteRecursively()
      mkdirs()
    }
    RuntimeConfigStore(ctx).resetAll()
    AgentClockStore(ctx).saveAll(emptyList())
  }

  @After
  fun tearDown() {
    homeWorkspace.deleteRecursively()
    exportOutDir.deleteRecursively()
  }

  // ── 1. Workspace Downloads (single file + ZIP + jail safety) ──────────────

  @Test
  fun `workspace exporter names and mime types handle files and folders`() {
    assertEquals("my-app.zip", WorkspaceExporter.suggestedExportName("/a/b/my-app", isDir = true))
    assertEquals("report.pdf", WorkspaceExporter.suggestedExportName("/a/b/report.pdf", isDir = false))
    assertEquals("application/zip", WorkspaceExporter.mimeTypeFor("/a/b/my-app", isDir = true))
    assertEquals("application/pdf", WorkspaceExporter.mimeTypeFor("/a/b/report.pdf", isDir = false))
    assertEquals("text/plain", WorkspaceExporter.mimeTypeFor("/a/b/Main.kt", isDir = false))
  }

  @Test
  fun `workspace exporter copies binary file through SAF uri without bridge`() {
    runBlocking {
      val srcFile = File(homeWorkspace, "artifact.bin")
      val expectedBytes = byteArrayOf(0x00, 0x01, 0x7F, -128, 0x42, 0x55, 0x0A)
      srcFile.writeBytes(expectedBytes)

      val destFile = File(exportOutDir, "artifact.bin")
      val bridge = BridgeWorkspaceClient(baseUrlProvider = { "http://127.0.0.1:1244" })
      val res =
          WorkspaceExporter.exportToUri(
              context = ctx,
              bridgeClient = bridge,
              useBridge = false,
              sourcePath = srcFile.absolutePath,
              isDir = false,
              destUri = Uri.fromFile(destFile),
          )

      assertTrue("Expected export success, got ${res.exceptionOrNull()}", res.isSuccess)
      assertEquals(expectedBytes.size.toLong(), res.getOrThrow())
      assertArrayEquals(expectedBytes, destFile.readBytes())
    }
  }

  @Test
  fun `workspace exporter zips folder skipping git and node_modules and symlinks`() {
    runBlocking {
      File(homeWorkspace, "README.md").writeText("# Hello v4.7.0\n")
      File(homeWorkspace, "src").apply { mkdirs() }
      File(homeWorkspace, "src/Main.kt").writeText("fun main() = println(\"ok\")\n")
      // Junk dirs skipped by default
      File(homeWorkspace, ".git").apply { mkdirs(); File(this, "config").writeText("[core]") }
      File(homeWorkspace, "node_modules/pkg").apply { mkdirs(); File(this, "index.js").writeText("x") }
      // Symlink pointing outside the workspace must be skipped
      val outsideSecret = File(ctx.cacheDir, "outside-secret.txt").apply { writeText("do-not-leak") }
      runCatching {
        Files.createSymbolicLink(File(homeWorkspace, "escape-link.txt").toPath(), outsideSecret.toPath())
      }

      val zipOut = File(exportOutDir, "workspace.zip")
      val bridge = BridgeWorkspaceClient(baseUrlProvider = { "http://127.0.0.1:1244" })
      val res =
          WorkspaceExporter.exportToUri(
              context = ctx,
              bridgeClient = bridge,
              useBridge = false,
              sourcePath = homeWorkspace.absolutePath,
              isDir = true,
              destUri = Uri.fromFile(zipOut),
              includeJunk = false,
          )

      assertTrue("ZIP export should succeed: ${res.exceptionOrNull()}", res.isSuccess)
      ZipFile(zipOut).use { zf ->
        val names = zf.entries().toList().map { it.name }.toSet()
        assertTrue("README.md missing: $names", "README.md" in names)
        assertTrue("src/Main.kt missing: $names", "src/Main.kt" in names)
        assertFalse(".git must be skipped: $names", names.any { it.startsWith(".git/") })
        assertFalse("node_modules must be skipped: $names", names.any { it.startsWith("node_modules/") })
        assertFalse("symlink must be skipped: $names", "escape-link.txt" in names)
      }
      outsideSecret.delete()
    }
  }

  @Test
  fun `workspace exporter rejects paths outside app private home`() {
    runBlocking {
      val outside = File(ctx.cacheDir, "outside.txt").apply { writeText("nope") }
      val dest = File(exportOutDir, "out.txt")
      val bridge = BridgeWorkspaceClient(baseUrlProvider = { "http://127.0.0.1:1244" })

      val res =
          WorkspaceExporter.exportToUri(
              context = ctx,
              bridgeClient = bridge,
              useBridge = false,
              sourcePath = outside.absolutePath,
              isDir = false,
              destUri = Uri.fromFile(dest),
          )

      assertTrue("Outside-jail path must fail", res.isFailure)
      outside.delete()
    }
  }

  // ── 2. Agent Clock Store persistence & job matching ───────────────────────

  @Test
  fun `agent clock store round trips items matches job id and clears only history`() {
    val store = AgentClockStore(ctx)
    val now = System.currentTimeMillis()
    val deepItem =
        AgentClockItem(
            id = "clk_deep_1",
            label = "Check CI",
            prompt = "Check GitHub Actions status and report",
            triggerAtMs = now + 600_000L,
            createdAtMs = now,
            sleepMode = AgentSleepMode.DEEP_SLEEP,
            targetAgentMode = AgentMode.OPENCODE,
            workspacePath = homeWorkspace.absolutePath,
            chainDepth = 1,
            status = AgentClockStatus.SCHEDULED,
        )
    val lightItem =
        AgentClockItem(
            id = "clk_light_2",
            label = "Watch build",
            prompt = "Inspect build output",
            triggerAtMs = now + 300_000L,
            createdAtMs = now + 10L,
            sleepMode = AgentSleepMode.LIGHT_SLEEP,
            targetAgentMode = AgentMode.BYOAK_HARNESS,
            targetHarnessProfileId = "agent_1",
            watchJobId = "job_42",
            watchCommand = "./gradlew test",
            chainDepth = 2,
            status = AgentClockStatus.SCHEDULED,
        )
    store.upsert(deepItem)
    store.upsert(lightItem)

    val loaded = store.loadAll()
    assertEquals(2, loaded.size)
    assertEquals("clk_light_2", loaded.first().id)

    val byJob = store.findScheduledByJobId("job_42")
    assertNotNull(byJob)
    assertEquals("clk_light_2", byJob?.id)

    store.updateStatus("clk_deep_1", AgentClockStatus.COMPLETED, "CI green")
    assertEquals(AgentClockStatus.COMPLETED, store.getById("clk_deep_1")?.status)
    assertEquals("CI green", store.getById("clk_deep_1")?.lastResultSummary)

    val remaining = store.clearHistory()
    assertEquals(1, remaining.size)
    assertEquals("clk_light_2", remaining.single().id)
    assertNull(store.getById("clk_deep_1"))
  }

  // ── 3. Autonomy & Agent Clock Settings persistence + clamping ─────────────

  @Test
  fun `runtime config store persists v470 autonomy settings and clamps chain cap`() {
    val store = RuntimeConfigStore(ctx)
    val defaults = store.load()
    assertFalse("AI app close must default OFF for safety", defaults.allowAgentAppClose)
    assertTrue("Agent Clock should default ON", defaults.agentClockEnabled)
    assertEquals(3, defaults.agentClockMaxChain)
    assertTrue(defaults.agentClockAutoRunBackground)
    assertTrue(defaults.agentClockAllowFullScreen)

    store.setAllowAgentAppClose(true)
    store.setAgentClockEnabled(false)
    store.setAgentClockMaxChain(99)
    store.setAgentClockAutoRunBackground(false)
    store.setAgentClockAllowFullScreen(false)

    val updated = store.load()
    assertTrue(updated.allowAgentAppClose)
    assertFalse(updated.agentClockEnabled)
    assertEquals("Chain cap must clamp to 10", 10, updated.agentClockMaxChain)
    assertFalse(updated.agentClockAutoRunBackground)
    assertFalse(updated.agentClockAllowFullScreen)

    store.setAgentClockMaxChain(0)
    assertEquals("Chain cap must clamp to at least 1", 1, store.load().agentClockMaxChain)
  }

  // ── 4. OpenCode ocodex-ctl wrapper installation & POSIX syntax ────────────

  @Test
  fun `bootstrap hook installer writes executable ocodex-ctl wrapper`() {
    val usrDir = File(exportOutDir, "usr").apply { mkdirs() }
    val homeDir = File(exportOutDir, "home").apply { mkdirs() }
    val fakeBridge = File(exportOutDir, "libbridge.so").apply {
      writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
    }

    TermuxBootstrapManager.installAptAndDpkgHooks(usrDir, homeDir, fakeBridge)

    val ctl = File(usrDir, "bin/ocodex-ctl")
    assertTrue("ocodex-ctl must exist", ctl.exists())
    val body = ctl.readText()
    assertTrue("ocodex-ctl must invoke stable libbridge.so ctl", body.contains("libexec/ocodex/libbridge.so\" ctl \"\$@\""))

    val sh = File("/bin/sh")
    if (sh.canExecute()) {
      val proc = ProcessBuilder(sh.absolutePath, "-n", ctl.absolutePath).redirectErrorStream(true).start()
      val out = proc.inputStream.bufferedReader().readText()
      assertEquals("sh -n rejected ocodex-ctl: $out", 0, proc.waitFor())
    }
  }

  // ── 5. Scheduler intents & request codes ──────────────────────────────────

  @Test
  fun `scheduler builds new-task android settings intents for permissions`() {
    val intents =
        listOf(
            AgentClockScheduler.batteryOptimizationIntent(ctx),
            AgentClockScheduler.exactAlarmSettingsIntent(ctx),
            AgentClockScheduler.fullScreenIntentSettingsIntent(ctx),
            AgentClockScheduler.overlayPermissionIntent(ctx),
            AgentClockScheduler.notificationSettingsIntent(ctx),
        )
    intents.forEach { intent ->
      assertTrue(
          "Intent ${intent.action} must have FLAG_ACTIVITY_NEW_TASK",
          (intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0,
      )
    }
    assertEquals(
        AgentClockScheduler.requestCodeFor("clk_abc"),
        AgentClockScheduler.requestCodeFor("clk_abc"),
    )
  }
}
