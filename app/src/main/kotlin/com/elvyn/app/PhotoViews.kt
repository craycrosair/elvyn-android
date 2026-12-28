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
import com.elvyn.core.designsystem.Details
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
                PhotoFrame(picture, "Photo ${index + 1} to send", Modifier.size(72.dp), ContentScale.Crop)
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(48.dp)
                        .clickable(role = Role.Button) { onRemove(photo.id) }
                        .semantics { contentDescription = "Remove photo ${index + 1}" }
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
    PhotoFrame(picture, "Photo $number", Modifier.heightIn(max = 220.dp), ContentScale.Fit)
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
    title = "Let ${wanted.entry.displayName} see photos?",
    why = "This model needs one more file to see photos.",
    file = wanted.reader,
    license = wanted.entry.license,
    promise = "Your photos stay on this phone.",
    onConfirm = onConfirm,
    onDismiss = onDismiss,
)

@Composable
internal fun SearchByMeaningDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) = ExtraFileDialog(
    title = "Find what you mean?",
    why = "With one more file, search also finds messages that say the same in other words or another language, " +
        "and replies can use more of your memories and documents. It works in the background and uses some battery until it has read your old chats.",
    file = ModelCatalog.MEANING,
    license = "Apache-2.0",
    promise = "Your chats stay on this phone.",
    onConfirm = onConfirm,
    onDismiss = onDismiss,
)

@Composable
private fun ExtraFileDialog(title: String, why: String, file: ExtraFile, license: String, promise: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        containerColor = Elvyn.Surface,
        onDismissRequest = onDismiss,
        title = { Text(title, color = Elvyn.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "$why It takes ${sizeText(file.expectedSizeBytes)} and is downloaded once from huggingface.co. $promise\n\nLicence: $license",
                    color = Elvyn.Dim,
                )
                Details { Text("SHA-256: ${file.expectedSha256}", color = Elvyn.Dim) }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text("Download now", color = Elvyn.Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Elvyn.Dim) } },
    )
}
