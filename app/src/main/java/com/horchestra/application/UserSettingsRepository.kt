package com.horchestra.application

import android.content.Context
import com.horchestra.domain.RouteProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Persistent, validated user preferences consumed by the request pipeline. */
@Singleton
class UserSettingsRepository @Inject constructor(
    @ApplicationContext context: Context
) {
    private val preferences = context.getSharedPreferences("orchestration_settings", Context.MODE_PRIVATE)

    fun routeProfile(): RouteProfile = runCatching {
        RouteProfile.valueOf(preferences.getString(KEY_PROFILE, RouteProfile.ECONOMY.name) ?: RouteProfile.ECONOMY.name)
    }.getOrDefault(RouteProfile.ECONOMY)

    fun modelTimeoutMs(): Long =
        preferences.getInt(KEY_TIMEOUT_SECONDS, DEFAULT_TIMEOUT_SECONDS)
            .coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS).toLong() * 1_000L

    fun semanticRoutingEnabled(): Boolean = preferences.getBoolean(KEY_SEMANTIC_ENABLED, false)

    companion object {
        const val KEY_PROFILE = "route_profile"
        const val KEY_TIMEOUT_SECONDS = "model_timeout_seconds"
        const val KEY_SEMANTIC_ENABLED = "semantic_enabled"
        const val DEFAULT_TIMEOUT_SECONDS = 30
        const val MIN_TIMEOUT_SECONDS = 5
        const val MAX_TIMEOUT_SECONDS = 300
    }
}
