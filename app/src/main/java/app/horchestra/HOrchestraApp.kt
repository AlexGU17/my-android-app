package app.horchestra

import android.app.Application
import android.content.Context
import app.horchestra.data.CertStore
import app.horchestra.data.HistoryStore
import app.horchestra.data.SettingsRepository
import app.horchestra.orchestrator.Orchestrator
import app.horchestra.providers.ProviderRegistry
import app.horchestra.security.SecretStore

class AppContainer(context: Context) {
    val secrets = SecretStore(context)
    val settings = SettingsRepository(context, secrets)
    val certs = CertStore(context)
    val history = HistoryStore(context)
    val registry = ProviderRegistry(settings, certs)
    val orchestrator = Orchestrator(registry, settings)
}

class HOrchestraApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
