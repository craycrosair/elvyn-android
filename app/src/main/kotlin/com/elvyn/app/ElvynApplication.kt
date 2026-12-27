package com.elvyn.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface ContainerInitState {
    data object Initializing : ContainerInitState
    data class Ready(val container: ElvynContainer) : ContainerInitState
    data class Failed(val message: String) : ContainerInitState
}

/**
 * Process root owning the async container bootstrap, foreground/background lifecycle tracking,
 * and honest memory-pressure telemetry.
 *
 * Startup contract:
 * - Zero synchronous Keystore, SQLCipher, GGUF parsing, or llama.cpp loading inside onCreate().
 * - First Compose frame renders immediately while ElvynContainer initializes on Dispatchers.IO.
 *
 * Residency contract:
 * - Backgrounding or legacy LRU trim callbacks NEVER unload the resident model.
 * - Android still controls process lifetime under system memory pressure.
 */
class ElvynApplication : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _containerState = MutableStateFlow<ContainerInitState>(ContainerInitState.Initializing)
    val containerState: StateFlow<ContainerInitState> = _containerState.asStateFlow()

    @Volatile
    var container: ElvynContainer? = null
        private set

    /**
     * Unique identity generated once per OS process lifetime.
     * Prevents PID-reuse false positives when detecting whether a prior process died with a loaded model.
     */
    val processInstanceId: String = UUID.randomUUID().toString()

    private val activityLock = Any()
    private val startedActivityTokens = mutableSetOf<Int>()

    private val isInForeground: Boolean get() = synchronized(activityLock) { startedActivityTokens.isNotEmpty() }

    /** On screen the same words are shown by the app itself. */
    fun announce(outcome: TransferOutcome) {
        if (!isInForeground) TransferNotifications(this).finished(outcome)
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                val becameForeground = synchronized(activityLock) {
                    val wasEmpty = startedActivityTokens.isEmpty()
                    startedActivityTokens.add(System.identityHashCode(activity))
                    wasEmpty
                }
                if (becameForeground) {
                    container?.inferenceCoordinator?.onAppForegroundChanged(true)
                    container?.transfers?.onAppVisible()
                }
            }
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                val becameBackground = synchronized(activityLock) {
                    startedActivityTokens.remove(System.identityHashCode(activity))
                    startedActivityTokens.isEmpty() && !activity.isChangingConfigurations
                }
                if (becameBackground) {
                    container?.inferenceCoordinator?.onAppForegroundChanged(false)
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                synchronized(activityLock) {
                    startedActivityTokens.remove(System.identityHashCode(activity))
                }
            }
        })
        initializeContainerAsync()
    }

    fun initializeContainerAsync() {
        _containerState.value = ContainerInitState.Initializing
        appScope.launch {
            try {
                val fresh = ElvynContainer(this@ElvynApplication, appScope, processInstanceId)
                val inForeground = isInForeground
                fresh.inferenceCoordinator.onAppForegroundChanged(inForeground)
                container = fresh
                _containerState.value = ContainerInitState.Ready(fresh)
                if (inForeground) fresh.transfers.resume()
            } catch (t: Throwable) {
                _containerState.value = ContainerInitState.Failed(
                    t.message ?: "Failed to initialize encrypted local storage.",
                )
            }
        }
    }

    /**
     * Replaces the container after a completed Factory Reset so the user lands cleanly
     * back on fresh onboarding with a new encrypted database and Keystore key.
     */
    fun reinitializeAfterFactoryReset() {
        container = null
        initializeContainerAsync()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Record memory pressure for honest diagnostics WITHOUT unloading the resident model.
        // Android terminates background processes itself if physical RAM is needed; ELVYN
        // detects process reclamation accurately as EVICTED_BY_SYSTEM on the next launch.
        container?.inferenceCoordinator?.recordMemoryTrim(level)
    }

    override fun onTerminate() {
        super.onTerminate()
        container?.inferenceCoordinator?.close()
    }
}
