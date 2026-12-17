package com.horchestra.security

import javax.crypto.AEADBadTagException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Результат ротации ключа (§25): "создать новый ключ, расшифровать старые
 * секреты, перешифровать, проверить и удалить старый ключ после успешной
 * миграции". Failure означает, что ротация полностью отменена — активный ключ
 * и все секреты остаются в прежнем (дорotation) состоянии.
 */
sealed class KeyRotationResult {
    data class Success(val migratedSecretCount: Int) : KeyRotationResult()
    data class Failure(val reason: String) : KeyRotationResult()
}

/**
 * Единая точка хранения секретов (API-ключи, OAuth client secret/authorization key
 * и т.п.) — функциональная подсистема Security (§5). Секреты никогда не хранятся
 * в открытом виде (§25) и не попадают в обычные журналы/экспорты (§39.3) —
 * вызывающий код должен обращаться только через [getSecret]/[storeSecret] и
 * никогда не логировать то, что они возвращают/принимают.
 */
interface SecurityManager {
    suspend fun storeSecret(secretId: String, plainText: String)

    /** null, если секрет не задан, либо если ключ Keystore недоступен/инвалидирован (§25). */
    suspend fun getSecret(secretId: String): String?

    suspend fun deleteSecret(secretId: String)

    suspend fun hasSecret(secretId: String): Boolean

    /** §25: ротация ключа Keystore с перешифровкой всех хранимых секретов. */
    suspend fun rotateKey(): KeyRotationResult
}

/**
 * Реализация на Android Keystore (через [KeystoreCipher]) + [SecretStore] для
 * персистентности шифротекстов. Алиасы ключей версионируются ("horchestra_secret_key_v<N>"),
 * что позволяет безопасную ротацию: новый ключ создаётся ПЕРЕД тем, как старый
 * удаляется, и удаление старого ключа происходит только после того, как ВСЕ
 * секреты успешно перешифрованы и проверены новым ключом (§25).
 */
class AndroidKeystoreSecurityManager(
    private val secretStore: SecretStore,
    private val keyAliasPrefix: String = "horchestra_secret_key_v"
) : SecurityManager {

    private val mutex = Mutex() // сериализует storeSecret/rotateKey — ротация не должна пересекаться с записью

    private fun aliasFor(version: Int) = "$keyAliasPrefix$version"

    /** Гарантирует существование активной версии ключа; при первом запуске создаёт v1. */
    private fun ensureCurrentKeyVersion(): Int {
        val existing = secretStore.getCurrentKeyVersion()
        if (existing != null) {
            KeystoreCipher.ensureKey(aliasFor(existing))
            return existing
        }
        val initialVersion = 1
        KeystoreCipher.ensureKey(aliasFor(initialVersion))
        secretStore.setCurrentKeyVersion(initialVersion)
        return initialVersion
    }

    override suspend fun storeSecret(secretId: String, plainText: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val version = ensureCurrentKeyVersion()
            val encrypted = KeystoreCipher.encrypt(aliasFor(version), plainText.toByteArray(Charsets.UTF_8))
            secretStore.write(secretId, EncryptedSecret(version, encrypted.iv, encrypted.ciphertext))
        }
    }

    override suspend fun getSecret(secretId: String): String? = withContext(Dispatchers.IO) {
        try {
            val stored = secretStore.read(secretId) ?: return@withContext null
            val plainBytes = KeystoreCipher.decrypt(aliasFor(stored.keyVersion), stored.iv, stored.ciphertext)
            String(plainBytes, Charsets.UTF_8)
        } catch (e: SecretKeyLostException) {
            // Ключ отсутствует/инвалидирован. Не создаём новый ключ при чтении:
            // он не сможет расшифровать старый ciphertext.
            null
        } catch (e: AEADBadTagException) {
            // AES-GCM authentication failed: ciphertext повреждён либо сохранён
            // с другим ключом. Считаем credential недоступным и просим повторный ввод.
            null
        } catch (e: IllegalArgumentException) {
            // Malformed Base64/IV in SharedPreferences is an unreadable secret,
            // not a malformed provider row.
            null
        }
    }

    override suspend fun deleteSecret(secretId: String) = withContext(Dispatchers.IO) {
        secretStore.delete(secretId)
    }

    override suspend fun hasSecret(secretId: String): Boolean = withContext(Dispatchers.IO) {
        secretStore.read(secretId) != null
    }

    override suspend fun rotateKey(): KeyRotationResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val oldVersion = ensureCurrentKeyVersion()
            val newVersion = oldVersion + 1
            val oldAlias = aliasFor(oldVersion)
            val newAlias = aliasFor(newVersion)

            // 1) Создать новый ключ (старый пока не трогаем).
            try {
                KeystoreCipher.ensureKey(newAlias)
            } catch (e: Exception) {
                return@withContext KeyRotationResult.Failure("Не удалось создать новый ключ Keystore: ${e.message}")
            }

            // 2)-3) Расшифровать каждый секрет старым ключом, зашифровать новым —
            // результат копим в памяти, НЕ записывая в secretStore до полной проверки,
            // чтобы при сбое посередине старые данные остались нетронутыми.
            val ids = secretStore.listIds()
            val reEncrypted = mutableMapOf<String, EncryptedSecret>()

            for (id in ids) {
                val current = secretStore.read(id) ?: continue
                if (current.keyVersion != oldVersion) {
                    // Секрет уже на другой (например, более новой) версии — переносим как есть.
                    reEncrypted[id] = current
                    continue
                }
                val plain = try {
                    KeystoreCipher.decrypt(oldAlias, current.iv, current.ciphertext)
                } catch (e: Exception) {
                    return@withContext KeyRotationResult.Failure(
                        "Не удалось расшифровать секрет старым ключом — ротация отменена, старый ключ сохранён"
                    )
                }
                val reEncryptedSecret = try {
                    val enc = KeystoreCipher.encrypt(newAlias, plain)
                    EncryptedSecret(newVersion, enc.iv, enc.ciphertext)
                } finally {
                    plain.fill(0) // по возможности стираем расшифрованный секрет из памяти
                }
                reEncrypted[id] = reEncryptedSecret
            }

            // 4) Проверка: расшифровать все перешифрованные секреты новым ключом ДО коммита (§25).
            for ((id, enc) in reEncrypted) {
                if (enc.keyVersion != newVersion) continue // не трогали в этой ротации
                try {
                    KeystoreCipher.decrypt(newAlias, enc.iv, enc.ciphertext).fill(0)
                } catch (e: Exception) {
                    return@withContext KeyRotationResult.Failure(
                        "Проверка нового ключа для секрета '$id' не пройдена — ротация отменена, старый ключ сохранён"
                    )
                }
            }

            // 5) Коммит: записать перешифрованные секреты и переключить активную версию.
            reEncrypted.forEach { (id, enc) -> secretStore.write(id, enc) }
            secretStore.setCurrentKeyVersion(newVersion)

            // 6) Удалить старый ключ ТОЛЬКО после успешной миграции (§25).
            try {
                KeystoreCipher.deleteKey(oldAlias)
            } catch (e: Exception) {
                // Некритично для пользователя: старый ключ просто перестаёт использоваться,
                // хотя физически остаётся в Keystore — логируется отдельно вызывающим кодом
                // через ErrorLogManager (SecurityManager сам не логирует секреты/алиасы ключей).
            }

            KeyRotationResult.Success(migratedSecretCount = reEncrypted.count { it.value.keyVersion == newVersion })
        }
    }
}
