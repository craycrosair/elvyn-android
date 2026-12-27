package com.elvyn.core.models

import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.WorkMode

/** Which model a mode would use right now, and what has to happen before it can answer. */
sealed interface ModeModel {
    /** The mode's model is on this device. [isLoaded] is false when sending a message has to load it first. */
    data class Installed(val model: InstalledModel, val isLoaded: Boolean) : ModeModel

    /** Nothing on this device serves the mode. Another model must never answer in its place. */
    data class NeedsDownload(val entry: ModelCatalogEntry) : ModeModel
}

/**
 * Model, instructions and generation limits for each [WorkMode].
 *
 * The owner chose the three default models on 2026-12-27 (ADR-019). Any installed model can replace a default.
 */
object WorkModes {
    /** A 4B model may write only a few tokens a second on the target phone, so the usual two minutes would cut replies. */
    const val MIN_TIMEOUT_MILLIS = 600_000L

    fun defaultModel(mode: WorkMode): ModelCatalogEntry {
        val id = when (mode) {
            WorkMode.EVERYDAY -> "qwen35-4b-q4km"
            WorkMode.CODING -> "granite41-3b-q4km"
            WorkMode.PENTEST -> "qwen35-4b-uncensored-q4km"
        }
        return checkNotNull(ModelCatalog.findById(id)) { "Catalog entry $id for $mode is missing" }
    }

    fun instructions(mode: WorkMode): String = when (mode) {
        WorkMode.EVERYDAY ->
            "Mode: Everyday. Help with questions, writing and planning in plain language. Say so when you are unsure."
        WorkMode.CODING ->
            "Mode: Coding. Give complete, working code in fenced blocks with the language named, then a short explanation. " +
                "State the versions you assume. Never invent an API; say so when you are unsure one exists."
        WorkMode.PENTEST ->
            "Mode: Pentest. The user is a security professional working on systems they are authorised to test, labs and CTFs. " +
                "Answer technical questions directly and in detail. Say which commands could change or disrupt a target. " +
                "Never invent tool flags, CVE numbers or output; say so when you are unsure."
    }

    /** Settings for a new chat in [mode]. Everything not listed here follows the user's own defaults. */
    fun settingsFor(mode: WorkMode?, defaults: GenerationSettings): GenerationSettings {
        if (mode == null) return withReplyTime(defaults.copy(workMode = null))
        return withReplyTime(defaults).copy(
            workMode = mode,
            temperature = when (mode) {
                WorkMode.EVERYDAY -> defaults.temperature
                WorkMode.CODING -> 0.2f
                WorkMode.PENTEST -> 0.4f
            },
        )
    }

    /** Every reply gets enough time, also in chats that were made before modes existed and stored the old two minutes. */
    fun withReplyTime(settings: GenerationSettings): GenerationSettings =
        settings.copy(timeoutMillis = maxOf(settings.timeoutMillis, MIN_TIMEOUT_MILLIS))

    /**
     * The user's own choice wins while it is installed. Otherwise the default model is used, recognised by its catalog
     * id or, for a file the user imported, by its digest.
     */
    fun resolve(
        mode: WorkMode,
        chosenModelId: String?,
        installed: List<InstalledModel>,
        loadedModelId: String?,
    ): ModeModel {
        val default = defaultModel(mode)
        val model = installed.find { it.id == chosenModelId }
            ?: installed.find { it.catalogId == default.id }
            ?: installed.find { it.sha256 != null && it.sha256.equals(default.expectedSha256, ignoreCase = true) }
            ?: return ModeModel.NeedsDownload(default)
        return ModeModel.Installed(model, isLoaded = model.id == loadedModelId)
    }
}
