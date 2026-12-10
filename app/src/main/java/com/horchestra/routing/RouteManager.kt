package com.horchestra.routing

import com.horchestra.domain.RouteMode
import com.horchestra.domain.RouteProfile
import com.horchestra.domain.Thresholds
import com.horchestra.providers.ModelInfo

/**
 * Результат выбора маршрута (§10). selectedModels — модели, вызываемые параллельно
 * (ParallelExecutor, §12); judgeModel заполняется только для MULTI_MODEL_JUDGE и
 * EXPERT_MODE (§10, §20).
 */
data class RouteSelection(
    val mode: RouteMode,
    val profile: RouteProfile,
    val selectedModels: List<ModelInfo>,
    val judgeModel: ModelInfo?,
    val usedExtendedRoute: Boolean
)

/**
 * RouteManager выбирает режим обработки (§10): Single/Dual/Multi Model (2-5),
 * Multi Model + Judge, Expert Mode (до 5 основных + арбитр). Профили: Economy,
 * Balanced, High Quality, Expert. Пользователь может вручную изменить
 * автоматический выбор — через [manualOverride].
 *
 * Важно: ТЗ фиксирует набор режимов/профилей и диапазон Multi Model (2–5, §10,
 * Thresholds.Execution), но НЕ специфицирует точный алгоритм автоматического
 * отображения (сложность × профиль × уверенность классификации) -> режим.
 * Реализация ниже — документированная эвристика по умолчанию, подлежащая
 * калибровке наравне с прочими "начальными" параметрами (аналогично §9.2, §31).
 */
interface RouteManager {
    fun selectRoute(
        complexity: ComplexityResult,
        classification: HybridClassificationResult,
        profile: RouteProfile,
        availableModels: List<ModelInfo>,
        manualOverride: RouteSelection? = null
    ): RouteSelection
}

class DefaultRouteManager : RouteManager {

    override fun selectRoute(
        complexity: ComplexityResult,
        classification: HybridClassificationResult,
        profile: RouteProfile,
        availableModels: List<ModelInfo>,
        manualOverride: RouteSelection?
    ): RouteSelection {
        if (manualOverride != null) return manualOverride // ручной выбор пользователя приоритетен (§10)

        require(availableModels.isNotEmpty()) { "Нет доступных моделей для выбора маршрута" }

        val extended = complexity.usesExtendedRoute
        val lowConfidenceOrAmbiguous = classification.classifiersDisagree ||
            classification.additionalCategories.isNotEmpty()

        // Базовое количество основных моделей по профилю; расширенный маршрут или
        // неоднозначная классификация повышают его в пределах Multi Model (2..5, §10).
        val baseCount = when (profile) {
            RouteProfile.ECONOMY -> if (extended) 2 else 1
            RouteProfile.BALANCED -> if (extended || lowConfidenceOrAmbiguous) 3 else 2
            RouteProfile.HIGH_QUALITY -> if (extended) 5 else 4
            RouteProfile.EXPERT -> 5
        }
        val count = baseCount.coerceIn(1, availableModels.size)
        val selected = availableModels.take(count)

        val mode = when {
            profile == RouteProfile.EXPERT -> RouteMode.EXPERT_MODE
            count == 1 -> RouteMode.SINGLE_MODEL
            count == 2 -> RouteMode.DUAL_MODEL
            profile == RouteProfile.HIGH_QUALITY && (extended || lowConfidenceOrAmbiguous) -> RouteMode.MULTI_MODEL_JUDGE
            else -> RouteMode.MULTI_MODEL
        }

        // Арбитр требуется для MULTI_MODEL_JUDGE и EXPERT_MODE (§10, §20); берём
        // следующую доступную модель, не входящую в основной набор, если она есть.
        val judgeModel = if (mode == RouteMode.MULTI_MODEL_JUDGE || mode == RouteMode.EXPERT_MODE) {
            availableModels.getOrNull(count) ?: selected.lastOrNull()
        } else null

        return RouteSelection(
            mode = mode,
            profile = profile,
            selectedModels = selected,
            judgeModel = judgeModel,
            usedExtendedRoute = extended
        )
    }
}
