package dev.ocodex.engine

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * v4.5.4 (P1-3): encrypts API keys and the remote-server password at rest with
 * an AES-256-GCM key held in the hardware-backed Android Keystore, so
 * `/data/data/dev.ocodex/shared_prefs/opencodex_runtime_config.xml` no longer
 * contains usable plaintext secrets. Anything running as the app UID could
 * previously read every provider key straight out of the XML — including
 * package-manager scripts and agent shells.
 *
 * Wire format (stored in SharedPreferences):
 *   `enc:v1:<base64(12-byte IV)><base64(ciphertext+tag)>`
 *
 * Migration is transparent: [decrypt] passes legacy plaintext through
 * unchanged (the value is re-encrypted on the next save), so an upgrade
 * neither loses keys nor needs a blocking migration step.
 *
 * Degradation policy (explicit, NOT silent): on a device where the Android
 * Keystore is unavailable or broken (and on JVM unit tests), values are
 * stored with a `plain:v1:` prefix marker instead. That keeps the app
 * usable on a device with a corrupted keystore rather than bricking every
 * API call, and the marker lets [RuntimeConfigStore] log the degraded state
 * once. On healthy Android 8+ devices this path never triggers.
 *
 * Losing the keystore key (e.g. factory reset of the key store, some OEM
 * "clear security data" actions) makes existing ciphertext undecryptable;
 * [decrypt] then returns "" and the caller treats the key as unset — the
 * user re-enters it in Settings. This is the accepted trade-off versus
 * storing a decryptable copy of the key on disk.
 */
object KeyVault {
  private const val TAG = "OpencodeXKeyVault"
  private const val KEYSTORE = "AndroidKeyStore"
  private const val KEY_ALIAS = "ocodex_runtime_secret_v1"
  private const val GCM_IV_BYTES = 12
  private const val GCM_TAG_BITS = 128
  private const val ENCRYPTED_PREFIX = "enc:v1:"
  private const val PLAIN_PREFIX = "plain:v1:"

  @Volatile private var keystoreBroken: Boolean = false

  /** True when values are being stored unencrypted because the Keystore is unusable. */
  val degraded: Boolean get() = keystoreBroken

  fun isEncrypted(value: String): Boolean = value.startsWith(ENCRYPTED_PREFIX)

  fun isPlainMarked(value: String): Boolean = value.startsWith(PLAIN_PREFIX)

  /** Encrypts plaintext into the stored wire format. */
  fun encrypt(plainText: String): String {
    if (plainText.isEmpty()) return ""
    val key = obtainKey()
        ?: run {
          keystoreBroken = true
          return PLAIN_PREFIX + plainText
        }
    return try {
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, key)
      val iv = cipher.iv
      val ct = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
      ENCRYPTED_PREFIX + b64(iv) + b64(ct)
    } catch (e: Exception) {
      Log.e(TAG, "Keystore encrypt failed; storing value unencrypted (device keystore broken?)", e)
      keystoreBroken = true
      PLAIN_PREFIX + plainText
    }
  }

  /**
   * Decrypts a stored value. Legacy plaintext (pre-4.5.4, unmarked) passes
   * through unchanged so existing installs migrate on the next save. A
   * `plain:v1:` value is degraded-mode storage from this same version.
   * An `enc:v1:` value that cannot be decrypted means the keystore key was
   * lost: returns "" (treat the secret as unset).
   */
  fun decrypt(stored: String): String {
    if (stored.isEmpty()) return ""
    return when {
      stored.startsWith(ENCRYPTED_PREFIX) -> {
        val key = obtainKey() ?: run {
          keystoreBroken = true
          return ""
        }
        try {
          val body = stored.removePrefix(ENCRYPTED_PREFIX)
          // The IV block is fixed-length base64 (12 bytes -> 16 chars, no padding).
          if (body.length <= 16) return ""
          val ivB64 = body.substring(0, 16)
          val ctB64 = body.substring(16)
          val ivBytes = unb64(ivB64) ?: return ""
          val ct = unb64(ctB64) ?: return ""
          val cipher = Cipher.getInstance("AES/GCM/NoPadding")
          cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, ivBytes))
          String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
          Log.e(TAG, "Keystore decrypt failed — treating secret as unset (keystore key lost?)", e)
          ""
        }
      }
      stored.startsWith(PLAIN_PREFIX) -> stored.removePrefix(PLAIN_PREFIX)
      else -> stored // legacy plaintext from <= 4.5.3; re-encrypted on next save
    }
  }

  private fun obtainKey(): SecretKey? =
      try {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: generateKey().also { generated ->
          if (generated == null) Log.w(TAG, "AndroidKeyStore unavailable — secrets will be stored unencrypted")
        }
      } catch (e: Exception) {
        Log.w(TAG, "AndroidKeyStore unavailable (${e.message}) — secrets will be stored unencrypted", e)
        keystoreBroken = true
        null
      }

  private fun generateKey(): SecretKey? =
      try {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        generator.generateKey()
      } catch (e: Exception) {
        Log.w(TAG, "Keystore key generation failed (${e.message}) — secrets will be stored unencrypted", e)
        keystoreBroken = true
        null
      }

  private fun b64(bytes: ByteArray): String =
      android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)

  private fun unb64(text: String): ByteArray? =
      try {
        android.util.Base64.decode(text, android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
      } catch (_: IllegalArgumentException) {
        null
      }
}
