package com.originsnow.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.originsnow.config.ConfigKeys
import com.originsnow.config.SnowConfig
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

data class ServiceConnectionState(
    val connected: Boolean = false,
    val frameworkName: String = "Not connected",
    val frameworkVersion: String = "",
    val apiVersion: Int = 0,
    val scopeContainsLauncher: Boolean = false,
    val statusNote: String = "Enable OriginSnow in Vector / LSPosed with scope com.bbk.launcher2"
)

/**
 * Manages live synchronization between the Companion Settings App and the hooked com.bbk.launcher2
 * process via libxposed XposedService.getRemotePreferences(), with safe local SharedPreferences
 * fallback before the XposedService binder connects.
 */
object XposedServiceRepository {

    private val initialized = AtomicBoolean(false)

    private var localPrefs: SharedPreferences? = null
    @Volatile
    private var remotePrefs: SharedPreferences? = null
    @Volatile
    private var boundService: XposedService? = null

    private val _serviceState = MutableStateFlow(ServiceConnectionState())
    val serviceState: StateFlow<ServiceConnectionState> = _serviceState.asStateFlow()

    private val _config = MutableStateFlow(SnowConfig())
    val config: StateFlow<SnowConfig> = _config.asStateFlow()

    private val serviceListener = object : XposedServiceHelper.OnServiceListener {
        override fun onServiceBind(service: XposedService) {
            boundService = service
            try {
                val rPrefs = service.getRemotePreferences(ConfigKeys.PREFS_GROUP)
                remotePrefs = rPrefs

                // Hydrate from remote preferences if already populated; otherwise seed remote from local
                if (rPrefs.contains(ConfigKeys.ENABLED)) {
                    val synced = SnowConfig.fromPreferences(rPrefs)
                    _config.value = synced
                    localPrefs?.edit()?.let { SnowConfig.writeToPreferences(it, synced) }
                } else {
                    val current = _config.value
                    SnowConfig.writeToPreferences(rPrefs.edit(), current)
                }

                val hasLauncherScope = runCatching {
                    service.scope.contains(ConfigKeys.TARGET_LAUNCHER_PACKAGE)
                }.getOrDefault(false)

                val note = if (hasLauncherScope) {
                    "Live RemotePreferences active for ${ConfigKeys.TARGET_LAUNCHER_PACKAGE}"
                } else {
                    "Connected, but ${ConfigKeys.TARGET_LAUNCHER_PACKAGE} is not in module scope yet"
                }

                _serviceState.value = ServiceConnectionState(
                    connected = true,
                    frameworkName = service.frameworkName,
                    frameworkVersion = service.frameworkVersion,
                    apiVersion = service.apiVersion,
                    scopeContainsLauncher = hasLauncherScope,
                    statusNote = note
                )
                Log.i(
                    ConfigKeys.LOG_TAG,
                    "Bound XposedService: ${service.frameworkName} ${service.frameworkVersion} (API ${service.apiVersion})"
                )
            } catch (t: Throwable) {
                Log.w(ConfigKeys.LOG_TAG, "Error configuring bound XposedService", t)
                _serviceState.value = ServiceConnectionState(
                    connected = false,
                    frameworkName = "Service Error",
                    statusNote = "Fallback to local preferences (${t.message ?: "unknown error"})"
                )
            }
        }

        override fun onServiceDied(service: XposedService) {
            boundService = null
            remotePrefs = null
            _serviceState.value = ServiceConnectionState(
                connected = false,
                frameworkName = "Disconnected",
                statusNote = "XposedService disconnected — using local SharedPreferences fallback"
            )
            Log.w(ConfigKeys.LOG_TAG, "XposedService died")
        }
    }

    fun init(app: Application) {
        if (!initialized.compareAndSet(false, true)) return

        val prefs = app.getSharedPreferences(ConfigKeys.PREFS_GROUP, Context.MODE_PRIVATE)
        localPrefs = prefs
        _config.value = SnowConfig.fromPreferences(prefs)

        try {
            XposedServiceHelper.registerListener(serviceListener)
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "XposedServiceHelper.registerListener failed; running in local fallback mode", t)
            _serviceState.value = ServiceConnectionState(
                connected = false,
                frameworkName = "Standalone Mode",
                statusNote = "XposedService unavailable — activate module in Vector / LSPosed"
            )
        }
    }

    fun updateConfig(transform: (SnowConfig) -> SnowConfig) {
        val updated = transform(_config.value)
        _config.value = updated

        localPrefs?.let { lp ->
            runCatching { SnowConfig.writeToPreferences(lp.edit(), updated) }
                .onFailure { Log.w(ConfigKeys.LOG_TAG, "Failed writing local preferences", it) }
        }
        remotePrefs?.let { rp ->
            runCatching { SnowConfig.writeToPreferences(rp.edit(), updated) }
                .onFailure { Log.w(ConfigKeys.LOG_TAG, "Failed writing RemotePreferences", it) }
        }
    }

    fun resetToDefaults() {
        updateConfig { SnowConfig() }
    }
}
