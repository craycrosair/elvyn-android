package com.elvyn.app

import android.content.Intent
import android.net.Uri
import android.os.Parcelable

/** What another app handed over with Share or from selected text. It only fills the message field and is never sent. */
sealed interface SharedInput {
    data class Words(val text: String) : SharedInput
    data class Photos(val uris: List<Uri>) : SharedInput
    data class Document(val uri: Uri) : SharedInput

    companion object {
        /** Text that is longer could not be sent in one message anyway. */
        const val MOST_CHARS = 100_000

        /** Null for the ordinary start of the app and for anything it does not understand. */
        fun from(intent: Intent, ownPackage: String): SharedInput? = when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> words(null, intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString())
            Intent.ACTION_SEND -> files(intent.type, listOfNotNull(extra(intent)), ownPackage)
                ?: words(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
            Intent.ACTION_SEND_MULTIPLE -> files(intent.type, extras(intent), ownPackage)
            else -> null
        }

        private fun files(type: String?, uris: List<Uri>, ownPackage: String): SharedInput? {
            val allowed = uris.filter { isForeign(it.scheme, it.authority, ownPackage) }
            return when {
                allowed.isEmpty() -> null
                type?.startsWith("image/") == true -> Photos(allowed)
                else -> Document(allowed.first())
            }
        }

        /** Another app must not make ELVYN read ELVYN's own files, so only what other apps serve is opened. */
        internal fun isForeign(scheme: String?, authority: String?, ownPackage: String): Boolean =
            scheme == "content" && !authority.isNullOrEmpty() && !authority.substringAfter('@').startsWith(ownPackage)

        /** A browser shares the title of a page beside its address. */
        internal fun words(title: String?, text: String?): SharedInput? {
            val words = text?.trim().orEmpty()
            val heading = title?.trim().orEmpty()
            val all = if (heading.isEmpty() || words.isEmpty() || heading in words) words.ifEmpty { heading } else "$heading\n$words"
            return if (all.isEmpty()) null else Words(all.take(MOST_CHARS))
        }

        /** The question goes below what was handed over. */
        internal fun addTo(draft: String, words: String): String = (if (draft.isBlank()) words else "${draft.trimEnd()}\n\n$words") + "\n\n"

        @Suppress("DEPRECATION") // the new calls fail on Android 13 with some apps' extras
        private fun extra(intent: Intent): Uri? = intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri

        @Suppress("DEPRECATION")
        private fun extras(intent: Intent): List<Uri> = intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM).orEmpty().filterIsInstance<Uri>()
    }
}
