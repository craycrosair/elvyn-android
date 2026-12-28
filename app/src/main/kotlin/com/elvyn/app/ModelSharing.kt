package com.elvyn.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.models.ModelCatalog
import java.io.File
import java.io.IOException

/** Passes a model to another phone with Android's own share sheet, for example by Quick Share, without the internet (ADR-043). */
object ModelSharing {
    /** Its text comes with the app, and nothing else is asked of someone who passes the file on unchanged. */
    private const val LICENSE = "Apache-2.0"

    /** The catalog entry of [model] when its licence allows this and the file is known to be the original one. */
    fun entryFor(model: InstalledModel): ModelCatalogEntry? =
        model.catalogId?.let(ModelCatalog::findById)?.takeIf { it.license == LICENSE && model.sha256 != null && model.sha256.equals(it.expectedSha256, ignoreCase = true) }

    /** What goes beside the model: what it is, who made it, and the licence, which must come with every copy. */
    fun note(entry: ModelCatalogEntry, licenseText: String): String = """
        |${entry.displayName}
        |By ${entry.publisher}. From huggingface.co/${entry.sourceRepo}
        |SHA-256: ${entry.expectedSha256}
        |
        |To use it, install Coco Pocket AI, open Library, tap Open a model file and pick the .gguf file. The app checks that it is the original.
        |
        |The model is under the Apache License 2.0:
        |
        |$licenseText
    """.trimMargin() + "\n"

    /** Reads and writes small files, so call it away from the main thread. */
    @Throws(IOException::class)
    fun intent(context: Context, model: InstalledModel, entry: ModelCatalogEntry): Intent {
        val license = Licenses.parse(context.assets.open(Licenses.ASSET).bufferedReader().use { it.readText() }).first { it.name == "Apache License 2.0" }
        val folder = File(context.cacheDir, "share").apply { mkdirs() }
        val note = File(folder, "${entry.displayName.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-')}-licence.txt").apply { writeText(note(entry, license.text)) }
        val provider = "${context.packageName}.camera"
        val files = arrayListOf<Uri>(FileProvider.getUriForFile(context, provider, File(model.filePath), entry.filename), FileProvider.getUriForFile(context, provider, note))
        return Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, files)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The share sheet gives the right to read only to what is in here.
            .apply { clipData = ClipData.newRawUri(entry.displayName, files[0]).apply { addItem(ClipData.Item(files[1])) } }
    }
}
