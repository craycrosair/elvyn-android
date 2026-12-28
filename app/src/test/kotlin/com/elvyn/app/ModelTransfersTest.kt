package com.elvyn.app

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.models.TransferProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ModelTransfersTest {
    init { TestTexts.useEnglish() }

    private val request = DownloadRequest("https://host/a.gguf", "Small model", catalogId = "small", sha256 = "ab")
    private val stored = AtomicReference<DownloadRequest?>(null)
    private val pauses: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    private val kept = AtomicInteger()
    private val released = AtomicInteger()
    private val installed: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val attempts = AtomicInteger()

    private fun model(name: String) = InstalledModel(
        id = name, catalogId = null, displayName = name, publisher = "", sourceLabel = "", filePath = "/m", fileSizeBytes = 1, sha256 = null, expectedSha256 = null,
        license = "", verificationState = ModelVerificationState.NOT_VERIFIED, verificationNote = "", metadata = null, installedAtMs = 1,
    )

    private fun at(bytes: Long) = TransferProgress(bytes, 1_000, ModelTransfers.DOWNLOADING)
    private val lost = ElvynResult.Err(ElvynError.NetworkError("Download failed", cause = SocketException("connection abort")))

    /** [attempt] gets its number, from 1. */
    private fun transfers(awaitConnection: suspend () -> Unit = {}, attempt: suspend (Int, (TransferProgress) -> Unit) -> ElvynResult<InstalledModel>) =
        ModelTransfers(
            scope = CoroutineScope(Dispatchers.Default),
            keeper = object : TransferKeeper {
                override fun keep(transfer: ModelTransfer) { kept.incrementAndGet() }
                override fun release() { released.incrementAndGet() }
            },
            load = stored::get,
            store = stored::set,
            download = { _, onProgress -> attempt(attempts.incrementAndGet(), onProgress) },
            install = { installed += it.displayName; ElvynResult.Ok(Unit) },
            awaitConnection = awaitConnection,
            pause = { pauses += it },
        )

    private fun ModelTransfers.awaitOutcome() = runBlocking { withTimeout(5_000) { outcome.first { it != null }!! } }
    private fun ModelTransfers.awaitPhase(phase: ModelTransfer.Phase) = runBlocking { withTimeout(5_000) { state.first { it?.phase == phase } } }
    private fun eventually(what: () -> Boolean) = runBlocking { withTimeout(5_000) { while (!what()) kotlinx.coroutines.delay(2) } }

    @Test
    fun aLostConnectionContinuesByItselfAndTheUserSeesNoError() {
        val back = CompletableDeferred<Unit>()
        val transfers = transfers(awaitConnection = { back.await() }) { n, show ->
            show(at(if (n == 1) 400 else 900))
            if (n == 1) lost else ElvynResult.Ok(model("Small model"))
        }
        assertTrue(transfers.startDownload(request))
        val waiting = transfers.awaitPhase(ModelTransfer.Phase.WAITING)!!
        assertEquals("What is there stays visible", 400L, waiting.progress!!.bytesTransferred)
        eventually { stored.get() == request }
        assertNull(transfers.outcome.value)

        back.complete(Unit)
        val outcome = transfers.awaitOutcome()
        assertFalse(outcome.isError)
        assertTrue("Coco is glad about it", outcome.arrived)
        assertEquals(listOf("Small model"), installed)
        assertNull(transfers.state.value)
        eventually { stored.get() == null }
    }

    @Test
    fun aDownloadGoesOnInANewProcess() {
        stored.set(request)
        val transfers = transfers { _, _ -> ElvynResult.Ok(model("Small model")) }
        assertEquals("Shown before anything runs", ModelTransfer.Phase.PAUSED, transfers.state.value!!.phase)
        assertFalse("One at a time", transfers.startDownload(request.copy(url = "https://host/b.gguf")))
        transfers.resume()
        transfers.awaitOutcome()
        assertEquals(listOf("Small model"), installed)
        assertEquals("Android must know about it again", 1, kept.get())
    }

    @Test
    fun whenAndroidStopsItNothingIsLost() {
        val transfers = transfers { n, show -> show(at(100)); if (n == 1) awaitCancellation() else ElvynResult.Ok(model("Small model")) }
        transfers.startDownload(request)
        eventually { transfers.state.value?.progress != null }
        transfers.pauseForSystem(connectionLost = false)
        assertEquals(ModelTransfer.Phase.PAUSED, transfers.state.value!!.phase)
        eventually { stored.get() == request }
        transfers.resume()
        transfers.resume()
        transfers.awaitOutcome()
        assertEquals("Resuming twice runs once", 2, attempts.get())
    }

    /** Android 14 takes a new job for a running download only while the app is on screen. */
    @Test
    fun openingTheAppAsksAndroidAgainToKeepARunningDownload() {
        val transfers = transfers { _, show -> show(at(100)); awaitCancellation() }
        transfers.onAppVisible()
        assertEquals("Nothing to keep", 0, kept.get())
        transfers.startDownload(request)
        eventually { transfers.state.value?.progress != null }
        transfers.onAppVisible()
        assertEquals(2, kept.get())
        assertEquals("It is not started twice", 1, attempts.get())
        transfers.pauseForSystem(connectionLost = true)
        transfers.onAppVisible()
        eventually { attempts.get() == 2 }
    }

    @Test
    fun cancelEndsItForGood() {
        val transfers = transfers { _, show -> show(at(100)); awaitCancellation() }
        transfers.startDownload(request)
        eventually { transfers.state.value?.progress != null && stored.get() != null }
        transfers.cancel()
        assertNull(transfers.state.value)
        assertFalse("No error, but nothing arrived either", transfers.outcome.value!!.let { it.isError || it.arrived })
        assertEquals(1, released.get())
        eventually { stored.get() == null }
        transfers.resume()
        assertNull(transfers.state.value)
        assertEquals(1, attempts.get())
    }

    /** A socket read does not notice Cancel for up to 30 seconds. Two jobs would then write the same file. */
    @Test
    fun aNewDownloadWaitsUntilTheCancelledOneHasClosedItsFile() {
        val stuck = CompletableDeferred<Unit>()
        val transfers = transfers { n, show ->
            if (n == 1) withContext(NonCancellable) { stuck.await(); show(at(700)) }
            ElvynResult.Ok(model("model $n"))
        }
        transfers.startDownload(request)
        eventually { attempts.get() == 1 }
        transfers.cancel()
        assertTrue(transfers.startDownload(request))
        Thread.sleep(50)
        assertEquals(1, attempts.get())
        stuck.complete(Unit)
        transfers.awaitOutcome()
        assertEquals("The cancelled one adds nothing", listOf("model 2"), installed)
    }

    @Test
    fun aProblemThatStaysIsReportedAtOnce() {
        for (error in listOf(ElvynError.NetworkError("Server returned HTTP 404", 404), ElvynError.StorageFull(2, 1), ElvynError.CorruptModel("SHA-256"), ElvynError.OfflineBlocked())) {
            attempts.set(0)
            val transfers = transfers { _, _ -> ElvynResult.Err(error) }
            transfers.startDownload(request)
            assertTrue(transfers.awaitOutcome().isError)
            assertEquals(error.toString(), 1, attempts.get())
            eventually { stored.get() == null }
        }
    }

    @Test
    fun aServerThatNeverWorksIsNotAskedForEver() {
        val transfers = transfers { _, show -> show(at(100)); lost }
        transfers.startDownload(request)
        transfers.awaitPhase(ModelTransfer.Phase.PAUSED)
        assertEquals(11, attempts.get())
        assertTrue("The user must learn why", transfers.awaitOutcome().isError)
        eventually { stored.get() == request }
        assertEquals("Paused, not over", "Paused: Small model", transfers.state.value!!.label)
    }

    @Test
    fun aSlowConnectionThatKeepsBreakingStillArrives() {
        val transfers = transfers { n, show -> show(at(n * 10L)); if (n < 40) lost else ElvynResult.Ok(model("Small model")) }
        transfers.startDownload(request)
        transfers.awaitOutcome()
        assertEquals(listOf("Small model"), installed)
        assertEquals("New bytes start the short waits again", setOf(1_000L), pauses.toSet())
    }

    @Test
    fun anImportIsNotStoredAndNotTriedAgain() {
        val transfers = transfers { _, _ -> error("no download") }
        assertTrue(transfers.startImport("file.gguf") { ElvynResult.Err(ElvynError.Unknown("Model import failed")) })
        assertTrue(transfers.awaitOutcome().isError)
        assertNull(stored.get())
        assertEquals(1, kept.get())
    }

    @Test
    fun theFactoryResetWaitsForTheFile() {
        val stuck = CompletableDeferred<Unit>()
        val transfers = transfers { _, _ -> withContext(NonCancellable) { stuck.await() }; lost }
        transfers.startDownload(request)
        eventually { attempts.get() == 1 }
        assertFalse(runBlocking { transfers.cancelAndAwait(20) })
        stuck.complete(Unit)
        assertTrue(runBlocking { transfers.cancelAndAwait(5_000) })
        eventually { stored.get() == null }
    }
}
