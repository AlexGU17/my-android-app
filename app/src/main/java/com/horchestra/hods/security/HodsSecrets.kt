package com.horchestra.hods.security

import com.horchestra.security.SecurityManager

/**
 * §12.5: "Не передавать токены Git-платформ в контекст LLM. Не включать
 * секреты в логи и артефакты." — токены подключений хранятся так же, как
 * API-ключи LLM-провайдеров (см. providers/security/ProviderSecrets.kt),
 * через тот же [SecurityManager] на Android Keystore/AES-GCM. Разделение по
 * префиксу ("hods_git_connection.") — чтобы не путать с LLM-секретами при
 * просмотре списка id в SecretStore.
 */
object HodsSecrets {
    private const val PREFIX = "hods_git_connection."

    fun tokenSecretId(connectionId: String) = "$PREFIX$connectionId.token"

    private const val AGENT_PREFIX = "hods_agent."

    fun agentTokenSecretId(agentId: String) = "$AGENT_PREFIX$agentId.bearer"

    fun agentTokenProvider(securityManager: SecurityManager, agentId: String): suspend () -> String = {
        securityManager.getSecret(agentTokenSecretId(agentId))
            ?: throw SecretNotConfiguredException(agentTokenSecretId(agentId))
    }

    class SecretNotConfiguredException(val secretId: String) :
        Exception("Токен Git-подключения '$secretId' не настроен — требуется ввод пользователем (§12.5)")

    fun tokenProvider(securityManager: SecurityManager, connectionId: String): suspend () -> String = {
        securityManager.getSecret(tokenSecretId(connectionId))
            ?: throw SecretNotConfiguredException(tokenSecretId(connectionId))
    }
}
