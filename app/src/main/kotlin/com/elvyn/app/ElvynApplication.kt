package com.elvyn.app

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    /** How warm Android says the phone is: one of PowerManager's THERMAL_STATUS_ values. Always 0 before Android 10. */
    @Volatile
    var phoneHeat: Int = 0
        private set

    private val activityLock = Any()
    private val startedActivityTokens = mutableSetOf<Int>()

    val isInForeground: Boolean get() = synchronized(activityLock) { startedActivityTokens.isNotEmpty() }

    /** On screen the same words are shown by the app itself. */
    fun announce(outcome: TransferOutcome) {
        if (!isInForeground) TransferNotifications(this).finished(outcome)
    }

    /** The work of the night that runs right now. */
    @Volatile
    var nightWork: Job? = null

    fun announceNight(answered: Boolean) {
        if (isInForeground) return
        ReplyNotifications(this).ended(
            if (answered) say(R.string.the_answer_to_your_question_is_ready) to say(R.string.it_was_written_while_the_phone_was)
            else say(R.string.a_question_for_the_night_got_no) to say(R.string.open_the_chat_and_ask_it_again),
        )
    }

    /** The same for a reply that ended while the app was not on screen. */
    fun announceReply(reply: ActiveGenerationSnapshot?) {
        if (!isInForeground) replyNotice(reply)?.let(ReplyNotifications(this)::ended)
    }

    override fun onCreate() {
        super.onCreate()
        Texts.source = AndroidTexts(this)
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
                    nightWork?.cancel() // the phone's speed belongs to the user now
                    ReplyService.stop(this@ElvynApplication)
                    ReplyNotifications(this@ElvynApplication).clear()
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
                    if (container?.generationController?.isBusyNow == true) ReplyService.start(this@ElvynApplication)
                    // Android may close the app from now on.
                    container?.let { c -> appScope.launch { c.inferenceCoordinator.keepChat() } }
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                synchronized(activityLock) {
                    startedActivityTokens.remove(System.identityHashCode(activity))
                }
            }
        })
        watchPhoneHeat()
        initializeContainerAsync()
    }

    private fun watchPhoneHeat() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        // Tells the current value at once, and then every change.
        getSystemService(PowerManager::class.java)?.addThermalStatusListener(mainExecutor) { status ->
            phoneHeat = status
            container?.inferenceCoordinator?.setHeat(status)
        }
    }

    fun initializeContainerAsync() {
        _containerState.value = ContainerInitState.Initializing
        appScope.launch {
            try {
                val fresh = ElvynContainer(this@ElvynApplication, appScope, processInstanceId)
                val inForeground = isInForeground
                fresh.inferenceCoordinator.onAppForegroundChanged(inForeground)
                container = fresh
                fresh.inferenceCoordinator.setHeat(phoneHeat)
                _containerState.value = ContainerInitState.Ready(fresh)
                if (inForeground) fresh.transfers.resume()
            } catch (t: Throwable) {
                _containerState.value = ContainerInitState.Failed(
                    t.message ?: say(R.string.the_encrypted_storage_could_not_be_opened),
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
