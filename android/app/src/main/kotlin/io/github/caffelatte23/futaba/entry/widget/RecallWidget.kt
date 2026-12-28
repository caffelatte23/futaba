package io.github.caffelatte23.futaba.entry.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.dp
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
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dagger.hilt.android.EntryPointAccessors
import io.github.caffelatte23.futaba.EXTRA_OPEN_NOTE
import io.github.caffelatte23.futaba.MainActivity
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.core.designsystem.FutabaColors
import io.github.caffelatte23.futaba.core.designsystem.FutabaRecallWidgetColors
import io.github.caffelatte23.futaba.core.designsystem.FutabaTypography
import io.github.caffelatte23.futaba.core.designsystem.RecallWidgetBodySize
import io.github.caffelatte23.futaba.core.designsystem.RecallWidgetEmptySize
import io.github.caffelatte23.futaba.core.domain.isRecallCandidate
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val RecallNoteId = ActionParameters.Key<String>(EXTRA_OPEN_NOTE)
private val RecallDate = DateTimeFormatter.ofPattern("uuuu年M月d日", Locale.JAPAN)
private val TouchTarget = 48.dp
private val LabelBackground = ColorProvider(day = FutabaColors.Accent, night = FutabaColors.DarkRecallLabelBackground)
private val LabelText = ColorProvider(day = FutabaColors.LightText, night = FutabaColors.DarkRecallLabelText)
private const val MAX_PREVIEW_CHARS = 400

class RecallWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(WideSize, LargeSize))

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        provideContent {
            val wide = LocalSize.current == WideSize
            val display by produceState(initialValue = RecallDisplay(), key1 = currentState(RefreshVersion)) {
                recallDisplays(context, wide).collect { value = it }
            }
            GlanceTheme(colors = FutabaRecallWidgetColors) {
                RecallContent(display, wide)
            }
        }
    }
}

class RefreshRecallNote : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val currentId = parameters[RecallNoteId] ?: return
        val entryPoint = EntryPointAccessors.fromApplication<WidgetEntryPoint>(context)
        val notes = withTimeoutOrNull(NOTES_TIMEOUT_MS) { entryPoint.noteRepository().notes.first() } ?: return
        entryPoint.userPreferencesRepository().recallNote(
            notes,
            Instant.now(),
            ZoneId.systemDefault(),
            exclude = currentId,
        )
        RecallWidget().refreshWidgetSnapshots(context)
    }
}

private data class RecallSnapshot(
    val note: Note,
    val dateText: String,
    val label: String?,
)

internal data class RecallSelection(
    val note: Note?,
    val loaded: Boolean,
)

internal fun recallSelections(
    notes: Flow<List<Note>>,
    storedPick: suspend () -> Note?,
    pick: suspend (List<Note>) -> Note?,
): Flow<RecallSelection> =
    flow {
        emit(RecallSelection(withTimeoutOrNull(NOTES_TIMEOUT_MS) { storedPick() }, loaded = false))
        val loaded = withTimeoutOrNull(NOTES_TIMEOUT_MS) { RecallSelection(pick(notes.first()), loaded = true) }
        if (loaded != null) emit(loaded)
    }

private data class RecallDisplay(
    val snapshot: RecallSnapshot? = null,
    val showEmpty: Boolean = false,
)

internal suspend fun storedRecallPick(
    repository: NoteRepository,
    id: String?,
    now: Instant,
    zone: ZoneId,
): Note? = id?.let { repository.note(it) }?.takeIf { it.isRecallCandidate(now.atZone(zone).toLocalDate(), zone) }

private fun recallDisplays(
    context: Context,
    wide: Boolean,
): Flow<RecallDisplay> {
    val entryPoint = EntryPointAccessors.fromApplication<WidgetEntryPoint>(context)
    val repository = entryPoint.noteRepository()
    val preferences = entryPoint.userPreferencesRepository()
    val now = Instant.now()
    val zone = ZoneId.systemDefault()

    return recallSelections(
        repository.notes,
        storedPick = { storedRecallPick(repository, preferences.storedRecallNoteId.first(), now, zone) },
        pick = { preferences.recallNote(it, now, zone) },
    ).map { (note, loaded) ->
        if (note == null) {
            return@map RecallDisplay(showEmpty = loaded)
        }
        val created = note.createdAt.atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(created, now.atZone(zone).toLocalDate())
        val age = context.getString(R.string.recall_widget_age, days)
        val dateText =
            if (wide) {
                age
            } else {
                context.getString(
                    R.string.recall_widget_date,
                    RecallDate.format(created),
                    age,
                )
            }
        val label =
            if (loaded && !wide && note.labelIds.isNotEmpty()) {
                withTimeoutOrNull(NOTES_TIMEOUT_MS) {
                    repository.labels
                        .first()
                        .firstOrNull { it.id in note.labelIds }
                        ?.name
                }
            } else {
                null
            }
        RecallDisplay(RecallSnapshot(note, dateText, label))
    }
}

@Composable
private fun RecallContent(
    display: RecallDisplay,
    wide: Boolean,
) {
    val snapshot = display.snapshot
    val root =
        GlanceModifier.fillMaxSize().appWidgetBackground().background(
            ImageProvider(R.drawable.widget_recall_background),
            colorFilter = ColorFilter.tint(LargeWidgetBackground),
        )
    when {
        snapshot == null -> {
            RecallPlaceholder(wide, display.showEmpty, root)
        }

        wide -> {
            Row(
                modifier = root.padding(start = 18.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RecallNote(snapshot, wide = true, modifier = GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(10.dp))
                RecallRefresh(snapshot.note.id)
            }
        }

        else -> {
            Box(modifier = root, contentAlignment = Alignment.TopEnd) {
                Column(
                    modifier =
                        GlanceModifier.fillMaxSize().padding(
                            start = 16.dp,
                            top = 12.dp,
                            end = 16.dp,
                            bottom = 14.dp,
                        ),
                ) {
                    RecallHeader(GlanceModifier.height(40.dp).padding(end = TouchTarget))
                    Spacer(GlanceModifier.height(6.dp))
                    RecallNote(snapshot, wide = false, modifier = GlanceModifier.fillMaxWidth().defaultWeight())
                }
                Box(modifier = GlanceModifier.padding(top = 8.dp, end = 8.dp)) {
                    RecallRefresh(snapshot.note.id)
                }
            }
        }
    }
}

@Composable
private fun RecallHeader(modifier: GlanceModifier = GlanceModifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Image(
            provider = ImageProvider(R.drawable.ic_futaba_glyph),
            contentDescription = null,
            modifier = GlanceModifier.size(22.dp),
            colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
        )
        Spacer(GlanceModifier.width(8.dp))
        Text(
            text = LocalContext.current.getString(R.string.recall_widget_name),
            style =
                TextStyle(
                    color = GlanceTheme.colors.onBackground,
                    fontSize = FutabaTypography.labelLarge.fontSize,
                    fontWeight = FontWeight.Bold,
                ),
            maxLines = 1,
        )
    }
}

@Composable
private fun RecallNote(
    snapshot: RecallSnapshot,
    wide: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val detail = actionStartActivity<MainActivity>(actionParametersOf(RecallNoteId to snapshot.note.id))
    // Bound the RemoteViews payload even when a note is too long to render on the launcher.
    val preview =
        snapshot.note.text
            .take(MAX_PREVIEW_CHARS)
            .trimEnd { it.isHighSurrogate() }
    Box(
        modifier = modifier.clickable(detail),
        contentAlignment = if (wide) Alignment.CenterStart else Alignment.TopStart,
    ) {
        Spacer(GlanceModifier.height(TouchTarget))
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            Text(
                text = if (wide) preview.lineSequence().first() else preview,
                style =
                    TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = if (wide) FutabaTypography.bodyMedium.fontSize else RecallWidgetBodySize,
                    ),
                maxLines = if (wide) 1 else 2,
            )
            Spacer(GlanceModifier.height(if (wide) 2.dp else 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = snapshot.dateText,
                    style =
                        TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = FutabaTypography.labelMedium.fontSize,
                            fontFamily = FontFamily.Monospace,
                        ),
                    maxLines = 1,
                )
                snapshot.label?.let { label ->
                    Spacer(GlanceModifier.width(8.dp))
                    Text(
                        text = "#${label.take(MAX_PREVIEW_CHARS).trimEnd { it.isHighSurrogate() }}",
                        modifier =
                            GlanceModifier
                                .background(LabelBackground)
                                .cornerRadius(4.dp)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        style = TextStyle(color = LabelText, fontSize = FutabaTypography.labelMedium.fontSize),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecallRefresh(noteId: String) {
    Image(
        provider = ImageProvider(R.drawable.ic_widget_recall_refresh),
        contentDescription = LocalContext.current.getString(R.string.recall_widget_refresh),
        modifier =
            GlanceModifier
                .size(TouchTarget)
                .clickable(actionRunCallback<RefreshRecallNote>(actionParametersOf(RecallNoteId to noteId)))
                .padding(14.dp),
        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
    )
}

@Composable
private fun RecallPlaceholder(
    wide: Boolean,
    showEmpty: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = if (wide) 0.dp else 14.dp),
        verticalAlignment = if (wide) Alignment.CenterVertically else Alignment.Top,
    ) {
        if (!wide || !showEmpty) {
            RecallHeader()
        }
        if (showEmpty) {
            if (!wide) Spacer(GlanceModifier.height(10.dp))
            val textId = if (wide) R.string.recall_widget_empty_short else R.string.recall_widget_empty
            Text(
                text = LocalContext.current.getString(textId),
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = RecallWidgetEmptySize),
                maxLines = if (wide) 2 else 3,
            )
        }
    }
}
