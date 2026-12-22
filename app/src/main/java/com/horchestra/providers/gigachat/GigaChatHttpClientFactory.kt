package com.horchestra.providers.gigachat

import okhttp3.OkHttpClient
import java.io.InputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Прод-эндпоинт GigaChat в части конфигураций (сети ряда операторов РФ, часть
 * версий Android без обновлённого системного доверия) предъявляет сертификат,
 * выпущенный Национальным удостоверяющим центром Минцифры России, которому
 * системное доверие Android по умолчанию не доверяет. Без явного добавления
 * этого корневого сертификата TLS-рукопожатие завершается
 * `SSLHandshakeException: trust anchor for certification path not found`.
 *
 * Этот файл НЕ содержит сам сертификат — только код, который его использует.
 * Разработчик обязан:
 * 1) получить официальный сертификат с портала Госуслуг: https://www.gosuslugi.ru/crt
 *    (файл "Корневой сертификат" в формате .cer, кодировка DER или PEM — оба
 *    поддерживаются [CertificateFactory]);
 * 2) положить его как ресурс приложения, например
 *    `app/src/main/res/raw/russian_trusted_root_ca.cer`;
 * 3) передать `context.resources.openRawResource(R.raw.russian_trusted_root_ca)`
 *    в [create] при построении httpClient для [GigaChatProvider]/[GigaChatAuthenticationManager].
 *
 * Если устройство/сеть работает и без этого сертификата (например, на части
 * корпоративных сетей системное доверие уже обновлено) — можно передать
 * `additionalCaCertInputStream = null`, тогда используется обычный системный
 * TrustManager, как и для остальных провайдеров.
 */
object GigaChatHttpClientFactory {

    fun create(
        additionalCaCertInputStream: InputStream?,
        connectTimeoutSeconds: Long = 10
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            // Тайм-аут конкретного запроса контролируется withTimeout(request.timeoutMs)
            // в BaseHttpLLMProvider — не через OkHttp readTimeout (§12: "индивидуальный
            // тайм-аут модели").
            .readTimeout(0, TimeUnit.SECONDS)

        if (additionalCaCertInputStream != null) {
            val (sslSocketFactory, trustManager) = buildTrustingBothSystemAndAdditionalCa(additionalCaCertInputStream)
            builder.sslSocketFactory(sslSocketFactory, trustManager)
        }

        return builder.build()
    }

    /**
     * Строит SSLContext, который доверяет ОДНОВРЕМЕННО:
     * - всем системным корневым сертификатам Android (чтобы не сломать доверие
     *   к обычным публичным CA для прочих запросов этого же клиента);
     * - дополнительному сертификату из [additionalCaCertInputStream].
     *
     * Технически: системные доверенные сертификаты копируются в новый, пустой
     * KeyStore вместе с дополнительным CA, и TrustManagerFactory строится поверх
     * этого объединённого KeyStore — так добавление одного CA не отменяет
     * остальное системное доверие (частая ошибка — заменить TrustManager
     * целиком только дополнительным сертификатом).
     */
    private fun buildTrustingBothSystemAndAdditionalCa(
        additionalCaCertInputStream: InputStream
    ): Pair<SSLSocketFactory, X509TrustManager> {
        val certificateFactory = CertificateFactory.getInstance("X.509")
        val additionalCas = additionalCaCertInputStream.use { input ->
            certificateFactory.generateCertificates(input).filterIsInstance<X509Certificate>()
        }
        require(additionalCas.isNotEmpty()) { "Дополнительный файл не содержит сертификатов X.509" }
        additionalCas.forEach(X509Certificate::checkValidity)

        // Системные доверенные сертификаты — через TrustManagerFactory, инициализированный
        // с null KeyStore (по умолчанию загружает системное хранилище Android).
        val systemTrustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        systemTrustManagerFactory.init(null as KeyStore?)
        val systemTrustManager = systemTrustManagerFactory.trustManagers
            .filterIsInstance<X509TrustManager>()
            .firstOrNull()
            ?: error("Системный X509TrustManager недоступен")

        val combinedKeyStore = KeyStore.getInstance(KeyStore.getDefaultType())
        combinedKeyStore.load(null, null)
        systemTrustManager.acceptedIssuers.forEachIndexed { index, cert ->
            combinedKeyStore.setCertificateEntry("system_$index", cert)
        }
        additionalCas.forEachIndexed { index, certificate ->
            combinedKeyStore.setCertificateEntry("additional_ca_$index", certificate)
        }

        val combinedTrustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        combinedTrustManagerFactory.init(combinedKeyStore)
        val combinedTrustManager = combinedTrustManagerFactory.trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf(combinedTrustManager), SecureRandom())

        return sslContext.socketFactory to combinedTrustManager
    }
}
