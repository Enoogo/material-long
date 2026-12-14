package com.enoogo.materiallong

import android.app.Application
import com.enoogo.materiallong.di.AppComponent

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
