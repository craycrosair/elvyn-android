package com.elvyn.app

import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.PhotoReader
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.models.ModeModel
import com.elvyn.core.models.ModelCatalog

/** Whether the model that would answer now can see photos. */
sealed interface Sight {
    data object Ready : Sight

    /** The model can see, but the file it needs for that is not on this phone. */
    data class NeedsReader(val entry: ModelCatalogEntry, val reader: PhotoReader) : Sight

    data object None : Sight

    companion object {
        /** [readers] holds the ids of the photo readers on this phone. */
        fun of(entry: ModelCatalogEntry?, readers: Set<String>): Sight {
            val reader = entry?.photoReader ?: return None
            return if (reader.id in readers) Ready else NeedsReader(entry, reader)
        }

        /** The mode decides which model answers. Without a mode it is the loaded one. */
        fun answering(mode: ModeModel?, loaded: InstalledModel?): ModelCatalogEntry? = when (mode) {
            is ModeModel.NeedsDownload -> mode.entry
            is ModeModel.Installed -> mode.model.catalogId?.let(ModelCatalog::findById)
            null -> loaded?.catalogId?.let(ModelCatalog::findById)
        }
    }
}

/** For a model that cannot see: it is told that there was a photo, so it does not invent what was on it. */
internal fun List<PromptTurn>.withoutPhotos(): List<PromptTurn> = map { turn ->
    if (turn.photos.isEmpty()) turn else turn.copy(content = "(A photo was here. You cannot see it.)\n${turn.content}", photos = emptyList())
}
