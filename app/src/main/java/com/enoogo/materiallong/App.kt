package com.enoogo.materiallong

import android.app.Application
import com.enoogo.materiallong.di.AppComponent
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.domain.model.ScrollMode
import com.enoogo.materiallong.platform.CaptureRegionStore

import android.content.ComponentName
import android.content.pm.PackageManager
import com.enoogo.materiallong.service.capture.MaterialLongMediaProjectionService
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class App : Application() {
    val exportCoordinator by lazy { com.enoogo.materiallong.service.export.ExportCoordinator(this, appComponent.materialLongRepository) }
    private val draftTasks = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun queueDraftTask(task: suspend () -> Unit) { draftTasks.trySend(task) }
    fun persistCurrentDraft() { queueDraftTask { appComponent.materialLongRepository.persistCurrentDraft() } }

    lateinit var appComponent: AppComponent
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.enoogo.materiallong.platform.MaterialLongLogStore.init(this)
        appComponent = AppComponent(filesDir)
        // A tile or a restored accessibility service can start before MainActivity.
        val activity = ComponentName(this, com.enoogo.materiallong.ui.main.MainActivity::class.java)
        val prefs = getSharedPreferences(activity.shortClassName.removePrefix("."), MODE_PRIVATE)
        // Apply the new defaults once, including to installs where saving the
        // old region editor also saved its unchecked full-height switch.
        if (!prefs.getBoolean("capture_defaults_150", false)) {
            CaptureRegionStore.setFullHeightMode(this, true)
            prefs.edit().putString("scroll_mode", ScrollMode.CONTINUOUS.name)
                .putBoolean("capture_defaults_150", true).apply()
        }
        val repository = appComponent.materialLongRepository
        CaptureMode.entries.find { it.name == prefs.getString("capture_mode", null) }?.let(repository::setCaptureMode)
        ScrollMode.entries.find { it.name == prefs.getString("scroll_mode", null) }?.let(repository::setScrollMode)
        persistenceScope.launch {
            for (task in draftTasks) {
                try { task() } catch (error: Exception) { android.util.Log.e("DraftPersistence", "Draft operation failed", error) }
            }
        }
        configureComponentIsolation()
    }

    private fun configureComponentIsolation() {
        // Manual capture needs MediaProjection on every supported Android version.
        // Re-enable the component when upgrading a build which disabled it on API30+.
        // Automatic API30+ capture still uses the accessibility screenshot API.
        val component = ComponentName(this, MaterialLongMediaProjectionService::class.java)
        packageManager.setComponentEnabledSetting(
            component,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
