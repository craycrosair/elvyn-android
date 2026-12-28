package com.elvyn.app

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.models.ModelCatalog
import com.elvyn.core.models.TransferProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.IOException

/** A download the user started. It is stored until it is finished or cancelled, so it survives the app being closed. */
@Serializable
data class DownloadRequest(
    val url: String,
    val name: String,
    /** Set for a model of the catalog, which knows the rest. */
    val catalogId: String? = null,
    val sha256: String? = null,
    /** Set when not a chat model is wanted, but the [com.elvyn.core.common.ExtraFile] with this id. */
    val extraFile: String? = null,
)

data class ModelTransfer(
    val name: String,
    val isDownload: Boolean,
    val phase: Phase,
    val progress: TransferProgress? = null,
) {
    enum class Phase {
        RUNNING,

        /** The connection is gone. The download goes on by itself. */
        WAITING,

        /** Nothing runs now. It goes on when Android starts it again or when the app is opened. */
        PAUSED,
    }

    val label: String
        get() = when {
            !isDownload -> "Importing $name"
            phase == Phase.WAITING -> "Waiting for a connection: $name"
            phase == Phase.PAUSED -> "Paused: $name"
            else -> "Downloading $name"
        }
}

data class TransferOutcome(val message: String, val isError: Boolean)

/** Tells Android that a transfer runs, so the app is neither frozen nor cut off from the network in the background. */
interface TransferKeeper {
    /** Also called again for a transfer that runs, when the app comes back to the screen. */
    fun keep(transfer: ModelTransfer)
    fun release()
}

/**
 * Runs one model transfer at a time, independent of any screen.
 *
 * A download that loses its connection, is stopped by Android or ends with the process continues where it was. Only
 * finishing, a problem that trying again cannot solve, or the user's Cancel ends it.
 */
class ModelTransfers(
    private val scope: CoroutineScope,
    private val keeper: TransferKeeper,
    private val load: () -> DownloadRequest?,
    private val store: (DownloadRequest?) -> Unit,
    private val download: suspend (DownloadRequest, (TransferProgress) -> Unit) -> ElvynResult<InstalledModel>,
    private val install: (InstalledModel) -> ElvynResult<Unit>,
    private val awaitConnection: suspend () -> Unit,
    /** Called with every outcome the user did not cause, for when no screen is there to show it. */
    private val announce: (TransferOutcome) -> Unit = {},
    private val pause: suspend (Long) -> Unit = ::delay,
) {
    private val lock = Any()
    private var request: DownloadRequest? = load()
    private var runner: Job? = null

    /** The last job, also after Cancel. The next one waits for it, because two would write the same file. */
    private var last: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val writer = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow(request?.let { ModelTransfer(it.name, isDownload = true, ModelTransfer.Phase.PAUSED) })
    val state: StateFlow<ModelTransfer?> = _state.asStateFlow()

    /** What the last transfer came to, until a screen has shown it. */
    private val _outcome = MutableStateFlow<TransferOutcome?>(null)
    val outcome: StateFlow<TransferOutcome?> = _outcome.asStateFlow()

    fun outcomeShown(shown: TransferOutcome) = _outcome.compareAndSet(shown, null)

    /** False when another transfer is not finished yet. */
    fun startDownload(wanted: DownloadRequest): Boolean = synchronized(lock) {
        if (_state.value != null) return false
        request = wanted
        save()
        begin(wanted)
        true
    }

    /** An import cannot be continued later, so [work] is not stored. */
    fun startImport(name: String, work: suspend ((TransferProgress) -> Unit) -> ElvynResult<InstalledModel>): Boolean = synchronized(lock) {
        if (_state.value != null) return false
        begin(ModelTransfer(name, isDownload = false, ModelTransfer.Phase.RUNNING)) {
            end(work(::show), "'%s' is on this phone now. Load it in Library to use it.")
        }
        true
    }

    /** Goes on with a download that was stopped by anything but the user. Does nothing when there is none or it runs. */
    fun resume() = synchronized(lock) {
        val left = request
        if (left != null && runner == null) begin(left)
    }

    /** The app is on screen. Only now does Android accept a new job for a download that runs without one. */
    fun onAppVisible() = synchronized(lock) {
        val now = _state.value
        if (now != null && request != null && runner != null) keeper.keep(now) else resume()
    }

    /** Android asked for the work to stop. The download is kept for [resume], which Android calls itself after a lost connection. */
    fun pauseForSystem(connectionLost: Boolean) = synchronized(lock) {
        if (request == null) return@synchronized
        runner?.cancel()
        runner = null
        _state.value = _state.value?.copy(phase = if (connectionLost) ModelTransfer.Phase.WAITING else ModelTransfer.Phase.PAUSED)
    }

    fun cancel() {
        val message = synchronized(lock) {
            if (_state.value == null) return
            val was = request
            clear()
            when {
                was == null -> "Import cancelled. Nothing was kept."
                was.sha256 != null -> "Download cancelled. Start it again to continue where it stopped."
                else -> "Download cancelled. Start it again with the same link to continue where it stopped, if the site allows that."
            }
        }
        keeper.release()
        _outcome.value = TransferOutcome(message, isError = false)
    }

    /** For the factory reset. False when a transfer still had its file open after [timeoutMs]. */
    suspend fun cancelAndAwait(timeoutMs: Long): Boolean {
        val open = synchronized(lock) {
            clear()
            last
        }
        keeper.release()
        _outcome.value = null
        return withTimeoutOrNull(timeoutMs) { open?.join(); true } ?: false
    }

    private fun clear() {
        runner?.cancel()
        runner = null
        if (request != null) {
            request = null
            save()
        }
        _state.value = null
    }

    /** Always writes the newest value, one write at a time, so an old one can never come last. */
    private fun save() {
        scope.launch(writer) {
            try { store(synchronized(lock) { request }) } catch (_: Exception) { /* The database may be closing. */ }
        }
    }

    private fun begin(wanted: DownloadRequest) =
        begin(ModelTransfer(wanted.name, isDownload = true, ModelTransfer.Phase.RUNNING, _state.value?.progress)) { runDownload(wanted) }

    private fun begin(transfer: ModelTransfer, work: suspend Run.() -> Unit) {
        val before = last
        val job = scope.launch(start = CoroutineStart.LAZY) {
            before?.join()
            val run = Run(coroutineContext[Job]!!)
            try {
                run.work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                run.end(ElvynResult.Err(ElvynError.Unknown("The transfer failed: ${e.message}", e)), "")
            }
        }
        runner = job
        last = job
        _state.value = transfer
        _outcome.value = null
        keeper.keep(transfer)
        job.start()
    }

    /** What a job may do while it is the current one. After Cancel it may still write to its file, but nothing it says counts. */
    private inner class Run(private val job: Job) {
        private fun ifCurrent(block: () -> Unit) = synchronized(lock) { if (runner === job) block() }

        fun show(progress: TransferProgress) = ifCurrent {
            _state.value = _state.value?.copy(phase = ModelTransfer.Phase.RUNNING, progress = progress)
        }

        private fun waiting() = ifCurrent { _state.value = _state.value?.copy(phase = ModelTransfer.Phase.WAITING) }

        private fun giveUpForNow(error: ElvynError) = ifCurrent {
            runner = null
            _state.value = _state.value?.copy(phase = ModelTransfer.Phase.PAUSED)
            tell(TransferOutcome("The download is paused: ${error.message} Tap Continue in Library to try again.", isError = true))
        }

        private fun tell(outcome: TransferOutcome) {
            _outcome.value = outcome
            announce(outcome)
        }

        /** [success] has a place for the name of the model. */
        fun end(result: ElvynResult<InstalledModel>, success: String) = ifCurrent {
            val saved = when (result) {
                is ElvynResult.Ok -> install(result.value)
                is ElvynResult.Err -> result
            }
            clear()
            tell(
                when (saved) {
                    is ElvynResult.Ok -> TransferOutcome(success.format((result as ElvynResult.Ok).value.displayName), isError = false)
                    is ElvynResult.Err -> TransferOutcome(saved.error.message, isError = true)
                },
            )
        }

        suspend fun runDownload(wanted: DownloadRequest) {
            var furthest = -1L
            var failures = 0
            while (true) {
                val result = download(wanted) { p ->
                    // Only new bytes count. Otherwise a server that always fails at the same place would be asked for ever.
                    if (p.phase == DOWNLOADING && p.bytesTransferred > furthest) {
                        if (furthest >= 0L) failures = 0
                        furthest = p.bytesTransferred
                    }
                    show(p)
                }
                if (result !is ElvynResult.Err || !worthRetrying(result.error)) {
                    return end(
                        result,
                        when {
                            wanted.extraFile == ModelCatalog.MEANING.id -> "Search now also finds what you mean. It reads your old chats while the phone is idle."
                            wanted.extraFile != null -> "'%s' can see photos now."
                            wanted.sha256 != null -> "'%s' is on this phone now, and the file is the original. Load it in Library to use it."
                            else -> "'%s' is on this phone now. Load it in Library to use it."
                        },
                    )
                }
                if (failures >= RETRY_AFTER_MS.size) return giveUpForNow(result.error)
                waiting()
                pause(RETRY_AFTER_MS[failures++])
                awaitConnection()
            }
        }
    }

    companion object {
        const val DOWNLOADING = "DOWNLOADING"

        /** About five minutes in all, with a working connection. After that the server is the problem. */
        private val RETRY_AFTER_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L, 20_000L, 30_000L, 60_000L, 60_000L, 60_000L, 60_000L)
        private val BUSY = setOf(408, 425, 429, 500, 502, 503, 504)

        /** A lost connection or a busy server. A missing file, a wrong digest or a full disk stays wrong. */
        fun worthRetrying(error: ElvynError): Boolean =
            error is ElvynError.NetworkError && (error.cause is IOException || error.httpStatus in BUSY)
    }
}
