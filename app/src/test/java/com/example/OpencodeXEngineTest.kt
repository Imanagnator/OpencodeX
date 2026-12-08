package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.engine.LocalNetworkProxy
import com.example.engine.ProviderConfig
import com.example.engine.RuntimeConfigStore
import com.example.engine.RuntimeEnvironment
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
  fun `runtime environment validates opencode json before saving`() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val invalid = RuntimeEnvironment.writeOpenCodeConfigText(ctx, "{not-valid-json")
    assertTrue(invalid.isFailure)

    val valid = RuntimeEnvironment.writeOpenCodeConfigText(ctx, """{"autoupdate":false}""")
    assertTrue(valid.isSuccess)
    assertTrue(RuntimeEnvironment.readOpenCodeConfigText(ctx).contains("autoupdate"))
  }
}
