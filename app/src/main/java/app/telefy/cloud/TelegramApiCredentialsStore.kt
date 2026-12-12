package app.telefy.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.SecureRandom

/**
 * Stores the Telegram API hash encrypted with an Android Keystore AES-GCM key.
 * The API ID is an application identifier and is stored separately as a string.
 */
class TelegramApiCredentialsStore(context: Context) {
    private val prefs = context.getSharedPreferences("telefy_telegram_credentials", Context.MODE_PRIVATE)

    fun save(apiId: String, apiHash: String) {
        require(apiId.toLongOrNull() != null) { "API ID must be a number." }
        require(apiHash.matches(Regex("^[a-fA-F0-9]{32}$"))) { "API Hash must contain 32 hexadecimal characters." }
        val encryptedHash = encrypt(apiHash)
        prefs.edit()
            .putString("api_id", apiId)
            .putString("api_hash_enc", encryptedHash)
            .apply()
    }

    fun apiId(): String = prefs.getString("api_id", "").orEmpty()

    fun apiHash(): String {
        val value = prefs.getString("api_hash_enc", null) ?: return ""
        return try { decrypt(value) } catch (_: Exception) { "" }
    }

    fun hasCredentials(): Boolean = apiId().isNotBlank() && apiHash().isNotBlank()

    fun databaseEncryptionKey(): ByteArray {
        val stored = prefs.getString("tdlib_db_key_enc", null)
        if (stored != null) {
            val decoded = try { Base64.decode(decrypt(stored), Base64.NO_WRAP) } catch (_: Exception) { byteArrayOf() }
            if (decoded.size == 32) return decoded
        }
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val encoded = Base64.encodeToString(raw, Base64.NO_WRAP)
        prefs.edit().putString("tdlib_db_key_enc", encrypt(encoded)).apply()
        return raw
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = cipher.iv + encrypted
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > 12) { "Invalid encrypted value" }
        val iv = combined.copyOfRange(0, 12)
        val encrypted = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "telefy_telegram_api_hash_key"
    }
}
