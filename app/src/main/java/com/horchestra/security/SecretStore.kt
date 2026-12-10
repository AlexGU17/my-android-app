package com.horchestra.security

/**
 * Ключ Keystore недоступен: инвалидирован системой (например, смена экрана
 * блокировки/биометрии на устройствах, где это настроено) или alias отсутствует
 * физически. §25: "При потере ключа запросить повторный ввод API-ключей, сохранив
 * остальную историю, если это возможно" — эта ошибка сигнализирует вызывающему
 * коду (SecurityManager) именно такую ситуацию, отличая её от обычной ошибки
 * расшифровки (повреждённые данные).
 */
class SecretKeyLostException(val keyAlias: String, message: String) : Exception(message)

/**
 * Один зашифрованный секрет (§25): IV и ciphertext от AES-GCM, плюс версия ключа
 * Keystore, которым он зашифрован — нужна для ротации (§25: создать новый ключ,
 * расшифровать старые секреты старым ключом, перешифровать новым).
 */
data class EncryptedSecret(
    val keyVersion: Int,
    val iv: ByteArray,
    val ciphertext: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncryptedSecret) return false
        return keyVersion == other.keyVersion && iv.contentEquals(other.iv) && ciphertext.contentEquals(other.ciphertext)
    }

    override fun hashCode(): Int {
        var result = keyVersion
        result = 31 * result + iv.contentHashCode()
        result = 31 * result + ciphertext.contentHashCode()
        return result
    }
}

/**
 * Персистентное хранилище шифротекстов секретов — НЕ хранит секреты в открытом виде
 * (§25) и НЕ является таблицей Room из §23 (секреты — отдельная функциональная
 * подсистема Security, §5), чтобы содержимое не оказалось в выгрузках/бэкапах
 * диалоговых данных. DataStore (§26) хранит только идентификатор/ссылку на секрет —
 * сам шифротекст живёт здесь.
 */
interface SecretStore {
    fun read(secretId: String): EncryptedSecret?
    fun write(secretId: String, secret: EncryptedSecret)
    fun delete(secretId: String)
    fun listIds(): List<String>

    /** Текущая активная версия ключа Keystore (alias строится из неё, см. KeystoreCipher). */
    fun getCurrentKeyVersion(): Int?
    fun setCurrentKeyVersion(version: Int)
}
