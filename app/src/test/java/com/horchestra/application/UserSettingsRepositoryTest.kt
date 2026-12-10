package com.horchestra.application

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.horchestra.domain.RouteProfile
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SettingsTestApplication::class)
class UserSettingsRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun clearPreferences() {
        context.getSharedPreferences("orchestration_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun defaultsAreSafeAndTimeoutIsBounded() {
        val settings = UserSettingsRepository(context)
        assertEquals(RouteProfile.ECONOMY, settings.routeProfile())
        assertEquals(30_000L, settings.modelTimeoutMs())
        context.getSharedPreferences("orchestration_settings", Context.MODE_PRIVATE)
            .edit().putInt("model_timeout_seconds", 999).commit()
        assertEquals(300_000L, settings.modelTimeoutMs())
    }

    @Test fun savedProfileAndTimeoutAreReadByNewRepositoryInstance() {
        context.getSharedPreferences("orchestration_settings", Context.MODE_PRIVATE)
            .edit().putString("route_profile", "HIGH_QUALITY").putInt("model_timeout_seconds", 75).commit()

        val settings = UserSettingsRepository(context)

        assertEquals(RouteProfile.HIGH_QUALITY, settings.routeProfile())
        assertEquals(75_000L, settings.modelTimeoutMs())
    }
}

class SettingsTestApplication : Application()
