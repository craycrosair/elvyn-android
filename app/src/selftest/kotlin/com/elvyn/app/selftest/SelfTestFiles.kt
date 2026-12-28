package com.elvyn.app.selftest

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/** Stands in for the system file picker: serves files by name the way a documents app does. */
class SelfTestFiles : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }

    override fun getType(uri: Uri): String = "application/octet-stream"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(context!!, uri.lastPathSegment!!), ParcelFileDescriptor.parseMode(mode))

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        /** Served under [LARGE], so that no second copy of a model is needed. */
        @Volatile
        var large: File? = null
        const val LARGE = "large.gguf"

        fun file(context: Context, name: String) = large?.takeIf { name == LARGE } ?: File(context.getExternalFilesDir(null), name)

        fun uri(context: Context, name: String): Uri = Uri.parse("content://${context.packageName}.selftest/$name")

        /** Puts a test document where the provider can serve it. */
        fun copyAsset(context: Context, name: String): Uri {
            context.assets.open("selftest/$name").use { src -> file(context, name).outputStream().use { src.copyTo(it) } }
            return uri(context, name)
        }
    }
}
