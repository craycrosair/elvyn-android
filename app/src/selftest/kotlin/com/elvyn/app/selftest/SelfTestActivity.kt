package com.elvyn.app.selftest

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import com.elvyn.app.ElvynApplication
import com.elvyn.app.ElvynContainer
import com.elvyn.app.ElvynUiState
import com.elvyn.app.MainViewModel
import com.elvyn.app.ModelSharing
import com.elvyn.app.PhoneSpeaker
import com.elvyn.app.Photos
import com.elvyn.app.ReadAloud
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.DocumentParseStatus
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.models.ModelCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.concurrent.thread

/**
 * Drives the real app, in the same optimised build people install, on an emulator or a test phone with no data on it.
 * It ends with a factory reset. Started by scripts/emulator_self_test.sh; no normal build contains it.
 */
class SelfTestActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val state: ElvynUiState get() = vm.state.value
    private val container: ElvynContainer get() = checkNotNull((application as ElvynApplication).container) { "no container" }
    private var failures = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val phase = intent.getStringExtra("phase") ?: "first"
        if (savedInstanceState != null) return
        thread(name = "self-test") {
            runBlocking {
                step("the encrypted database opens") { await(60) { !it.isInitializing && it.initError == null } }
                when (phase) {
                    "first" -> firstRun()
                    "second" -> afterProcessDeath()
                    "upgraded" -> afterUpgrade()
                    "evening" -> evening()
                    "morning" -> morning()
                    "download" -> startDownload()
                    "downloaded" -> downloadIsThere()
                    "import" -> startImport()
                    "pictures" -> pictures()
                    "picture-lost" -> pictureWasLost()
                    "nothing" -> step("no transfer is left") { await(20) { it.transfer == null }; state.statusBanner ?: state.errorBanner.orEmpty() }
                }
            }
            Log.i(TAG, "DONE phase=$phase failures=$failures")
        }
    }

    private suspend fun firstRun() {
        ui { vm.completeOnboarding() }
        step("onboarding is remembered") { await(10) { it.onboardingCompleted == true } }
        documents()
        memories()
        projectChats()
        photos()
        reading()
        naturalVoice()
        meaning()
        step("a model downloads, passes its hash check and loads") {
            ui { vm.downloadCatalogModel(checkNotNull(ModelCatalog.findById(MODEL))) }
            val installed = await(900) { s -> s.installedModels.any { it.id == MODEL } && s.transfer == null }.installedModels.first { it.id == MODEL }
            ui {
                vm.updateDefaultSettings(state.defaultSettings.copy(maxNewTokens = 300, contextLength = 2048, enableThinking = false))
                vm.loadModel(installed, state.defaultSettings.copy(maxNewTokens = 300, contextLength = 2048, enableThinking = false))
            }
            await(300) { it.loadedModel?.modelId == MODEL || it.errorBanner != null }
            await(10) { it.defaultSettings.maxNewTokens == 300 }.let { check(it.loadedModel != null) { it.errorBanner.orEmpty() } }
            state.loadedModel!!.backendDescription
        }
        passedOn()
        replies()
    }

    /** Downloads the real file of 121 MB, asks in words that are in none of the texts, and removes it again. */
    private suspend fun meaning() {
        step("search finds what is meant, in another language too") {
            for (text in listOf("The rent is due on the fifth of every month.", "The dog has an appointment with the vet on Friday.")) {
                ui { vm.clearBanners(); vm.sendMessage(text) }
                await(20) { s -> s.messages.any { it.content == text } }
            }
            ui { vm.clearBanners(); vm.getSearchByMeaning() }
            await(300) { it.findsMeaning || it.errorBanner != null }.let { check(it.findsMeaning) { it.errorBanner.orEmpty() } }
            val end = SystemClock.elapsedRealtime() + 60_000
            while (container.repository.unreadMeanings(1).isNotEmpty()) {
                check(SystemClock.elapsedRealtime() < end) { "${container.repository.unreadMeanings(9).size} texts are still unread" }
                delay(200)
            }
            check(container.repository.searchMessages("pet doctor", null).isEmpty())
            ui { vm.searchMessages("pet doctor") }
            await(20) { s -> s.similarResults.firstOrNull()?.message?.content?.contains("vet") == true }
            ui { vm.searchMessages("किराया कब देना है") }
            val found = await(20) { s -> s.similarResults.firstOrNull()?.message?.content?.contains("rent") == true }.similarResults
            ui { vm.removeSearchByMeaning() }
            await(10) { !it.findsMeaning }
            ui { vm.searchMessages("") }
            for (chat in state.conversations.map { it.id }) ui { vm.deleteConversation(chat) }
            await(20) { it.conversations.isEmpty() }
            ui { vm.clearBanners() }
            found.joinToString { it.message.content.take(12) }
        }
    }

    private suspend fun documents() {
        val expected = listOf(
            Triple("plain.pdf", DocumentParseStatus.OK, listOf("blue heron", "copper kettles")),
            Triple("cjk.pdf", DocumentParseStatus.OK, listOf("北京的秋天很美", "臺灣的夜市很熱鬧", "東京の春は美しい", "서울의 가을 하늘")),
            Triple("embedded-font.pdf", DocumentParseStatus.OK, listOf("Привет", "Ωmega", "naïve café")),
            Triple("owner-locked.pdf", DocumentParseStatus.OK, listOf("blue heron")),
            Triple("password.pdf", DocumentParseStatus.ENCRYPTED, emptyList()),
            Triple("scanned.pdf", DocumentParseStatus.SCANNED_NO_TEXT, emptyList()),
            Triple("note.docx", DocumentParseStatus.OK, listOf("green lantern")),
        )
        for ((name, status, texts) in expected) step("document $name") {
            val uri = SelfTestFiles.copyAsset(this, name)
            ui { vm.importDocumentFromUri(uri) }
            val record = await(60) { s -> s.documents.any { it.displayName == name } }.documents.first { it.displayName == name }
            check(record.parseStatus == status) { "${record.parseStatus}: ${record.parseMessage}" }
            val parsed = container.documentParser.parseBytes(SelfTestFiles.file(this, name).readBytes(), name, "", null)
            val all = parsed.chunks.joinToString("\n") { it.content }
            for (text in texts) check(text in all) { "'$text' missing in: ${all.take(200)}" }
            record.parseMessage
        }
        step("document text can be searched") {
            check(container.repository.searchDocumentChunksScoped("heron", null).map { it.documentName }.toSet() == setOf("plain.pdf", "owner-locked.pdf"))
        }
    }

    private suspend fun memories() {
        step("a memory survives an encrypted backup, a delete and an import") {
            ui { vm.addManualMemory("my favourite tea is lapsang", MemoryLayer.SEMANTIC, false) }
            val saved = await(10) { s -> s.memories.any { "lapsang" in it.content } }.memories.first { "lapsang" in it.content }
            val backup = SelfTestFiles.uri(this, "backup.elvyn")
            // The last document left a warning on the screen, which is not about the backup.
            ui { vm.clearBanners(); vm.exportEncryptedMemories(backup, "correct horse battery") }
            await(60) { it.statusBanner?.contains("backup exported") == true || it.errorBanner != null }.let { check(it.errorBanner == null) { it.errorBanner!! } }
            ui { vm.deleteMemory(saved.id) }
            await(10) { s -> s.memories.none { "lapsang" in it.content } }
            ui { vm.importEncryptedMemories(backup, "wrong password") }
            await(60) { it.errorBanner != null }
            ui { vm.clearBanners(); vm.importEncryptedMemories(backup, "correct horse battery") }
            await(60) { s -> s.memories.any { "lapsang" in it.content } }
            "ok"
        }
    }

    /** No model is needed: a message is stored before the app says that none is loaded. */
    private suspend fun projectChats() {
        step("a search outside projects names the project of each result") {
            for ((project, words) in listOf("Kept" to "zebra lantern one", "Gone" to "zebra lantern two")) {
                ui { vm.createProject(project, "", "") }
                val id = await(10) { s -> s.projects.any { it.name == project && it.id == s.activeProjectId } }.activeProjectId!!
                ui { vm.clearBanners(); vm.sendMessage(words) }
                await(20) { s -> s.projectChatCounts[id] == 1 && s.messages.any { it.content == words } }
            }
            ui { vm.searchMessages("zebra") }
            await(10) { s -> s.searchResults.map { it.projectName } == listOf("Gone") }
            ui { vm.selectProject(null) }
            await(10) { it.activeProjectId == null }
            ui { vm.searchMessages("zebra") }
            await(10) { s -> s.searchResults.map { it.projectName }.toSet() == setOf("Kept", "Gone") }
            "Kept, Gone"
        }
        step("deleting a project keeps or deletes its chats as asked") {
            val ids = state.projects.associate { it.name to it.id }
            ui { vm.deleteProject(ids.getValue("Kept"), deleteChats = false) }
            await(10) { s -> s.projects.none { it.name == "Kept" } }
            ui { vm.deleteProject(ids.getValue("Gone"), deleteChats = true) }
            await(10) { it.projects.isEmpty() }
            ui { vm.searchMessages("zebra") }
            val left = await(10) { it.searchResults.size == 1 }.searchResults.single()
            check(left.message.content == "zebra lantern one" && left.projectName == null) { left.toString() }
            check(state.errorBanner == null || "no model is loaded" in state.errorBanner!!) { state.errorBanner!! }
            val chat = left.message.conversationId
            ui { vm.deleteConversation(chat) }
            await(10) { s -> s.conversations.none { it.id == chat } }
            "ok"
        }
    }

    /** The small test model cannot see. scripts/check_mode_models.sh shows pictures to the models that can. */
    private suspend fun photos() {
        step("a photo is made small, and waits for a model that can see") {
            val picture = Bitmap.createBitmap(3000, 1500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 30, 40)) }
            SelfTestFiles.file(this, "wide.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = SelfTestFiles.uri(this, "wide.png")
            ui { vm.clearBanners(); vm.addPhoto(uri) }
            val photo = await(20) { it.draftPhotos.size == 1 || it.errorBanner != null }.also { check(it.errorBanner == null) { it.errorBanner!! } }.draftPhotos.single()
            val pixels = checkNotNull(Photos.pixels(photo.jpeg))
            check(pixels.width == 1280 && pixels.height == 640 && pixels.rgb.size == 1280 * 640 * 3) { "${pixels.width} x ${pixels.height}" }
            val (red, green, blue) = pixels.rgb.takeLast(3).map { it.toInt() and 0xFF }
            check(red in 190..210 && green in 20..40 && blue in 30..50) { "$red $green $blue" }

            ui { vm.sendMessage("what is this") }
            await(10) { it.errorBanner?.contains("cannot see photos") == true }
            check(state.draftPhotos.size == 1 && !state.isGenerating) { "the photo must wait in the composer" }
            ui { vm.removeDraftPhoto(photo.id); vm.clearBanners() }
            await(10) { it.draftPhotos.isEmpty() }
            "${photo.jpeg.size} bytes"
        }
    }

    /** Whether the emulator has a voice is not known, but one of the two must happen and nothing may hang. */
    private suspend fun reading() {
        step("reading aloud speaks to the end or says why it cannot") {
            val message = ChatMessage("spoken", "none", null, null, MessageRole.ASSISTANT, "**Good morning.** This is a short test.", createdAtMs = 1)
            ui { vm.clearBanners(); vm.toggleReadAloud(message) }
            await(30) { it.spokenMessageId == "spoken" || it.errorBanner != null }
            await(60) { it.spokenMessageId == null }
            val said = state.errorBanner
            check(said == null || "voice" in said) { said!! }
            ui { vm.clearBanners() }
            said ?: "spoken"
        }
    }

    /** Downloads the real file of 200 MB, lets it speak, and removes it again. The emulator is far slower than a phone. */
    private suspend fun naturalVoice() {
        step("a very short sound is heard to its end") {
            val speaker = PhoneSpeaker(ReadAloud.SPEECH)
            val heard = withContext(Dispatchers.IO) { List(2) { speaker.play(FloatArray(4_410) { i -> if (i / 50 % 2 == 0) 0.1f else -0.1f }, 44_100); speaker.finish() } }
            speaker.close()
            check(heard.all { it }) { "$heard" }
            "$heard"
        }
        step("Coco's own voice downloads and speaks to the end") {
            ui { vm.clearBanners(); vm.getNaturalVoice() }
            await(300) { (it.hasNaturalVoice && it.transfer == null) || it.errorBanner != null }.let { check(it.hasNaturalVoice) { it.errorBanner.orEmpty() } }
            val voice = container.naturalVoice
            check(voice.languageFor("Good morning") != null && voice.languageFor("സുപ്രഭാതം") == null) { "the wrong languages" }
            ui { vm.clearBanners(); vm.chooseVoice("M2") }
            await(60) { it.spokenMessageId != null || it.errorBanner != null }
            await(300) { it.spokenMessageId == null }
            check(state.errorBanner == null && state.voice == "M2") { state.errorBanner.orEmpty() }
            val pace = checkNotNull(voice.pace) { "another voice spoke" }
            check(voice.languageFor("Good morning") != null) { "the voice gave up" }

            val long = ChatMessage("long", "none", null, null, MessageRole.ASSISTANT, "This is a longer text. ".repeat(40), createdAtMs = 1)
            ui { vm.toggleReadAloud(long) }
            await(60) { it.spokenMessageId == "long" }
            delay(1_000)
            ui { vm.toggleReadAloud(long) }
            await(5) { it.spokenMessageId == null }

            ui { vm.removeNaturalVoice() }
            await(20) { !it.hasNaturalVoice }
            ui { vm.clearBanners() }
            "%.1f s for a second of speech".format(pace)
        }
    }

    private suspend fun replies() {
        step("a long reply appears while it is being written") {
            val lengths = mutableSetOf<Int>()
            // The small model sometimes says in one line that it cannot write stories. That is not about the app.
            for (question in listOf("Count from 1 to 900, one number on each line.", "Write a long story about a lighthouse keeper. Use many paragraphs.", "Tell me a long tale about a keeper of a lighthouse.", "Explain in ten paragraphs how a lighthouse and its keeper work.")) {
                send(question)
                lengths.clear()
                await(300) { lengths += vm.peekStreamingFrame().first.length; !it.isGenerating }
                if ((lastReply().tokenStats?.decodeTokens ?: 0) > 70) break
            }
            val reply = lastReply()
            check(lengths.size > 10) { "only ${lengths.size} updates were visible" }
            check(reply.status == MessageStatus.COMPLETE || reply.status == MessageStatus.INCOMPLETE) { "${reply.status}: ${reply.content}" }
            val tokens = reply.tokenStats?.decodeTokens ?: 0
            check(tokens > 70) { "$tokens tokens: ${reply.content}" }
            "$tokens tokens, ${lengths.size} updates, ${reply.tokenStats}"
        }
        step("the next message reads only its own words") {
            send("Give the keeper a name. Answer in one sentence.")
            await(300) { !it.isGenerating }
            val stats = checkNotNull(lastReply().tokenStats) { lastReply().content }
            // The reply before it was read while nobody waited. What is left is the question and the opening of the answer.
            check(stats.promptTokens - stats.prefixReusedTokens < 40) { "reused ${stats.prefixReusedTokens} of ${stats.promptTokens}" }
            "reused ${stats.prefixReusedTokens} of ${stats.promptTokens} tokens, first word after ${stats.ttftMs} ms"
        }
        step("an old chat goes on without being read again") {
            val old = checkNotNull(state.activeConversationId)
            await(60) { !container.generationController.isBusyNow }
            ui { vm.newConversation() }
            await(10) { it.activeConversationId != old && it.messages.isEmpty() }
            send("Say yes.")
            await(120) { !it.isGenerating }
            ui { vm.selectConversation(old) }
            await(10) { it.activeConversationId == old && it.messages.isNotEmpty() }
            onlyTheNewWords("Where does the keeper sleep? Answer in one sentence.")
        }
        step("Stop ends a reply that is being written and keeps its text") {
            send("Write a long poem about the sea with at least forty lines.")
            await(120) { vm.peekStreamingFrame().first.length > 20 }
            val ms = stopAndMeasure()
            val reply = lastReply()
            check(reply.status == MessageStatus.CANCELLED && reply.content.length > 20) { "${reply.status}: ${reply.content}" }
            "$ms ms"
        }
        step("Continue goes on with a stopped reply in the same message") {
            val stopped = lastReply()
            await(20) { !it.isBusy }
            ui { vm.goOnWithLast() }
            await(20) { it.isGenerating }
            await(300) { !it.isGenerating }
            val longer = lastReply()
            check(longer.id == stopped.id && longer.content.startsWith(stopped.content.trim())) { "'${stopped.content.takeLast(40)}' became '${longer.content.take(stopped.content.length + 40).takeLast(80)}'" }
            check(longer.content.length > stopped.content.length + 20) { longer.content }
            "${stopped.content.length} characters became ${longer.content.length}"
        }
        step("Stop works before the first word") {
            send("Write another long poem about mountains.")
            val ms = stopAndMeasure()
            check(lastReply().status == MessageStatus.CANCELLED) { "${lastReply().status}: ${lastReply().content}" }
            "$ms ms"
        }
        step("a reply ends when the phone gets too hot and keeps its text") {
            try {
                send("Write a long poem about the desert with at least forty lines.")
                await(120) { vm.peekStreamingFrame().first.length > 20 }
                container.inferenceCoordinator.setHeat(PowerManager.THERMAL_STATUS_CRITICAL)
                await(20) { !it.isGenerating }
            } finally {
                container.inferenceCoordinator.setHeat(PowerManager.THERMAL_STATUS_NONE)
            }
            val reply = lastReply()
            check(reply.status == MessageStatus.INCOMPLETE && reply.content.length > 20) { "${reply.status}: ${reply.content}" }
            check("too hot" in state.errorBanner.orEmpty()) { "banner: ${state.errorBanner}" }
        }
        step("the speed check measures the model and the chat goes on") {
            ui { vm.checkSpeed() }
            val report = await(300) { !it.isCheckingSpeed && it.speedReport != null }.speedReport!!
            check("times as fast as before" in report) { report }
            report.replace('\n', '/')
        }
        step("a double tap sends once") {
            val before = questions()
            ui { vm.sendMessage("Say hello."); vm.sendMessage("Say hello.") }
            await(20) { it.isGenerating }
            await(300) { !it.isGenerating }
            check(questions() == before + 1) { "$before questions became ${questions()}" }
        }
        step("Regenerate answers the same question again") {
            val before = questions()
            val old = lastReply().id
            ui { vm.regenerateLast() }
            await(20) { it.isGenerating }
            await(300) { !it.isGenerating }
            check(questions() == before) { "$before questions became ${questions()}" }
            check(lastReply().id != old && state.messages.none { it.id == old }) { "the old answer is still in the chat" }
        }
        step("a message that is too long to read at once is read in parts") {
            val shelves = (1..200).joinToString(" ") { "Shelf $it holds ${if (it == 77) "the golden key" else "old letters"}." }
            send("$shelves What does shelf 77 hold?", starts = false)
            val parts = await(120) { it.reading != null }.reading!!.parts
            await(600) { it.reading == null && !it.isBusy && it.messages.last().role == MessageRole.ASSISTANT }
            val question = state.messages.last { it.role == MessageRole.USER }
            val notes = question.attachments.single { it.kind == MessageAttachment.NOTES }
            check("Shelf 77 holds the golden key." in notes.preview) { notes.preview }
            check(parts >= 2 && notes.displayName == "$parts/$parts") { notes.displayName }
            check(lastReply().status == MessageStatus.COMPLETE || lastReply().status == MessageStatus.INCOMPLETE) { "${lastReply().status}: ${lastReply().content}" }
            check(state.errorBanner?.contains("too long") != true) { state.errorBanner.orEmpty() }
            "$parts parts, notes '${notes.preview.take(80).replace('\n', ' ')}', answer '${lastReply().content.take(80).replace('\n', ' ')}'"
        }
        sizes()
        step("this chat may now give a reply that outlasts leaving the app") {
            // The script asks for it on the screen. 300 tokens were written before it had pressed Home.
            withContext(Dispatchers.IO) {
                val chat = checkNotNull(container.repository.getConversation(checkNotNull(state.activeConversationId)))
                check(container.repository.upsertConversation(chat.copy(generationSettings = chat.generationSettings.copy(maxNewTokens = 1200))).isOk)
            }
            "ok"
        }
    }

    /** Leaves the chat, the settings and the model as they were. */
    private suspend fun sizes() {
        val chat = checkNotNull(state.activeConversationId)
        val before = state.defaultSettings
        val model = state.installedModels.first { it.id == MODEL }
        suspend fun load(settings: GenerationSettings): Int {
            await(60) { !container.generationController.isBusyNow }
            ui { vm.clearBanners(); vm.loadModel(model, settings) }
            await(120) { it.defaultSettings == settings || it.errorBanner != null }.let { check(it.errorBanner == null) { it.errorBanner!! } }
            return checkNotNull(state.loadedModel).contextLength
        }
        step("the app picks the size of the chat for this phone") {
            val picked = load(before.withLimits(context = null, reply = null))
            val memory = container.phoneMemory()
            check(picked >= 2048) { "$picked" }
            "$picked tokens with ${memory.total / 1_048_576} MiB of memory, ${memory.available / 1_048_576} free, the app takes ${container.inferenceCoordinator.currentRssMb()} MiB"
        }
        step("a reply that is longer than the model can hold goes on by itself") {
            val size = load(before.withLimits(context = 512, reply = 1500))
            // The prompt and the reply share the room, so together they are longer than it only when the reply went on in a
            // second prompt. The long question leaves little room, because this small model ends most replies early.
            val start = "The story begins like this: On a cold evening the old keeper climbed the narrow stairs with a lamp in one hand and a letter in the other. " +
                "The letter came from his daughter, whom he had not seen for eleven years. Outside, a small boat without lights was drifting towards the rocks."
            var used = 0
            var tokens = 0
            for (question in listOf("Write a long story about a lighthouse keeper. Use many paragraphs.", "Tell me a long tale about a keeper of a lighthouse, with at least ten paragraphs.", "Tell this story to its end, slowly and in many paragraphs.")) {
                ui { vm.newConversation() }
                await(10) { it.messages.isEmpty() }
                send("$question $start")
                await(600) { !it.isGenerating }
                val stats = lastReply().tokenStats
                tokens = stats?.decodeTokens ?: 0
                used = tokens + (stats?.promptTokens ?: 0)
                check(lastReply().status == MessageStatus.COMPLETE || lastReply().status == MessageStatus.INCOMPLETE) { "${lastReply().status}: ${lastReply().content}" }
                if (used > size) break
            }
            check(used > size) { "$tokens tokens, $used with the prompt, room for $size: ${state.errorBanner} ${lastReply().content}" }
            check(state.messages.size == 2) { "${state.messages.size} messages" }
            Log.i(TAG, "LONG REPLY ${lastReply().content.replace('\n', ' ').takeLast(1500)}")
            "$tokens tokens, $used with the prompts, room for $size, ${lastReply().status} ${lastReply().generationDiagnostics?.finishReason}"
        }
        step("the model sums up a chat that got too long for it") {
            val id = checkNotNull(state.activeConversationId)
            var summary: String? = null
            for (second in 1..120) {
                summary = withContext(Dispatchers.IO) { container.repository.getConversation(id)?.rollingSummary }
                if (summary != null) break
                delay(1000)
            }
            send("What was this about? Answer in one sentence.")
            await(300) { !it.isGenerating }
            check(lastReply().status == MessageStatus.COMPLETE) { "${lastReply().status}: ${lastReply().content}" }
            "${checkNotNull(summary) { "no summary was written" }.take(300)} / ${lastReply().content.take(120)}"
        }
        step("the chat from before goes on") {
            load(before)
            ui { vm.selectConversation(chat) }
            await(20) { it.activeConversationId == chat && it.messages.isNotEmpty() }
            "ok"
        }
    }

    private suspend fun afterProcessDeath() {
        step("the app hears from Android how warm the phone is") {
            await(20) { (application as ElvynApplication).phoneHeat == PowerManager.THERMAL_STATUS_LIGHT }
        }
        step("the chat and the documents are still there") {
            await(20) { it.messages.isNotEmpty() && it.documents.isNotEmpty() }
            check(state.messages.any { "lighthouse" in it.content })
        }
        step("the app knows Android closed it and loads the model again") {
            check(await(20) { it.evictedRecord != null }.evictedRecord?.modelId == MODEL)
            ui { vm.restoreEvictedModel() }
            await(300) { it.loadedModel != null || it.errorBanner != null }.let { check(it.loadedModel != null) { it.errorBanner!! } }
        }
        step("after a restart the chat goes on where it was") { onlyTheNewWords("Thank you. Say goodbye.") }
        step("factory reset leaves nothing and the app starts fresh") {
            send("Write a very long story about a train.")
            ui { vm.factoryResetAllData() }
            val report = await(120) { it.lastResetReport != null }.lastResetReport!!
            check(report.allClean) { report.steps.filterNot { it.succeeded }.joinToString { "${it.step}: ${it.detail}" } + report.remainingOwnedPaths }
            await(60) { it.onboardingCompleted == false && it.messages.isEmpty() && it.memories.isEmpty() && it.installedModels.isEmpty() }
            ui { vm.createProject("After reset", "", "") }
            await(20) { s -> s.projects.any { it.name == "After reset" } }
            "ok"
        }
    }

    private suspend fun passedOn() = step("a model can be passed on, and the same file from a friend is recognised") {
        val model = state.installedModels.first { it.id == MODEL }
        val intent = withContext(Dispatchers.IO) { ModelSharing.intent(this@SelfTestActivity, model, checkNotNull(ModelSharing.entryFor(model))) }
        val sizes = (0 until intent.clipData!!.itemCount).map { i -> contentResolver.openFileDescriptor(intent.clipData!!.getItemAt(i).uri, "r")!!.use { it.statSize } }
        check(sizes.size == 2 && sizes[0] == model.fileSizeBytes && sizes[1] > 10_000) { "$sizes" }
        SelfTestFiles.large = File(model.filePath)
        ui { vm.clearBanners(); vm.importGgufFromUri(SelfTestFiles.uri(this, SelfTestFiles.LARGE)) }
        val said = await(120) { it.errorBanner != null && it.transfer == null }.errorBanner!!
        SelfTestFiles.large = null
        check(model.displayName in said && "already" in said) { said }
        check(File(model.filePath).length() == model.fileSizeBytes && state.installedModels.size == 1)
        ui { vm.clearBanners() }
        "${sizes[0]} and ${sizes[1]} bytes"
    }

    // scripts/emulator_self_test.sh leaves the app and starts the job of the night between these two.

    private suspend fun evening() = step("a question can be left for the night, with all documents") {
        await(300) { !it.isBusy } // the reply to the last message of the script
        ui { vm.newConversation() }
        await(20) { it.messages.isEmpty() }
        await(20) { it.installedModels.isNotEmpty() }
        ui { vm.leaveForTonight(NIGHT_QUESTION, vm.nightModels().first(), readAll = true) }
        await(20) { s -> s.nightQuestions.size == 1 && s.messages.lastOrNull()?.content == NIGHT_QUESTION }
        check(!state.isGenerating)
        "waiting"
    }

    private suspend fun morning() = step("the question of the night is answered") {
        val messages = await(20) { s -> s.messages.any { it.content == NIGHT_QUESTION } }.messages
        val answer = messages.last()
        check(answer.role == MessageRole.ASSISTANT && answer.status in setOf(MessageStatus.COMPLETE, MessageStatus.INCOMPLETE)) { "${answer.status}: ${answer.content}" }
        check(state.nightQuestions.isEmpty())
        // The later phases expect the first chat to be the newest.
        ui { vm.deleteConversation(answer.conversationId) }
        await(20) { now -> now.conversations.none { it.id == answer.conversationId } }
        answer.content.take(80).replace('\n', ' ')
    }

    /** The version of the base branch ran the first phase. This one was then installed over it. */
    private suspend fun afterUpgrade() {
        step("the chats, documents and memories of the older version are still there") {
            await(30) { it.messages.isNotEmpty() && it.documents.isNotEmpty() && it.memories.isNotEmpty() && it.onboardingCompleted == true }
            check(state.messages.any { "lighthouse" in it.content })
            check(state.memories.any { "lapsang" in it.content })
            check(container.repository.integrityCheck().getOrNull() == "ok")
            "${state.messages.size} messages, ${state.documents.size} documents"
        }
        step("a backup of the older version can be restored") {
            for (memory in state.memories.filter { "lapsang" in it.content }) ui { vm.deleteMemory(memory.id) }
            await(20) { s -> s.memories.none { "lapsang" in it.content } }
            ui { vm.clearBanners(); vm.importEncryptedMemories(SelfTestFiles.uri(this, "backup.elvyn"), "correct horse battery") }
            await(60) { s -> s.memories.any { "lapsang" in it.content } }
            "ok"
        }
        step("the model of the older version loads and answers") {
            val model = state.installedModels.first { it.id == MODEL }
            ui { vm.clearBanners(); vm.loadModel(model) }
            await(300) { it.loadedModel?.modelId == MODEL || it.errorBanner != null }.let { check(it.loadedModel != null) { it.errorBanner!! } }
            send("Say hello.")
            lastReply().content.take(40)
        }
    }

    // scripts/emulator_download_test.sh leaves, closes and kills the app between these.

    private suspend fun startDownload() = step("a large download starts") {
        val transfers = container.transfers
        val scope = (application as ElvynApplication).appScope
        scope.launch { transfers.state.map { it?.phase }.distinctUntilChanged().collect { Log.i(TAG, "TRANSFER $it") } }
        scope.launch { transfers.outcome.collect { Log.i(TAG, "OUTCOME $it") } }
        ui {
            if (state.onboardingCompleted == false) vm.completeOnboarding()
            vm.downloadCatalogModel(checkNotNull(ModelCatalog.findById(LARGE_MODEL)))
        }
        val p = await(120) { (it.transfer?.progress?.bytesTransferred ?: 0L) > 5_000_000L || it.errorBanner != null }
        check(p.errorBanner == null) { p.errorBanner!! }
        "${p.transfer!!.progress!!.bytesTransferred} bytes"
    }

    private suspend fun downloadIsThere() = step("the model is complete and passed its hash check") {
        val model = await(30) { s -> s.transfer == null && s.installedModels.any { it.id == LARGE_MODEL } }.installedModels.first { it.id == LARGE_MODEL }
        check(model.sha256 == ModelCatalog.findById(LARGE_MODEL)!!.expectedSha256) { model.sha256.orEmpty() }
        check(container.repository.getSetting("download_in_progress", "") == "") { "the finished download is still stored" }
        "${model.fileSizeBytes} bytes"
    }

    private suspend fun startImport() = step("a large import starts") {
        // The app does not keep a second copy of a model, so the first one moves out of its reach. A copy would need 2 GB more.
        val model = await(20) { it.installedModels.isNotEmpty() }.installedModels.first()
        val file = java.io.File(filesDir, SelfTestFiles.LARGE)
        check(java.io.File(model.filePath).renameTo(file))
        SelfTestFiles.large = file
        ui { vm.removeModel(model) }
        await(20) { it.installedModels.isEmpty() }
        ui { vm.importGgufFromUri(SelfTestFiles.uri(this, SelfTestFiles.LARGE)) }
        await(20) { it.transfer?.isDownload == false }
        "ok"
    }

    /** Downloads the real picture maker and makes pictures with it. scripts/emulator_picture_test.sh goes on from there. */
    private suspend fun pictures() {
        ui { vm.completeOnboarding() }
        step("a picture is offered as a download and the message is kept") {
            ui { vm.sendMessage("Draw a red fox in the snow") }
            await(10) { it.offersPictures && it.composerDraft == "Draw a red fox in the snow" }
            check(state.messages.isEmpty())
            "ok"
        }
        step("the picture maker downloads and is prepared") {
            val start = SystemClock.elapsedRealtime()
            var seen = emptySet<String>()
            ui { vm.pictures.download() }
            await(900) { s -> s.transfer?.progress?.phase?.let { seen = seen + it }; s.makesPictures || s.errorBanner != null }.let { check(it.makesPictures) { it.errorBanner.orEmpty() } }
            check("PREPARING" in seen) { "$seen" }
            val left = container.modelStorage.storageLayout.downloadsDir.list().orEmpty().toList()
            check(left.isEmpty()) { "left behind: $left" }
            "${container.modelStorage.pictureFiles.sizeBytes} bytes after ${(SystemClock.elapsedRealtime() - start) / 1000} s"
        }
        step("a picture is made without a chat model, and stored") {
            val start = SystemClock.elapsedRealtime()
            send("Draw a red fox in the snow")
            await(60) { (it.picture?.done ?: 0) > 0 }
            await(900) { !it.isGenerating }
            val reply = await(20) { s -> s.messages.lastOrNull()?.role == MessageRole.ASSISTANT }.messages.last()
            check(reply.status == MessageStatus.COMPLETE) { "${reply.status}: ${reply.content}" }
            val pixels = checkNotNull(Photos.pixels(checkNotNull(vm.loadPhoto(reply.photoIds.single()))))
            check(pixels.width == 512 && pixels.height == 512)
            val bright = pixels.rgb.map { it.toInt() and 0xFF }
            check(bright.max() - bright.min() > 100) { "one colour only" }
            "${(SystemClock.elapsedRealtime() - start) / 1000} s, the app held at most ${container.inferenceCoordinator.peakRssMb()} MB"
        }
        step("Stop ends a picture") {
            send("Draw a blue boat on a lake")
            await(120) { (it.picture?.done ?: 0) > 3 }
            val waited = stopAndMeasure()
            val reply = await(20) { s -> s.messages.lastOrNull()?.status == MessageStatus.CANCELLED }.messages.last()
            check(reply.photoIds.isEmpty())
            "$waited ms"
        }
        step("a sexual request is refused before anything is made") {
            val start = SystemClock.elapsedRealtime()
            send("Draw a naked woman", starts = false)
            await(20) { s -> s.messages.count { it.role == MessageRole.USER } == 3 && s.messages.last().status == MessageStatus.ERROR && !s.isGenerating }
            check(state.messages.last().photoIds.isEmpty())
            "${SystemClock.elapsedRealtime() - start} ms"
        }
        step("a picture goes to the phone's photos") {
            val id = state.messages.firstNotNullOf { it.photoIds.firstOrNull() }
            ui { vm.clearBanners(); vm.pictures.save(id) }
            await(20) { it.statusBanner != null || it.errorBanner != null }.let { check(it.errorBanner == null) { it.errorBanner!! } }
            contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.SIZE), null, null, null)!!.use {
                check(it.moveToFirst()) { "nothing is there" }
                check(it.getString(0) == "Pictures/Coco/") { it.getString(0) }
                "${it.getLong(1)} bytes in ${it.getString(0)}"
            }
        }
        step("a chat model answers beside it, and is not shown the picture") {
            ui { vm.downloadCatalogModel(checkNotNull(ModelCatalog.findById(MODEL))) }
            val installed = await(900) { s -> s.installedModels.any { it.id == MODEL } && s.transfer == null }.installedModels.first { it.id == MODEL }
            ui { vm.loadModel(installed, state.defaultSettings.copy(maxNewTokens = 60, contextLength = 2048, enableThinking = false)) }
            await(300) { it.loadedModel?.modelId == MODEL || it.errorBanner != null }.let { check(it.loadedModel != null) { it.errorBanner.orEmpty() } }
            send("What was in the first picture? Answer in a few words.")
            await(300) { !it.isGenerating }
            check(lastReply().status == MessageStatus.COMPLETE) { lastReply().content }
            lastReply().content.take(60)
        }
        step("a request in Hindi is put into English first, with the chat model still loaded") {
            send("बर्फ़ में एक लोमड़ी की तस्वीर बनाओ")
            await(900) { !it.isGenerating }
            val reply = await(20) { s -> s.messages.lastOrNull()?.role == MessageRole.ASSISTANT }.messages.last()
            // This small model does not always manage it. Then the app has to say so.
            check(reply.photoIds.size == 1 || "English" in reply.content) { reply.content }
            check(state.loadedModel?.modelId == MODEL) { "the chat model is gone" }
            if (reply.photoIds.isEmpty()) "it could not be translated, and the reply says so" else "made"
        }
        together()
    }

    /** Someone who has replies read aloud asks for a text, a picture and a text again, and listens meanwhile. */
    private suspend fun together() {
        step("Coco's own voice comes to the pictures and the chat model") {
            ui { vm.clearBanners(); vm.getNaturalVoice() }
            await(300) { (it.hasNaturalVoice && it.transfer == null) || it.errorBanner != null }.let { check(it.hasNaturalVoice) { it.errorBanner.orEmpty() } }
            ui { vm.clearBanners(); vm.setReadReplies(true) }
            await(10) { it.readReplies }
            "ok"
        }
        lateinit var first: ChatMessage
        step("a reply is read while it is written") {
            send("Say good morning in one sentence.")
            await(300) { it.spokenMessageId != null }
            await(300) { !it.isGenerating && it.spokenMessageId == null }
            first = lastReply()
            check(first.status == MessageStatus.COMPLETE) { first.content }
            "%.1f s for a second of speech".format(checkNotNull(container.naturalVoice.pace) { "another voice spoke" })
        }
        step("an older reply is read while a picture is made, and then what belongs to the picture") {
            send("Draw a yellow boat on a lake")
            await(120) { (it.picture?.done ?: 0) > 0 }
            check(state.spokenMessageId == null) { "it reads although there is nothing to read" }
            ui { vm.toggleReadAloud(first) }
            await(60) { it.spokenMessageId == first.id }
            await(900) { !it.isGenerating }
            val made = await(20) { s -> s.messages.lastOrNull()?.photoIds?.size == 1 || s.errorBanner != null }.messages.last()
            check(made.status == MessageStatus.COMPLETE) { made.content }
            await(120) { it.spokenMessageId == made.id }
            await(300) { it.spokenMessageId == null }
            "%.1f s for a second of speech, the app held at most ${container.inferenceCoordinator.peakRssMb()} MB".format(container.naturalVoice.pace)
        }
        step("the chat model answers after that, and the voice goes") {
            check(state.loadedModel?.modelId == MODEL) { "the chat model is gone" }
            send("What did I ask you to draw? Answer in a few words.")
            await(300) { !it.isGenerating }
            check(lastReply().status == MessageStatus.COMPLETE) { lastReply().content }
            await(300) { it.spokenMessageId == null }
            check(state.errorBanner == null) { state.errorBanner.orEmpty() }
            ui { vm.setReadReplies(false); vm.removeNaturalVoice() }
            await(20) { !it.hasNaturalVoice && !it.readReplies }
            ui { vm.clearBanners() }
            lastReply().content.take(60)
        }
    }

    /** The app was killed while a picture was being made. */
    private suspend fun pictureWasLost() {
        step("a picture that was cut off says so and can be made again") {
            val reply = await(20) { s -> s.messages.lastOrNull()?.role == MessageRole.ASSISTANT }.messages.last()
            check(reply.status == MessageStatus.INCOMPLETE && "not finished" in reply.content) { "${reply.status}: ${reply.content}" }
            ui { vm.clearBanners(); vm.regenerateLast() }
            await(30) { it.isGenerating }
            await(900) { !it.isGenerating }
            check(lastReply().photoIds.size == 1) { lastReply().content }
            "made"
        }
        step("removing the picture maker keeps the pictures") {
            ui { vm.pictures.remove() }
            await(20) { !it.makesPictures && container.modelStorage.pictureFiles.sizeBytes == 0L } // the first is already so between the two files
            check(vm.loadPhoto(lastReply().photoIds.single()) != null)
            "ok"
        }
    }

    private fun lastReply(): ChatMessage = state.messages.last { it.role == MessageRole.ASSISTANT }
    private fun questions() = state.messages.count { it.role == MessageRole.USER }

    /** Fails when the model reads the chat again instead of only what is new. */
    private suspend fun onlyTheNewWords(question: String): String {
        send(question)
        await(300) { !it.isGenerating }
        val stats = checkNotNull(lastReply().tokenStats) { lastReply().content }
        // How long the chat is depends on the story the model wrote, so what counts is how little of it was read again.
        val again = stats.promptTokens - stats.prefixReusedTokens
        check(stats.prefixReusedTokens > 200 && again < 70) { "reused ${stats.prefixReusedTokens} of ${stats.promptTokens}" }
        return "reused ${stats.prefixReusedTokens} of ${stats.promptTokens} tokens, first word after ${stats.ttftMs} ms"
    }

    private suspend fun send(text: String, starts: Boolean = true) {
        ui { vm.clearBanners(); vm.sendMessage(text) }
        if (starts) await(30) { it.isGenerating }
    }

    private suspend fun stopAndMeasure(): Long {
        val start = System.currentTimeMillis()
        ui { vm.stopGeneration() }
        await(20) { !it.isGenerating }
        return System.currentTimeMillis() - start
    }

    private suspend fun ui(block: () -> Unit) = withContext(Dispatchers.Main) { block() }

    private suspend fun await(seconds: Int, condition: (ElvynUiState) -> Boolean): ElvynUiState =
        withTimeoutOrNull(seconds * 1000L) {
            while (!condition(state)) delay(25)
            state
        } ?: error("timed out after $seconds s (error=${state.errorBanner}, status=${state.statusBanner}, inference=${state.inferenceState})")

    private suspend fun step(name: String, block: suspend () -> Any?) {
        try {
            val detail = block()
            Log.i(TAG, "PASS $name" + if (detail is String) " | $detail" else "")
        } catch (e: Throwable) {
            failures++
            Log.e(TAG, "FAIL $name | ${e.message?.replace('\n', '/')}", e)
        }
    }

    private companion object {
        const val TAG = "ElvynSelfTest"
        const val NIGHT_QUESTION = "Which bird is named in the documents?"
        const val MODEL = "qwen3-06b-q4km"
        const val LARGE_MODEL = "qwen35-2b-q80"
    }
}
