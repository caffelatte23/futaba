package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.designsystem.FutabaColors
import io.github.caffelatte23.futaba.core.designsystem.FutabaMono
import io.github.caffelatte23.futaba.core.domain.LinkPreview
import io.github.caffelatte23.futaba.core.domain.linkPreview
import io.github.caffelatte23.futaba.core.model.Note
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
private const val BODY_MAX_LINES = 8

@Composable
@Suppress("LongParameterList") // shared by Stream (selection) and Search (highlighted body)
fun NoteCard(
    note: Note,
    labelNames: LabelNames,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    body: AnnotatedString = AnnotatedString(note.text),
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { this.selected = selected }
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                body,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = BODY_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
            )
            note.linkPreview()?.let { LinkRow(it) }
            Text(
                note.createdAt.atZone(ZoneId.systemDefault()).format(timeFormat),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FutabaMono),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val names = note.labelIds.mapNotNull(labelNames.byId::get)
            if (names.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    names.forEach { LabelChip(it) }
                }
            }
        }
    }
}

/** Title (two lines at most) and domain of the note's first URL. */
@Composable
fun LinkRow(
    preview: LinkPreview,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(
                    if (isSystemInDarkTheme()) FutabaColors.DarkLinkRow else FutabaColors.LightLinkRow,
                    RoundedCornerShape(12.dp),
                ).padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_link),
            contentDescription = null,
            modifier = Modifier.padding(top = 2.dp).size(18.dp),
            tint = MaterialTheme.colorScheme.tertiary,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                preview.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                preview.domain,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FutabaMono),
                color = MaterialTheme.colorScheme.tertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun LabelChip(
    name: String,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier, shape = CircleShape, color = MaterialTheme.colorScheme.background) {
        Text(
            "#$name",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
