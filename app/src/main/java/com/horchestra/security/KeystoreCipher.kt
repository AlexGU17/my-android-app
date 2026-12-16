package com.horchestra.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Обёртка над Android Keystore для AES-256-GCM (§25). Сам ключ никогда не
 * покидает Keystore и не читается в память приложения — Cipher инициализируется
 * ключом по alias, шифрование/расшифровка идут через JCA.
 */
object KeystoreCipher {
    private const val PROVIDER = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val GCM_TAG_LENGTH_BITS = 128

    fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    fun keyExists(alias: String): Boolean = keyStore().containsAlias(alias)

    /** Генерирует новый AES-256 ключ с данным alias, если он ещё не существует (идемпотентно). */
    fun ensureKey(alias: String) {
        val ks = keyStore()
        if (ks.containsAlias(alias)) return
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // Ключ используется в фоне (обновление OAuth-токенов, вызовы LLM-провайдеров
            // без участия пользователя в моменте) — обязательная аутентификация
            // пользователя на каждую операцию не предписана ТЗ (§25) и здесь не требуется.
            .setUserAuthenticationRequired(false)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }

    private fun secretKey(alias: String): SecretKey {
        val ks = keyStore()
        return ks.getKey(alias, null) as? SecretKey
            ?: throw SecretKeyLostException(alias, "Ключ Keystore '$alias' отсутствует или недоступен")
    }

    data class Encrypted(val iv: ByteArray, val ciphertext: ByteArray)

    fun encrypt(alias: String, plaintext: ByteArray): Encrypted {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(alias))
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecretKeyLostException(alias, "Ключ Keystore '$alias' инвалидирован системой")
        }
        val ciphertext = cipher.doFinal(plaintext)
        return Encrypted(cipher.iv, ciphertext)
    }

    fun decrypt(alias: String, iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.DECRYPT_MODE, secretKey(alias), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecretKeyLostException(alias, "Ключ Keystore '$alias' инвалидирован системой")
        }
        return cipher.doFinal(ciphertext)
    }

    fun deleteKey(alias: String) {
        keyStore().deleteEntry(alias)
    }
}
