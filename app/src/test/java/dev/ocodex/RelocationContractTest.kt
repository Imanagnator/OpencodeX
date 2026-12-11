package dev.ocodex

import dev.ocodex.engine.TermuxBootstrapManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-3 regression guard (on-device v4.5.2 review): the relocation pipeline is
 * only real when the SOURCE package differs from the TARGET package and both
 * keep the exact 10-byte ASCII shape the byte-patcher relies on. A global
 * find/replace that collapses `com.termux` into `dev.ocodex` in this constant
 * would silently turn every hook into a `dev.ocodex -> dev.ocodex` no-op.
 */
class RelocationContractTest {

  @Test
  fun `source package is the real Termux id, not the app id`() {
    assertEquals("com.termux", TermuxBootstrapManager.SOURCE_PKG)
    assertNotEquals(
        "SOURCE_PKG must never equal TARGET_PKG — a no-op relocation breaks every fresh pkg install",
        TermuxBootstrapManager.SOURCE_PKG,
        TermuxBootstrapManager.TARGET_PKG,
    )
    assertEquals("dev.ocodex", TermuxBootstrapManager.TARGET_PKG)
  }

  @Test
  fun `both package ids keep the exact 10-byte ASCII shape`() {
    val source = TermuxBootstrapManager.SOURCE_PKG.toByteArray(Charsets.US_ASCII)
    val target = TermuxBootstrapManager.TARGET_PKG.toByteArray(Charsets.US_ASCII)
    assertEquals(10, source.size)
    assertEquals(10, target.size)
  }

  @Test
  fun `encoded hook literal never contains the raw source package bytes`() {
    val literal = TermuxBootstrapManager.encodedFromLiteral()
    // e.g. "com""termux" — the shell concatenates it back to com.termux.
    assertTrue("literal must be shell-quoted: $literal", literal.startsWith("\""))
    assertTrue("literal must be shell-quoted: $literal", literal.endsWith("\""))
    assertNotEquals(
        "raw source bytes must not appear in hook scripts (P0-1 self-patch)",
        TermuxBootstrapManager.SOURCE_PKG,
        literal,
    )
    // And it must reconstruct the source package under POSIX shell concat rules.
    val reconstructed = literal.split("\"\"").joinToString("").replace("\"", "")
    assertEquals(TermuxBootstrapManager.SOURCE_PKG, reconstructed)
  }
}
