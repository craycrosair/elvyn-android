package com.elvyn.app

import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.inference.PictureResult
import kotlin.random.Random

/**
 * Makes the picture that [wish] describes, or says why there is none. [onProgress] is asked again and again, and false
 * ends it. A wish in another script is first put into English by the chat model, because the picture model reads only that.
 */
internal suspend fun ElvynContainer.pictureOf(wish: String, onProgress: (Int, Int) -> Boolean): MadePicture = pictureOf(
    wish,
    onProgress,
    inEnglish = {
        bringModelBack()
        if (inferenceCoordinator.loadedModel.value == null) null
        else takeNotes(PictureWish.askForEnglish(it), GenerationSettings())?.let(PictureWish::englishFrom)
    },
    make = { words -> makePicture(words, Random.nextLong(), onProgress) },
    jpeg = { Pictures.jpeg(it.picture) },
)

internal suspend fun pictureOf(
    wish: String,
    onProgress: (Int, Int) -> Boolean,
    inEnglish: suspend (String) -> String?,
    make: suspend (String) -> PictureResult,
    jpeg: (PictureResult.Done) -> ByteArray,
): MadePicture {
    val stopped = MadePicture("", stopped = true)
    if (PictureWish.isUnfit(wish)) return MadePicture(say(R.string.coco_does_not_make_such_pictures))
    val words = if (!PictureWish.needsEnglish(wish)) wish else {
        val english = inEnglish(wish)
        if (!onProgress(0, 0)) return stopped
        english ?: return MadePicture(say(R.string.describe_the_picture_in_english))
    }
    if (PictureWish.isUnfit(words)) return MadePicture(say(R.string.coco_does_not_make_such_pictures))
    if (!onProgress(0, 0)) return stopped
    return when (val made = make(words)) {
        is PictureResult.Done -> MadePicture(
            // A small chat model can get it wrong, and then the picture shows something else.
            say(R.string.here_is_your_picture, wish) + if (words == wish) "" else "\n\n" + say(R.string.coco_understood, words),
            jpeg(made),
        )
        PictureResult.Stopped -> stopped
        PictureResult.TooHot -> MadePicture(say(R.string.the_phone_is_too_hot_for_a_picture))
        PictureResult.NotFitting -> MadePicture(say(R.string.the_picture_may_show_nudity))
        PictureResult.NoMemory -> MadePicture(say(R.string.there_is_not_enough_free_memory_for_pictures))
        is PictureResult.Failed -> MadePicture(say(R.string.the_picture_could_not_be_made, made.why))
    }
}
