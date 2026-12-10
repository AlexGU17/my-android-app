package com.horchestra.security

/**
 * Связывает [SecurityManager] с лямбдами `apiKeyProvider`/`authorizationKeyProvider`,
 * которые ожидают адаптеры провайдеров (OpenAIProvider, DeepSeekProvider,
 * QwenProvider, YandexGptProvider, GigaChatAuthenticationManager — см. пакет
 * providers.*). Эти лямбды раньше были временными заглушками; теперь они читают
 * секрет из Keystore через [SecurityManager.getSecret].
 *
 * DataStore хранит только идентификатор/ссылку на секрет (§26) — сами строки ниже
 * ("provider_secret.openai.api_key" и т.п.) это и есть такие идентификаторы,
 * используемые как ключи в [SecretStore]; значение по ним хранится только в
 * зашифрованном виде.
 */
object ProviderSecrets {
    const val OPENAI_API_KEY = "provider_secret.openai.api_key"
    const val OPENAI_COMPATIBLE_API_KEY_PREFIX = "provider_secret.openai_compatible." // + providerId + ".api_key"
    const val DEEPSEEK_API_KEY = "provider_secret.deepseek.api_key"
    const val QWEN_API_KEY = "provider_secret.qwen.api_key"
    const val YANDEXGPT_API_KEY = "provider_secret.yandexgpt.api_key"
    const val GIGACHAT_AUTHORIZATION_KEY = "provider_secret.gigachat.authorization_key" // Base64(client_id:client_secret)
    const val GIGACHAT_SCOPE = "provider_secret.gigachat.scope"
    const val YANDEXGPT_FOLDER_ID = "provider_secret.yandexgpt.folder_id"

    /** Секрет пользователем ещё не введён — UI (экран "Управление провайдерами", §27) должен запросить ввод. */
    class SecretNotConfiguredException(val secretId: String) :
        Exception("Секрет '$secretId' не настроен — требуется ввод API-ключа пользователем (§25)")

    /**
     * Строит `suspend () -> String`, который адаптеры вызывают перед каждым
     * HTTP-запросом (см. BaseHttpLLMProvider/конкретные Provider-классы).
     * Бросает [SecretNotConfiguredException], если секрет ещё не сохранён —
     * вызывающий код (ProviderManager/UI) должен перехватить это и направить
     * пользователя на экран ввода ключа, а не рассматривать как сетевую ошибку.
     */
    fun apiKeyProvider(securityManager: SecurityManager, secretId: String): suspend () -> String = {
        securityManager.getSecret(secretId) ?: throw SecretNotConfiguredException(secretId)
    }

    fun openAiCompatibleSecretId(providerId: String) = "$OPENAI_COMPATIBLE_API_KEY_PREFIX$providerId.api_key"
}
