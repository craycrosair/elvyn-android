package com.elvyn.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.elvyn.core.common.sizeText
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Glyph
import com.elvyn.core.designsystem.GlyphIcon
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.models.ModelCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the screens can do about pictures. */
class PictureActions(
    val ask: () -> Unit,
    val doNotAsk: () -> Unit,
    val download: () -> Unit,
    val dismissOffer: () -> Unit,
    val remove: () -> Unit,
    val share: (photoId: String) -> Unit,
    val save: (photoId: String) -> Unit,
)

/** What the phone keeps of the download, about. */
private const val KEPT_BYTES = 376_000_000L

/** The app draws the picture larger than a photo of the user, because it is the reply. */
@Composable
internal fun MadePictureView(id: String, load: suspend (String) -> ByteArray?, actions: PictureActions) {
    val picture by produceState<ImageBitmap?>(null, id) {
        value = load(id)?.let { withContext(Dispatchers.Default) { Photos.bitmap(it)?.asImageBitmap() } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val shape = Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Elvyn.SurfaceHigh)
        val shown = picture
        if (shown == null) Box(shape) else Image(shown, say(R.string.picture_that_coco_made), shape, contentScale = ContentScale.Fit)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietAction(say(R.string.share), onClick = { actions.share(id) })
            if (Pictures.canSave) QuietAction(say(R.string.save_to_photos), onClick = { actions.save(id) })
        }
    }
}

@Composable
internal fun PictureProgressPanel(progress: PictureProgress) = Panel(fill = Elvyn.Surface) {
    Pill(say(R.string.making_a_picture_pill), color = Elvyn.Warning)
    Text(say(R.string.making_your_picture), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
    val bar = Modifier.fillMaxWidth().padding(top = 4.dp)
    if (progress.all <= 0) LinearProgressIndicator(bar, color = Elvyn.Accent, trackColor = Elvyn.SurfaceHigh)
    else LinearProgressIndicator({ progress.done.toFloat() / progress.all }, bar, color = Elvyn.Accent, trackColor = Elvyn.SurfaceHigh)
}

/** Above the message field while the next message describes a picture. */
@Composable
internal fun PictureModeRow(onEnd: () -> Unit) = Row(
    Modifier.padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(Elvyn.SurfaceHigh).padding(start = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(say(R.string.make_a_picture), style = MaterialTheme.typography.labelLarge, color = Elvyn.Accent)
    Box(
        Modifier.size(48.dp).clickable(role = Role.Button, onClick = onEnd).semantics { contentDescription = say(R.string.no_picture_after_all) },
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(Glyph.PLUS, Elvyn.Text, Modifier.rotate(45f), size = 16.dp) } // a cross
}

@Composable
internal fun PictureMakerDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) = ModelCatalog.PICTURES.let { parts ->
    DownloadDialog(
        title = say(R.string.let_coco_make_pictures),
        why = say(R.string.with_this_coco_makes_a_picture),
        bytes = parts.totalBytes,
        license = "MIT, Apache-2.0",
        promise = say(R.string.pictures_stay_on_this_phone, sizeText(KEPT_BYTES)),
        details = parts.files.joinToString("\n") { "${it.sourceRepo}\nSHA-256: ${it.expectedSha256}" },
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/** The picture maker in Settings. */
@Composable
internal fun PictureSetting(isThere: Boolean, onGet: () -> Unit, onRemove: () -> Unit) {
    Text(say(R.string.make_a_picture), style = MaterialTheme.typography.titleMedium)
    Text(
        if (isThere) say(R.string.pictures_are_on, sizeText(KEPT_BYTES)) else say(R.string.pictures_are_off, sizeText(ModelCatalog.PICTURES.totalBytes)),
        style = MaterialTheme.typography.bodyMedium,
        color = Elvyn.TertiaryReadable,
    )
    if (isThere) QuietAction(say(R.string.remove_the_picture_maker), onClick = onRemove, modifier = Modifier.fillMaxWidth())
    else QuietAction(say(R.string.get_the_picture_maker), onClick = onGet, modifier = Modifier.fillMaxWidth())
}
