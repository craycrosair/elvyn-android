package com.elvyn.app

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.content.FileProvider
import com.elvyn.core.inference.PhotoPixels
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** A photo that was picked but not sent yet. */
class DraftPhoto(val id: String, val jpeg: ByteArray)

/**
 * Photos are made small as soon as they are picked, and only the small copy is kept: it holds no place, time or camera,
 * because the picture is drawn anew. The original is never changed.
 */
object Photos {
    /** Longer side in pixels. Text on a page stays readable, and the copy takes a few hundred kilobytes. */
    private const val LONGEST_SIDE = 1_280
    private const val QUALITY = 88

    @Throws(IOException::class)
    fun shrink(resolver: ContentResolver, uri: Uri): ByteArray {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (width, height) = fit(info.size.width, info.size.height)
            decoder.setTargetSize(width, height)
        }
        return try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    /** Never larger than the original, and never empty for a picture that is one long line. */
    internal fun fit(width: Int, height: Int, longest: Int = LONGEST_SIDE): Pair<Int, Int> {
        val side = maxOf(width, height)
        if (side <= longest) return width to height
        return (width.toLong() * longest / side).toInt().coerceAtLeast(1) to (height.toLong() * longest / side).toInt().coerceAtLeast(1)
    }

    fun bitmap(jpeg: ByteArray, sampleSize: Int = 1): Bitmap? =
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sampleSize })

    fun pixels(jpeg: ByteArray): PhotoPixels? {
        val bitmap = bitmap(jpeg) ?: return null
        val width = bitmap.width
        val height = bitmap.height
        val argb = IntArray(width * height)
        bitmap.getPixels(argb, 0, width, 0, 0, width, height)
        bitmap.recycle()
        return PhotoPixels(toRgb(argb), width, height)
    }

    internal fun toRgb(argb: IntArray): ByteArray {
        val rgb = ByteArray(argb.size * 3)
        for (i in argb.indices) {
            rgb[i * 3] = (argb[i] shr 16).toByte()
            rgb[i * 3 + 1] = (argb[i] shr 8).toByte()
            rgb[i * 3 + 2] = argb[i].toByte()
        }
        return rgb
    }

    /** The camera app writes its picture here. It is deleted as soon as the small copy exists. */
    private fun cameraFile(context: Context) = File(File(context.cacheDir, "camera").apply { mkdirs() }, "photo.jpg")

    fun cameraUri(context: Context): Uri = FileProvider.getUriForFile(context, "${context.packageName}.camera", cameraFile(context))

    fun deleteCameraPicture(context: Context) {
        cameraFile(context).delete()
    }
}
