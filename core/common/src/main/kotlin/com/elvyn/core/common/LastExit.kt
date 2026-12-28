package com.elvyn.core.common

/** Why Android says the last process ended, as far as it matters to a model that was loaded in it. */
enum class LastExit {
    /** Android 17 closed the app for holding more memory than one app may. */
    APP_MEMORY_LIMIT,

    /** The phone ran out of memory while the user could see the app or it was writing a reply. */
    OUT_OF_MEMORY_IN_USE,

    /** Anything else, such as closing an app that nobody was using, which Android does all the time. */
    ORDINARY,
    ;

    /** The model asked for more than the phone could give, so loading it the same way again would end the same way. */
    val blamesTheModel: Boolean get() = this != ORDINARY

    companion object {
        // Values of android.app.ApplicationExitInfo. The last one is new in Android 17 QPR2.
        private const val REASON_LOW_MEMORY = 3
        private const val REASON_OTHER = 13
        private const val REASON_MEMORY_LIMITER = 17
        private const val LIMITER_MARK = "MemoryLimiter"
        private const val IMPORTANCE_VISIBLE = 200

        /** [importance] is ActivityManager's: the smaller, the closer to the user. */
        fun of(reason: Int, description: String?, importance: Int): LastExit = when {
            reason == REASON_MEMORY_LIMITER -> APP_MEMORY_LIMIT
            reason == REASON_OTHER && description?.contains(LIMITER_MARK) == true -> APP_MEMORY_LIMIT
            reason == REASON_LOW_MEMORY && importance <= IMPORTANCE_VISIBLE -> OUT_OF_MEMORY_IN_USE
            else -> ORDINARY
        }

        /**
         * What to tell the user about [model], in one or two sentences. [copied] says whether it was loaded with its fast
         * copy; the next load goes without one, and when there was none, only a smaller model helps.
         */
        fun explain(exit: LastExit, model: String, copied: Boolean): String {
            val what = when (exit) {
                APP_MEMORY_LIMIT -> "Android closed Coco Pocket AI because $model took more memory than one app may use."
                OUT_OF_MEMORY_IN_USE -> "The phone ran out of memory while $model was loaded, so Android closed Coco Pocket AI."
                ORDINARY -> return "Android closed Coco Pocket AI in the background, so $model has to be loaded again."
            }
            return what + if (copied) " It will load in a way that needs less memory and is a little slower." else " A smaller model would be safer here."
        }
    }
}
