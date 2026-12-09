package dev.ocodex

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.engine.LocalNetworkProxy
import dev.ocodex.engine.ProviderConfig
import dev.ocodex.engine.RuntimeConfigStore
import dev.ocodex.engine.RuntimeEnvironment
import dev.ocodex.engine.RuntimeSetupManager
import dev.ocodex.engine.TermuxBootstrapManager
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

    assertTrue(File(binDir, "patch-prefix").readText().contains("patch-prefix --from=\"com.termux\" --to=\"dev.ocodex\""))
    assertTrue(File(usr, "libexec/ocodex/relocate-debs").readText().contains("relocate-debs --apt"))
    assertTrue(File(usr, "etc/apt/apt.conf.d/99-ocodex-relocate").readText().contains("DPkg::Pre-Install-Pkgs"))
    assertTrue(File(binDir, "dpkg.real").isFile)
    assertTrue(fakeDpkg.readText().contains("OCODEX_DPKG_WRAPPER"))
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
}
