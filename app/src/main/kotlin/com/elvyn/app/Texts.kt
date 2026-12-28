package com.elvyn.app

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** Where the texts of the app come from. Android's resources in the app, the English file in unit tests. */
internal interface TextSource {
    fun text(@StringRes id: Int, args: Array<out Any>): String
    fun many(@PluralsRes id: Int, count: Int, args: Array<out Any>): String
}

internal object Texts {
    @Volatile
    lateinit var source: TextSource
}

/** The application's own resources follow the language of the phone, or the one chosen for this app in Android's settings. */
internal class AndroidTexts(private val context: Context) : TextSource {
    override fun text(id: Int, args: Array<out Any>): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    override fun many(id: Int, count: Int, args: Array<out Any>): String = context.resources.getQuantityString(id, count, count, *args)
}

/** A text in the language of the reader. Texts for a model, for the logs and for the database stay in the code, in English. */
internal fun say(@StringRes id: Int, vararg args: Any): String = Texts.source.text(id, args)

/** The same for a text with a number in it. The number is the first argument of the text. */
internal fun sayMany(@PluralsRes id: Int, count: Int, vararg args: Any): String = Texts.source.many(id, count, args)
