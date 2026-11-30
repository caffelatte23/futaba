package io.github.caffelatte23.futaba.entry.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.caffelatte23.futaba.EXTRA_FOCUS_COMPOSER
import io.github.caffelatte23.futaba.MainActivity
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.core.designsystem.FutabaTypography
import io.github.caffelatte23.futaba.core.designsystem.FutabaWidgetColors
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TouchTargetHeight = 48.dp

// Include launchers that report the legacy 40 dp and 110 dp cell heights.
private val CompactSize = DpSize(40.dp, 40.dp)
private val WideSize = DpSize(180.dp, 40.dp)
private val LargeSize = DpSize(224.dp, 110.dp)
private val RefreshVersion = longPreferencesKey("refresh_version")
private val FocusComposer = ActionParameters.Key<Boolean>(EXTRA_FOCUS_COMPOSER)
private val PreviewTime = DateTimeFormatter.ofPattern("HH:mm")
private const val RECENT_NOTE_LIMIT = 2
private const val NOTES_TIMEOUT_MS = 2_000L

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface CaptureWidgetEntryPoint {
    fun noteRepository(): NoteRepository
}

class CaptureWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(CompactSize, WideSize, LargeSize))

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        provideContent {
            GlanceTheme(colors = FutabaWidgetColors) {
                CaptureWidgetContent(
                    snapshot = if (LocalSize.current == LargeSize) recentSnapshot() else null,
                    captureLabel = context.getString(R.string.widget_new_idea),
                    emptyLabel = context.getString(R.string.widget_empty),
                )
            }
        }
    }

    internal suspend fun refreshAll(context: Context) {
        // updateAll reuses active Glance sessions. A state change tells them to read a fresh snapshot.
        for (id in GlanceAppWidgetManager(context).getGlanceIds(javaClass)) {
            updateAppWidgetState(context, id) { state ->
                state[RefreshVersion] = (state[RefreshVersion] ?: 0L) + 1
            }
        }
        updateAll(context)
    }
}

private fun captureAction() = actionStartActivity<MainActivity>(actionParametersOf(FocusComposer to true))

internal data class CaptureWidgetSnapshot(
    val count: Int,
    val previews: List<CaptureWidgetPreview>,
)

internal data class CaptureWidgetPreview(
    val time: String,
    val text: String,
)

internal fun captureWidgetSnapshot(
    notes: List<Note>,
    zone: ZoneId,
): CaptureWidgetSnapshot {
    val liveNotes = notes.filter { it.deletedAt == null }
    val recentNotes = liveNotes.take(RECENT_NOTE_LIMIT)
    val formatter = PreviewTime.withZone(zone)
    val previews =
        recentNotes.zip(captureWidgetRows(recentNotes)) { note, text ->
            CaptureWidgetPreview(formatter.format(note.createdAt), text)
        }
    return CaptureWidgetSnapshot(liveNotes.size, previews)
}

@Composable
private fun recentSnapshot(): CaptureWidgetSnapshot? {
    val context = LocalContext.current
    val snapshot by produceState<CaptureWidgetSnapshot?>(initialValue = null, key1 = currentState(RefreshVersion)) {
        val repository = EntryPointAccessors.fromApplication<CaptureWidgetEntryPoint>(context).noteRepository()
        val notes = withTimeoutOrNull(NOTES_TIMEOUT_MS) { repository.notes.first() }.orEmpty()
        value = captureWidgetSnapshot(notes, ZoneId.systemDefault())
    }
    return snapshot
}

@Composable
internal fun CaptureWidgetContent(
    snapshot: CaptureWidgetSnapshot?,
    captureLabel: String,
    emptyLabel: String,
    modifier: GlanceModifier = GlanceModifier,
) {
    val root = modifier.fillMaxSize().appWidgetBackground()
    when (LocalSize.current) {
        CompactSize -> {
            WidgetGlyph(
                modifier = root.clickable(captureAction()).background(GlanceTheme.colors.primary).padding(8.dp),
                boxed = true,
                contentDescription = captureLabel,
            )
        }

        WideSize -> {
            AddIdeaButton(wide = true, modifier = root)
        }

        else -> {
            Column(modifier = root.background(GlanceTheme.colors.background).padding(horizontal = 8.dp)) {
                WidgetHeader(snapshot?.count, modifier = GlanceModifier.fillMaxWidth().height(14.dp))
                AddIdeaButton(wide = false, modifier = GlanceModifier.fillMaxWidth().height(TouchTargetHeight))
                RecentIdeas(snapshot, emptyLabel, modifier = GlanceModifier.fillMaxWidth().defaultWeight())
            }
        }
    }
}

@Composable
private fun WidgetGlyph(
    boxed: Boolean,
    modifier: GlanceModifier = GlanceModifier,
    contentDescription: String? = null,
) {
    Image(
        provider = ImageProvider(R.drawable.ic_futaba_glyph),
        contentDescription = contentDescription,
        modifier = modifier,
        colorFilter = ColorFilter.tint(if (boxed) GlanceTheme.colors.onPrimary else GlanceTheme.colors.primary),
    )
}

@Composable
private fun WidgetHeader(
    count: Int?,
    modifier: GlanceModifier = GlanceModifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        WidgetGlyph(boxed = false, modifier = GlanceModifier.size(14.dp))
        Text(
            text = "Futaba",
            modifier = GlanceModifier.defaultWeight().padding(start = 4.dp),
            style =
                TextStyle(
                    color = GlanceTheme.colors.onBackground,
                    fontSize = FutabaTypography.labelSmall.fontSize,
                    fontWeight = FontWeight.Bold,
                ),
            maxLines = 1,
        )
        if (count != null) {
            Text(text = "${count}件", style = widgetSecondaryText(), maxLines = 1)
        }
    }
}

@Composable
private fun AddIdeaButton(
    wide: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    Row(
        modifier =
            modifier
                .background(GlanceTheme.colors.surface)
                .cornerRadius(12.dp)
                .clickable(captureAction())
                .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (wide) {
            WidgetGlyph(
                boxed = true,
                modifier =
                    GlanceModifier
                        .size(
                            30.dp,
                        ).cornerRadius(6.dp)
                        .background(GlanceTheme.colors.primary)
                        .padding(3.dp),
            )
        }
        Text(
            text = if (wide) "思いついたら書く" else "思いついたら、そのまま書く",
            modifier = GlanceModifier.defaultWeight().padding(start = if (wide) 6.dp else 0.dp),
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = FutabaTypography.bodySmall.fontSize,
                ),
            maxLines = 1,
        )
        Image(
            provider = ImageProvider(R.drawable.ic_widget_add),
            contentDescription = null,
            modifier = GlanceModifier.size(24.dp),
            colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
        )
    }
}

@Composable
private fun RecentIdeas(
    snapshot: CaptureWidgetSnapshot?,
    emptyLabel: String,
    modifier: GlanceModifier = GlanceModifier,
) {
    Column(
        modifier = modifier.clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (snapshot?.previews?.isEmpty() == true) {
            Text(text = emptyLabel, style = widgetSecondaryText(), maxLines = 1)
        }
        snapshot?.previews.orEmpty().forEach { preview ->
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(text = preview.time, style = widgetSecondaryText(), maxLines = 1)
                Text(
                    text = preview.text,
                    modifier = GlanceModifier.defaultWeight().padding(start = 8.dp),
                    style =
                        TextStyle(
                            color = GlanceTheme.colors.onBackground,
                            fontSize = FutabaTypography.bodyMedium.fontSize,
                        ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun widgetSecondaryText() =
    TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = FutabaTypography.labelMedium.fontSize)
