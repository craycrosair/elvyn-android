package com.elvyn.app

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.ExifInterface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.elvyn.core.inference.PhotoPixels
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** How far a picture is. */
data class PictureProgress(val done: Int, val all: Int)

/** What a turn that makes a picture leaves in the chat. Without [jpeg] the text says why there is none. */
class MadePicture(val text: String, val jpeg: ByteArray? = null, val stopped: Boolean = false)

/** Pictures that Coco made, on their way into the chat and out of the app. */
object Pictures {
    private const val QUALITY = 93

    fun jpeg(picture: PhotoPixels): ByteArray {
        val bitmap = Bitmap.createBitmap(toArgb(picture.rgb), picture.width, picture.height, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray().also { bitmap.recycle() }
    }

    internal fun toArgb(rgb: ByteArray) = IntArray(rgb.size / 3) { i ->
        (0xFF shl 24) or ((rgb[i * 3].toInt() and 0xFF) shl 16) or ((rgb[i * 3 + 1].toInt() and 0xFF) shl 8) or (rgb[i * 3 + 2].toInt() and 0xFF)
    }

    /** Whether [save] can be used. Before Android 10 it would need the right to write all files of the phone. */
    val canSave: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Puts the picture among the phone's own, in an album of its own. Blocks. */
    @RequiresApi(Build.VERSION_CODES.Q)
    @Throws(IOException::class)
    fun save(context: Context, id: String, jpeg: ByteArray) {
        val file = write(context, id, jpeg)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Coco")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: throw IOException("Android gave no place for it.")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Android gave no place for it.")).use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        } finally {
            file.delete()
        }
    }

    /** For Android's own share sheet. Blocks for a moment. */
    @Throws(IOException::class)
    fun shareIntent(context: Context, id: String, jpeg: ByteArray): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.camera", write(context, id, jpeg))
        return Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The share sheet gives the right to read only to what is in here.
            .apply { clipData = ClipData.newRawUri(null, uri) }
    }

    /** Copies for other apps are not encrypted as the chats are, so they do not stay. Called at every start and before a new one. */
    fun deleteCopies(context: Context, olderThanMs: Long = 0L) {
        val before = System.currentTimeMillis() - olderThanMs
        File(context.cacheDir, "share").listFiles { file -> file.name.startsWith("coco-") && file.lastModified() <= before }?.forEach { it.delete() }
    }

    /** A copy that says inside that a machine made it, so that nobody takes it for a photo. The request is not in it. */
    private fun write(context: Context, id: String, jpeg: ByteArray): File {
        deleteCopies(context, olderThanMs = 60 * 60 * 1000L)
        val file = File(File(context.cacheDir, "share").apply { mkdirs() }, "coco-${id.takeLast(8)}.jpg")
        file.writeBytes(jpeg)
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "Made with AI")
            setAttribute(ExifInterface.TAG_SOFTWARE, "Coco Pocket AI")
            saveAttributes()
        }
        return file
    }
}
