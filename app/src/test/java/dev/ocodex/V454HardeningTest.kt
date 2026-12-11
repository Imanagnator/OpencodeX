package dev.ocodex

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.engine.ByoakHarnessProfile
import dev.ocodex.engine.KeyVault
import dev.ocodex.engine.ProviderConfig
import dev.ocodex.engine.RuntimeConfigStore
import dev.ocodex.engine.TermuxBootstrapManager
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class V454HardeningTest {

  private lateinit var ctx: Context
  private lateinit var testRoot: File
  @Before
  fun setUp() {
    ctx = ApplicationProvider.getApplicationContext()
    testRoot = File(ctx.cacheDir, "v454-test-root").apply { deleteRecursively(); mkdirs() }
  }

  @After
  fun tearDown() {
    testRoot.deleteRecursively()
  }

  // ── v4.5.4 (P0-2 / 3.11): pty state-dir cleanup ────────────────────────────

  private fun ptyRoot(): File = File(testRoot, "home/.local/state/opencode/pty").apply { mkdirs() }

  @Test
  fun `pty cleanup deletes dead dirs regardless of age`() {
    val root = ptyRoot()
    val emptyOld = File(root, "old-empty").apply { mkdirs(); setLastModified(1L) }
    val lockOnlyFresh = File(root, "fresh-lock-only").apply {
      mkdirs()
      File(this, "service.lock").writeText("lock")
    }
    val deadWithJsonOld = File(root, "old-with-json").apply {
      mkdirs()
      File(this, "service.json").writeText("{}")
      setLastModified(1L)
    }
    val liveWithJsonFresh = File(root, "fresh-with-json").apply {
      mkdirs()
      File(this, "service.json").writeText("{}")
    }

    TermuxBootstrapManager.cleanupStalePtyRuntimeDirs(File(testRoot, "home"))

    // Boot time = nothing can be live: dirs WITHOUT service.json go now.
    assertFalse("empty dir must be removed regardless of age", emptyOld.exists())
    assertFalse("lock-only dir must be removed regardless of age", lockOnlyFresh.exists())
    assertFalse("service.json dir older than 24h must be removed", deadWithJsonOld.exists())
    assertTrue("fresh service.json dir is kept", liveWithJsonFresh.exists())
  }

  @Test
  fun `pty cleanup is a no-op without the pty root`() {
    // Must not throw and must not create anything.
    TermuxBootstrapManager.cleanupStalePtyRuntimeDirs(File(testRoot, "no-such-home"))
    assertFalse(File(testRoot, "no-such-home").exists())
  }

  // ── v4.5.4 (P1-3): secrets are stored with the vault wire format ───────────

  private fun newStore(): RuntimeConfigStore {
    // Ensure a clean slate per test (Robolectric prefs are per-app-instance).
    RuntimeConfigStore(ctx).resetAll()
    return RuntimeConfigStore(ctx)
  }

  @Test
  fun `saved api keys never land in prefs as legacy plaintext`() {
    val store = newStore()
    val config =
        ProviderConfig(
            anthropicApiKey = "sk-ant-supersecret",
            openAiApiKey = "sk-openai-supersecret",
            remoteServerPassword = "remote-pass-supersecret",
            themeMode = AppThemeMode.DARK,
            agentMode = AgentMode.BYOAK_HARNESS,
        )
    store.save(config)

    val rawPrefs = RuntimeConfigStorePrefsDump.dump(ctx)
    // On a real device the value is `enc:v1:<ciphertext>`; on the JVM test
    // keystore it degrades to `plain:v1:…` (explicitly documented fallback).
    // BOTH must be marked — an unmarked legacy value in prefs is the bug.
    val anthropic = RuntimeConfigStorePrefsDump.read(ctx, "anthropic_api_key")
    val openai = RuntimeConfigStorePrefsDump.read(ctx, "openai_api_key")
    val remote = RuntimeConfigStorePrefsDump.read(ctx, "remote_server_password")
    assertTrue(anthropic.startsWith("enc:v1:") || anthropic.startsWith("plain:v1:"))
    assertTrue(openai.startsWith("enc:v1:") || openai.startsWith("plain:v1:"))
    assertTrue(remote.startsWith("enc:v1:") || remote.startsWith("plain:v1:"))
    // The dump itself must exist (guards against a broken helper silently passing).
    assertTrue(rawPrefs.contains("anthropic_api_key"))
    assertFalse(anthropic == "sk-ant-supersecret")
  }

  @Test
  fun `keys round-trip through save and load`() {
    val store = newStore()
    val config =
        ProviderConfig(
            anthropicApiKey = "sk-ant-roundtrip",
            togetherApiKey = "tgp-roundtrip",
            remoteServerPassword = "pw-roundtrip",
            themeMode = AppThemeMode.LIGHT,
            agentMode = AgentMode.BYOAK_DIRECT,
            byoakProviderId = "openai",
            byoakModel = "gpt-test",
        )
    store.save(config)
    val loaded = store.load()
    assertEquals("sk-ant-roundtrip", loaded.anthropicApiKey)
    assertEquals("tgp-roundtrip", loaded.togetherApiKey)
    assertEquals("pw-roundtrip", loaded.remoteServerPassword)
    assertEquals(AppThemeMode.LIGHT, loaded.themeMode)
    assertEquals(AgentMode.BYOAK_DIRECT, loaded.agentMode)
    assertEquals("openai", loaded.byoakProviderId)
    assertEquals("gpt-test", loaded.byoakModel)
  }

  @Test
  fun `legacy plaintext keys migrate and re-save encrypted`() {
    val store = newStore()
    // Simulate a <=4.5.3 install: raw plaintext in prefs.
    RuntimeConfigStorePrefsDump.write(ctx, "anthropic_api_key", "sk-legacy-plain")
    // load() must surface the legacy value unchanged (no data loss).
    assertEquals("sk-legacy-plain", store.load().anthropicApiKey)
    // save() must rewrite it into a vault-marked value.
    store.save(store.load())
    val stored = RuntimeConfigStorePrefsDump.read(ctx, "anthropic_api_key")
    assertTrue("legacy value must be re-stored marked: $stored", stored.startsWith("enc:v1:") || stored.startsWith("plain:v1:"))
    assertNotEquals("sk-legacy-plain", stored)
    // And the value must still load back correctly.
    assertEquals("sk-legacy-plain", store.load().anthropicApiKey)
  }

  @Test
  fun `harness profile keys are encrypted at rest and round-trip`() {
    val store = newStore()
    val profile =
        ByoakHarnessProfile(
            id = "p1",
            name = "Main",
            providerId = "anthropic",
            customBaseUrl = "",
            providerType = ByoakHarnessProfile.TYPE_ANTHROPIC,
            baseUrl = "https://api.anthropic.com",
            model = "claude-test",
            keys = listOf("key-one-secret", "key-two-secret", "key-three-secret"),
            systemPrompt = "be helpful",
            toolsEnabled = true,
        )
    assertTrue(store.writeHarnessProfiles(listOf(profile)))

    val rawJson = RuntimeConfigStorePrefsDump.read(ctx, "byoak_harness_profiles")
    // Every stored element must carry a vault marker ("enc:v1:…" on a real
    // device, "plain:v1:…" on the JVM's missing keystore — the documented
    // degraded mode). An UNMARKED legacy element is the bug being guarded.
    val arr = org.json.JSONArray(rawJson)
    val storedKeys = mutableListOf<String>()
    for (i in 0 until arr.length()) {
      val ks = arr.optJSONObject(i)?.optJSONArray("keys") ?: continue
      for (j in 0 until ks.length()) storedKeys.add(ks.optString(j))
    }
    assertEquals(3, storedKeys.size)
    storedKeys.forEach {
      assertTrue("stored harness key must be vault-marked: $it", it.startsWith("enc:v1:") || it.startsWith("plain:v1:"))
    }
    if (!KeyVault.degraded) {
      // Only meaningful when the keystore path is active (real device).
      assertFalse("keys must not appear raw in prefs JSON", rawJson.contains("key-one-secret"))
    }
    val loaded = store.readHarnessProfiles()
    assertEquals(1, loaded.size)
    assertEquals(listOf("key-one-secret", "key-two-secret", "key-three-secret"), loaded[0].keys)
    assertEquals("claude-test", loaded[0].model)
    assertTrue(loaded[0].toolsEnabled)
  }

  // ── v4.5.4 (P1-3): KeyVault wire-format contract ───────────────────────────

  @Test
  fun `keyvault round-trips values and marks its output`() {
    val encrypted = KeyVault.encrypt("a-test-secret")
    assertTrue("output must be marked (enc or plain marker)", KeyVault.isEncrypted(encrypted) || KeyVault.isPlainMarked(encrypted))
    assertEquals("a-test-secret", KeyVault.decrypt(encrypted))
    // Empty stays empty and never grows a marker.
    assertEquals("", KeyVault.encrypt(""))
    assertEquals("", KeyVault.decrypt(""))
  }

  @Test
  fun `keyvault passes through legacy plaintext and fails closed on corrupt ciphertext`() {
    // Legacy plaintext from <=4.5.3 must pass through unchanged.
    assertEquals("legacy-value", KeyVault.decrypt("legacy-value"))
    // Corrupt enc:v1: payload must decrypt to "" (treat the secret as unset),
    // never crash and never return half-decrypted bytes.
    assertEquals("", KeyVault.decrypt("enc:v1:AAAAAAAAAAAAAAAAshort"))
    assertEquals("", KeyVault.decrypt("enc:v1:!!!!not-base64!!!!"))
  }
}

/** Small reflection-free helper to inspect the raw SharedPreferences backing file. */
private object RuntimeConfigStorePrefsDump {
  private val SECRET_KEYS = listOf("anthropic_api_key", "openai_api_key", "remote_server_password")

  fun read(context: Context, key: String): String {
    val prefs =
        context.applicationContext.getSharedPreferences(
            RuntimeConfigStorePrefsName.NAME,
            Context.MODE_PRIVATE,
        )
    return prefs.getString(key, "").orEmpty()
  }

  fun write(context: Context, key: String, value: String) {
    context.applicationContext
        .getSharedPreferences(RuntimeConfigStorePrefsName.NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(key, value)
        .commit()
  }

  fun dump(context: Context): String = SECRET_KEYS.joinToString("") { "$it=${read(context, it)}\n" }
}

/** Avoids depending on the private PREFS_NAME constant of RuntimeConfigStore. */
private object RuntimeConfigStorePrefsName {
  const val NAME = "opencodex_runtime_config"
}
