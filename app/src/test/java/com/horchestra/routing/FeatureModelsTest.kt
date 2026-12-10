package com.horchestra.routing

import com.horchestra.domain.Category
import org.junit.Assert.*
import org.junit.Test

class FeatureModelsTest {
    @Test fun `versioned lexical model ranks matching domain and is deterministic`() {
        val scorer = VersionedFeatureScorer()
        val first = scorer.score("Настройка Zabbix и SNMP для мониторинга сети")
        val second = scorer.score("Настройка Zabbix и SNMP для мониторинга сети")
        assertEquals(first.scoresByCategory, second.scoresByCategory)
        assertTrue(first.scoresByCategory.getValue(Category.TECHNICAL) > first.scoresByCategory.getValue(Category.CREATIVE))
        assertTrue(first.matchedFeatures.contains("zabbix"))
        assertTrue(scorer.modelVersion.isNotBlank())
    }

    @Test fun `structured complexity returns bounded features and positive weights`() {
        val (features, weights) = StructuredComplexityFeatureExtractor().extract(
            "Сначала сравни два варианта. Затем рассчитай стоимость: 12 + 15. Проверь ограничения и конфигурацию API."
        )
        assertTrue(features.isNotEmpty())
        assertTrue(features.values.all { it in 0.0..1.0 })
        assertTrue(weights.values.all { it >= 0.0 })
        assertTrue(weights.values.sum() > 0.0)
        assertTrue(features.getValue("multi_step") > 0.0)
        assertTrue(features.getValue("numeric_reasoning") > 0.0)
    }
}