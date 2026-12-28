package com.elvyn.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.ExtraFile
import com.elvyn.core.common.sizeText
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Glyph
import com.elvyn.core.designsystem.GlyphIcon
import com.elvyn.core.models.ModelCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The photos that go out with the next message, each with a way to take it back. */
@Composable
internal fun DraftPhotoRow(photos: List<DraftPhoto>, onRemove: (String) -> Unit) {
    if (photos.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        photos.forEachIndexed { index, photo ->
            val picture by produceState<ImageBitmap?>(null, photo.id) { value = decode(photo.jpeg, sampleSize = 4) }
            Box {
                PhotoFrame(picture, say(R.string.photo_to_send, index + 1), Modifier.size(72.dp), ContentScale.Crop)
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(48.dp)
                        .clickable(role = Role.Button) { onRemove(photo.id) }
                        .semantics { contentDescription = say(R.string.remove_photo, index + 1) }
                        .padding(4.dp),
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(Elvyn.Surface), contentAlignment = Alignment.Center) {
                        GlyphIcon(Glyph.PLUS, Elvyn.Text, Modifier.rotate(45f), size = 14.dp) // a cross
                    }
                }
            }
        }
    }
}

/** A photo of a message in the chat. */
@Composable
internal fun MessagePhoto(id: String, number: Int, load: suspend (String) -> ByteArray?) {
    val picture by produceState<ImageBitmap?>(null, id) { value = load(id)?.let { decode(it, sampleSize = 2) } }
    PhotoFrame(picture, say(R.string.photo_2, number), Modifier.heightIn(max = 220.dp), ContentScale.Fit)
}

private suspend fun decode(jpeg: ByteArray, sampleSize: Int): ImageBitmap? =
    withContext(Dispatchers.Default) { Photos.bitmap(jpeg, sampleSize)?.asImageBitmap() }

@Composable
private fun PhotoFrame(picture: ImageBitmap?, description: String, modifier: Modifier, scale: ContentScale) {
    val shape = RoundedCornerShape(12.dp)
    if (picture == null) {
        Box(modifier.sizeIn(minWidth = 72.dp, minHeight = 72.dp).clip(shape).background(Elvyn.Surface).semantics { contentDescription = description })
    } else {
        Image(picture, contentDescription = description, modifier = modifier.clip(shape), contentScale = scale)
    }
}

@Composable
internal fun PhotoReaderDialog(wanted: Sight.NeedsReader, onConfirm: () -> Unit, onDismiss: () -> Unit) = ExtraFileDialog(
    title = say(R.string.let_see_photos, wanted.entry.displayName),
    why = say(R.string.this_model_needs_one_more_file_to),
    file = wanted.reader,
    license = wanted.entry.license,
    promise = say(R.string.your_photos_stay_on_this_phone),
    onConfirm = onConfirm,
    onDismiss = onDismiss,
)

@Composable
internal fun SearchByMeaningDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) = ExtraFileDialog(
    title = say(R.string.find_what_you_mean),
    why = say(R.string.with_one_more_file_search_also_finds),
    file = ModelCatalog.MEANING,
    license = "Apache-2.0",
    promise = say(R.string.your_chats_stay_on_this_phone),
    onConfirm = onConfirm,
    onDismiss = onDismiss,
)

@Composable
internal fun NaturalVoiceDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) = ExtraFileDialog(
    title = say(R.string.give_coco_a_natural_voice),
    why = say(R.string.it_sounds_like_a_person_and_speaks),
    file = ModelCatalog.VOICE,
    license = say(R.string.voice_licence_rules, ElvynContainer.VOICE_LICENSE),
    promise = say(R.string.what_coco_reads_stays_on_this_phone),
    onConfirm = onConfirm,
    onDismiss = onDismiss,
)

@Composable
private fun ExtraFileDialog(title: String, why: String, file: ExtraFile, license: String, promise: String, onConfirm: () -> Unit, onDismiss: () -> Unit) =
    DownloadDialog(title, why, file.expectedSizeBytes, license, promise, "SHA-256: ${file.expectedSha256}", onConfirm, onDismiss)

@Composable
internal fun DownloadDialog(title: String, why: String, bytes: Long, license: String, promise: String, details: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        containerColor = Elvyn.Surface,
        onDismissRequest = onDismiss,
        title = { Text(title, color = Elvyn.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    say(R.string.it_takes_and_is_downloaded_once_from, why, sizeText(bytes), promise, license),
                    color = Elvyn.Dim,
                )
                Details { Text(details, color = Elvyn.Dim) }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(say(R.string.download_now), color = Elvyn.Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(say(R.string.cancel), color = Elvyn.Dim) } },
    )
}
