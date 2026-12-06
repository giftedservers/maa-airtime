package ke.co.maainvest.airtimesmsagent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the API token and queued receipt metadata with an Android Keystore AES key. */
object SecureStore {
    private const val PREFS = "maa_airtime_agent_secure"
    private const val ALIAS = "maa_airtime_sms_agent_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String? {
        return try {
            val packed = Base64.decode(value, Base64.NO_WRAP)
            if (packed.size <= 12) null else {
                val iv = packed.copyOfRange(0, 12)
                val encrypted = packed.copyOfRange(12, packed.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(encrypted), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun put(context: Context, name: String, value: String) {
        prefs(context).edit().putString(name, encrypt(value)).apply()
    }

    fun get(context: Context, name: String, defaultValue: String = ""): String {
        val stored = prefs(context).getString(name, null) ?: return defaultValue
        return decrypt(stored) ?: defaultValue
    }

    fun remove(context: Context, name: String) {
        prefs(context).edit().remove(name).apply()
    }

    /**
     * Remove legacy plaintext status entries that could contain phone numbers,
     * receipt references, or raw server diagnostic text from older app builds.
     * This migration runs once and does not touch the encrypted receipt queue.
     */
    fun clearLegacySensitiveStatus(context: Context) {
        val status = context.getSharedPreferences("maa_airtime_agent_status", Context.MODE_PRIVATE)
        val schema = status.getInt("privacy_schema_version", 0)
        if (schema < 2) {
            status.edit()
                .remove("last_local_event")
                .remove("last_sync")
                .putInt("privacy_schema_version", 2)
                .apply()
        }
    }

    fun putPlain(context: Context, name: String, value: String) {
        // Non-secret UI status only; never use for the API token or queue.
        context.getSharedPreferences("maa_airtime_agent_status", Context.MODE_PRIVATE)
            .edit().putString(name, value).apply()
    }

    fun getPlain(context: Context, name: String, defaultValue: String = ""): String =
        context.getSharedPreferences("maa_airtime_agent_status", Context.MODE_PRIVATE)
            .getString(name, defaultValue) ?: defaultValue
}
