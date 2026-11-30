package io.github.caffelatte23.futaba.entry.widget

import android.annotation.SuppressLint
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.AndroidResourceImageProvider
import androidx.glance.Applier
import androidx.glance.Emittable
import androidx.glance.EmittableImage
import androidx.glance.EmittableWithChildren
import androidx.glance.EmittableWithText
import androidx.glance.LocalSize
import androidx.glance.action.ActionModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.StartActivityClassAction
import androidx.glance.layout.EmittableBox
import androidx.glance.layout.EmittableColumn
import androidx.glance.layout.EmittableSpacer
import androidx.glance.layout.HeightModifier
import androidx.glance.semantics.SemanticsModifier
import androidx.glance.semantics.SemanticsProperties
import androidx.glance.unit.Dimension
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.EXTRA_FOCUS_COMPOSER
import io.github.caffelatte23.futaba.MainActivity
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.model.Note
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import kotlin.coroutines.EmptyCoroutineContext

@SuppressLint("RestrictedApi") // Inspect the Glance tree in local tests before RemoteViews translation.
class CaptureWidgetContentTest {
    @Test
    fun largeShowsHeaderInputAndTwoRecent() {
        val nodes = render(large)

        assertThat(nodes.texts())
            .containsExactly("Futaba", "3", "思いついたら、そのまま書く", "00:03", "最新", "00:02", "次のメモ")
            .inOrder()
        assertThat(nodes.images()).containsExactly(R.drawable.ic_futaba_glyph, R.drawable.ic_widget_add)
    }

    @Test
    fun recentAreaFollowsInputWithoutVerticalWeight() {
        val nodes = render(large)
        val targets = nodes.clickTargets()
        val input = targets.single { it.activityAction().parameters[focusKey] == true }
        val recent = targets.single { it.activityAction().parameters[focusKey] == null }
        val content = nodes.filterIsInstance<EmittableColumn>().first()

        val hasFlexibleHeight =
            content.children.any { child ->
                child.modifier.any {
                    it is HeightModifier &&
                        (it.height == Dimension.Expand || it.height == Dimension.Fill)
                }
            }
        assertThat(hasFlexibleHeight).isFalse()
        val inputIndex = content.children.indexOf(input)
        assertThat(inputIndex).isAtLeast(0)
        val gap = content.children[inputIndex + 1]
        assertThat(gap).isInstanceOf(EmittableSpacer::class.java)
        assertThat(gap.modifier.any { ((it as? HeightModifier)?.height as? Dimension.Dp)?.dp == 10.dp }).isTrue()
        assertThat(content.children.drop(inputIndex + 2)).containsExactly(recent)
    }

    @Test
    fun wideShowsInputOnly() {
        val nodes = render(wide)

        assertThat(nodes.texts()).containsExactly("思いついたら書く")
        assertThat(nodes.images()).containsExactly(R.drawable.ic_futaba_glyph, R.drawable.ic_widget_add)
        assertThat(nodes.clickTargets()).hasSize(1)
    }

    @Test
    fun smallShowsGlyphOnly() {
        val nodes = render(small)

        assertThat(nodes.texts()).isEmpty()
        assertThat(nodes.images()).containsExactly(R.drawable.ic_futaba_glyph)
        val target = nodes.clickTargets().single()
        val hasLabel =
            target.modifier.any {
                it is SemanticsModifier &&
                    it.configuration.getOrNull(SemanticsProperties.ContentDescription) == listOf("新しいアイデア")
            }
        assertThat(hasLabel).isTrue()
    }

    @Test
    fun addOpensComposerFocused() {
        for (size in listOf(small, wide, large)) {
            val focusedTarget =
                render(size).clickTargets().single { it.activityAction().parameters[focusKey] == true }

            assertThat(focusedTarget.activityAction().activityClass).isEqualTo(MainActivity::class.java)
            if (size != small) {
                assertThat(focusedTarget.walk().texts())
                    .contains(if (size == wide) "思いついたら書く" else "思いついたら、そのまま書く")
            }
        }
    }

    @Test
    fun recentAreaIsOneTapTarget() {
        val nodes = render(large)
        val recentTarget = nodes.clickTargets().single { it.activityAction().parameters[focusKey] == null }

        assertThat(nodes.clickTargets()).hasSize(2)
        assertThat(recentTarget.activityAction().activityClass).isEqualTo(MainActivity::class.java)
        assertThat(recentTarget.walk().texts()).containsExactly("00:03", "最新", "00:02", "次のメモ").inOrder()
    }

    private fun render(size: DpSize): List<Emittable> {
        val root = EmittableBox()
        val recomposer = Recomposer(EmptyCoroutineContext)
        val composition = Composition(Applier(root), recomposer)
        val notes =
            listOf(
                note("削除済み", 4).copy(deletedAt = Instant.EPOCH),
                note("最新\n2行目", 3),
                note("次のメモ", 2),
                note("古いメモ", 1),
            )
        return try {
            composition.setContent {
                CompositionLocalProvider(LocalSize provides size) {
                    CaptureWidgetContent(captureWidgetSnapshot(notes, ZoneOffset.UTC), "新しいアイデア", "アイデアはまだありません")
                }
            }
            root.walk()
        } finally {
            composition.dispose()
            recomposer.cancel()
        }
    }

    private fun Emittable.walk(): List<Emittable> =
        listOf(this) + (this as? EmittableWithChildren)?.children.orEmpty().flatMap { it.walk() }

    private fun List<Emittable>.texts() = filterIsInstance<EmittableWithText>().map { it.text }

    private fun List<Emittable>.images() =
        filterIsInstance<EmittableImage>().map {
            (it.provider as AndroidResourceImageProvider).resId
        }

    private fun List<Emittable>.clickTargets() = filter { node -> node.modifier.any { it is ActionModifier } }

    private fun Emittable.activityAction() =
        modifier.foldIn<StartActivityClassAction?>(null) { action, element ->
            (element as? ActionModifier)?.action as? StartActivityClassAction ?: action
        }!!

    private fun note(
        text: String,
        minute: Long,
    ): Note {
        val time = Instant.ofEpochSecond(minute * 60)
        return Note(
            id = minute.toString(),
            text = text,
            labelIds = emptyList(),
            pinned = false,
            createdAt = time,
            updatedAt = time,
            deletedAt = null,
        )
    }

    private val small = DpSize(40.dp, 40.dp)
    private val wide = DpSize(180.dp, 40.dp)
    private val large = DpSize(224.dp, 110.dp)
    private val focusKey = ActionParameters.Key<Boolean>(EXTRA_FOCUS_COMPOSER)
}
