package app.horchestra

import app.horchestra.core.Mode
import app.horchestra.core.ProviderId
import app.horchestra.core.TaskType
import app.horchestra.routing.Classification
import app.horchestra.routing.QueryRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryRouterTest {
    private val all = ProviderId.entries.toList()

    @Test
    fun classifiesTaskTypes() {
        assertEquals(TaskType.CODE, QueryRouter.classify("Напиши функцию на Python для сортировки списка").taskType)
        assertEquals(TaskType.ANALYSIS, QueryRouter.classify("Сравни налоговые последствия регистрации ИП и ООО в РФ").taskType)
        assertEquals(TaskType.CREATIVE, QueryRouter.classify("Напиши стихотворение про осень").taskType)
        assertEquals(TaskType.FACTS, QueryRouter.classify("Какая столица Франции?").taskType)
    }

    @Test
    fun complexityStaysInRangeAndGrows() {
        val simple = QueryRouter.classify("Столица Франции?").complexity
        val hard = QueryRouter.classify(
            "Сравни архитектурные подходы микросервисов и монолита с учётом CAP-теоремы, при условии высокой нагрузки, " +
                "не более 3 узлов, в формате таблицы. Какие риски? Какие последствия?"
        ).complexity
        assertTrue(simple in 0.0..1.0)
        assertTrue(hard in 0.0..1.0)
        assertTrue(hard > simple)
    }

    @Test
    fun autoRoutingFollowsMatrix() {
        assertEquals(listOf(ProviderId.YANDEX), QueryRouter.select(Classification(TaskType.FACTS, 0.2), Mode.AUTO, all).providers)
        assertEquals(
            listOf(ProviderId.YANDEX, ProviderId.GIGACHAT),
            QueryRouter.select(Classification(TaskType.FACTS, 0.5), Mode.AUTO, all).providers,
        )
        assertEquals(
            listOf(ProviderId.DEEPSEEK, ProviderId.QWEN),
            QueryRouter.select(Classification(TaskType.CODE, 0.6), Mode.AUTO, all).providers,
        )
    }

    @Test
    fun veryComplexQueryUsesEveryone() {
        val s = QueryRouter.select(Classification(TaskType.CODE, 0.9), Mode.AUTO, all)
        assertEquals(all.toSet(), s.providers.toSet())
    }

    @Test
    fun modesAndAvailability() {
        val c = Classification(TaskType.ANALYSIS, 0.3)
        assertEquals(all, QueryRouter.select(c, Mode.EXPERT, all).providers)
        assertEquals(listOf(ProviderId.GIGACHAT), QueryRouter.select(c, Mode.FAST, all).providers)
        // ничего из рекомендованного недоступно → берём первый доступный
        val only = listOf(ProviderId.QWEN)
        val s = QueryRouter.select(c, Mode.AUTO, only)
        assertEquals(only, s.providers)
        assertTrue(s.skipped.keys.containsAll(listOf(ProviderId.GIGACHAT, ProviderId.YANDEX)))
    }

    @Test
    fun emptyAvailabilityGivesEmptySelection() {
        assertTrue(QueryRouter.select(Classification(TaskType.FACTS, 0.1), Mode.AUTO, emptyList()).providers.isEmpty())
    }
}
