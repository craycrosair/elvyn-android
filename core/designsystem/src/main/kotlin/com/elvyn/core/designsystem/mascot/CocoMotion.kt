package com.elvyn.core.designsystem.mascot

import com.elvyn.core.common.PersonaMood
import com.elvyn.core.designsystem.R
import kotlin.math.max
import kotlin.math.min

/**
 * Coco's head is one picture. A mood is a second, smaller picture that covers only the part of the face that changes, so
 * the hair never flickers when the mood does. The calm face is the head itself.
 */
internal object CocoMotion {
    /** The head picture is a square of this many pixels, and a face covers this part of it. */
    const val HEAD = 576f
    const val FACE_X = 168f
    const val FACE_Y = 268f
    const val FACE_WIDTH = 246f
    const val FACE_HEIGHT = 179f

    fun faceOf(mood: PersonaMood): Int? = when (mood) {
        PersonaMood.IDLE -> null
        PersonaMood.CONTENT -> R.drawable.coco_face_content
        PersonaMood.CURIOUS -> R.drawable.coco_face_curious
        PersonaMood.SLEEPY -> R.drawable.coco_face_sleepy
        PersonaMood.FOCUSED -> R.drawable.coco_face_focused
        PersonaMood.WORRIED -> R.drawable.coco_face_worried
        PersonaMood.THINKING -> R.drawable.coco_face_thinking
        PersonaMood.SPEAKING -> R.drawable.coco_face_speaking
        PersonaMood.LISTENING -> R.drawable.coco_face_listening
        PersonaMood.HAPPY -> R.drawable.coco_face_happy
        PersonaMood.SORRY -> R.drawable.coco_face_sorry
    }

    /** Eyes that are nearly closed do not blink. */
    fun blinks(mood: PersonaMood): Boolean = mood != PersonaMood.SLEEPY && mood != PersonaMood.SORRY

    /**
     * How strongly the old and the new face show at [progress] from 0 to 1. The new one comes first and the old one goes
     * under it, because two half faces would let the calm one shine through.
     */
    fun oldFace(progress: Float, toCalm: Boolean): Float = if (toCalm) 1f - progress else 1f - max(0f, progress - 0.5f) * 2f

    fun newFace(progress: Float): Float = min(1f, progress * 2f)

    /** The largest step of a power of two that leaves at least [wanted] of [actual] pixels. Small pictures cost less memory. */
    fun sampleSize(actual: Int, wanted: Int): Int {
        var step = 1
        while (wanted > 0 && actual / (step * 2) >= wanted) step *= 2
        return step
    }
}
