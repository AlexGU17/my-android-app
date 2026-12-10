package com.horchestra.providers.common

import com.horchestra.providers.LLMRequest
import com.horchestra.providers.SupportedParameterRanges

/**
 * §4: Перед отправкой LLMRequest адаптер обязан валидировать temperature, topP,
 * maxOutputTokens и stopSequences по диапазонам и ограничениям конкретного
 * провайдера/модели. Неподдерживаемые параметры не передаются либо
 * преобразуются только по документированным правилам адаптера; недопустимые
 * значения отклоняются ДО сетевого вызова.
 */
class ParameterValidationException(message: String) : Exception(message)

object ParameterValidator {

    /**
     * Возвращает запрос, из которого удалены параметры вне диапазона провайдера
     * (clamp НЕ выполняется молча — значения вне диапазона являются ошибкой,
     * а не предметом тихой коррекции, если иное явно не задокументировано адаптером).
     */
    fun validate(request: LLMRequest, ranges: SupportedParameterRanges): LLMRequest {
        request.temperature?.let { t ->
            ranges.temperatureRange?.let { r ->
                if (t !in r) throw ParameterValidationException(
                    "temperature=$t вне диапазона провайдера $r"
                )
            }
        }
        request.topP?.let { p ->
            ranges.topPRange?.let { r ->
                if (p !in r) throw ParameterValidationException(
                    "topP=$p вне диапазона провайдера $r"
                )
            }
        }
        request.maxOutputTokens?.let { m ->
            ranges.maxOutputTokensRange?.let { r ->
                if (m !in r) throw ParameterValidationException(
                    "maxOutputTokens=$m вне диапазона провайдера $r"
                )
            }
        }
        val stopSequences = if (!ranges.supportsStopSequences && request.stopSequences != null) {
            // Неподдерживаемый параметр -> не передаётся (документированное правило адаптера).
            null
        } else {
            request.stopSequences
        }

        return if (stopSequences == request.stopSequences) request else request.copy(stopSequences = stopSequences)
    }
}
