package com.horchestra.security

import android.content.Context
import android.util.Base64

/**
 * Private SharedPreferences store for encrypted secret payloads only.
 * Plain API keys never enter this store: values are AES-GCM ciphertext and IV,
 * while the AES key itself remains non-exportable in Android Keystore.
 */
class SharedPreferencesSecretStore(context: Context) : SecretStore {

    private val prefs = context.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)

    override fun read(secretId: String): EncryptedSecret? = synchronized(prefs) {
        val keyVersion = prefs.getInt(keyFor(secretId, FIELD_KEY_VERSION), -1)
        if (keyVersion < 0) return@synchronized null
        val ivB64 = prefs.getString(keyFor(secretId, FIELD_IV), null) ?: return@synchronized null
        val ciphertextB64 = prefs.getString(keyFor(secretId, FIELD_CIPHERTEXT), null) ?: return@synchronized null
        EncryptedSecret(
            keyVersion = keyVersion,
            iv = Base64.decode(ivB64, Base64.NO_WRAP),
            ciphertext = Base64.decode(ciphertextB64, Base64.NO_WRAP)
        )
    }

    override fun write(secretId: String, secret: EncryptedSecret) {
        synchronized(prefs) {
            val known = prefs.getStringSet(KNOWN_IDS_KEY, emptySet())!!.toMutableSet()
            known.add(secretId)
            check(
                prefs.edit()
                    .putInt(keyFor(secretId, FIELD_KEY_VERSION), secret.keyVersion)
                    .putString(keyFor(secretId, FIELD_IV), Base64.encodeToString(secret.iv, Base64.NO_WRAP))
                    .putString(keyFor(secretId, FIELD_CIPHERTEXT), Base64.encodeToString(secret.ciphertext, Base64.NO_WRAP))
                    .putStringSet(KNOWN_IDS_KEY, known)
                    .commit()
            ) { "Не удалось синхронно сохранить зашифрованный секрет." }
        }
    }

    override fun delete(secretId: String) {
        synchronized(prefs) {
            val known = prefs.getStringSet(KNOWN_IDS_KEY, emptySet())!!.toMutableSet()
            known.remove(secretId)
            check(
                prefs.edit()
                    .remove(keyFor(secretId, FIELD_KEY_VERSION))
                    .remove(keyFor(secretId, FIELD_IV))
                    .remove(keyFor(secretId, FIELD_CIPHERTEXT))
                    .putStringSet(KNOWN_IDS_KEY, known)
                    .commit()
            ) { "Не удалось синхронно удалить зашифрованный секрет." }
        }
    }

    override fun listIds(): List<String> = synchronized(prefs) {
        prefs.getStringSet(KNOWN_IDS_KEY, emptySet())!!.toList()
    }

    override fun getCurrentKeyVersion(): Int? = synchronized(prefs) {
        prefs.getInt(CURRENT_KEY_VERSION_KEY, -1).takeIf { it >= 0 }
    }

    override fun setCurrentKeyVersion(version: Int) {
        synchronized(prefs) {
            check(prefs.edit().putInt(CURRENT_KEY_VERSION_KEY, version).commit()) {
                "Не удалось синхронно сохранить версию ключа."
            }
        }
    }

    private fun keyFor(secretId: String, field: String) = "secret.$secretId.$field"

    companion object {
        private const val PREFS_FILE_NAME = "horchestra_secrets"
        private const val FIELD_KEY_VERSION = "key_version"
        private const val FIELD_IV = "iv"
        private const val FIELD_CIPHERTEXT = "ciphertext"
        private const val KNOWN_IDS_KEY = "__known_secret_ids__"
        private const val CURRENT_KEY_VERSION_KEY = "__current_key_version__"
    }
}
