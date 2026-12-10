package com.horchestra.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.horchestra.hods.presentation.GitConnectionScreen
import dagger.hilt.android.AndroidEntryPoint

/**
 * Точка входа UI.
 *
 * Экраны основного H-Orchestra по §27 (главный, диалоги, выбор моделей,
 * управление провайдерами, настройки, отчёты, безопасность, диагностика,
 * журнал ошибок) — ЕЩЁ НЕ реализованы, только данные/use-case готовы
 * (см. ConversationExportUseCase и т.д.).
 *
 * Экраны HODS по §13 ("Разработка ПО": Проекты/Репозитории/Задачи/Агенты/
 * Рабочие области/Изменения кода/Сборки/Тесты/PR/Артефакты/История/Настройки)
 * — реализован ТОЛЬКО "Репозитории" ([GitConnectionScreen]). Он временно
 * показывается как единственный экран приложения напрямую, БЕЗ навигации
 * между разделами — настоящая вкладочная/NavHost-структура для обоих
 * наборов экранов сразу (основной H-Orchestra + "Разработка ПО") —
 * отдельная, ещё не сделанная задача (Stage 7.2.11).
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    GitConnectionScreen()
                }
            }
        }
    }
}
