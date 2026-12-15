package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.designsystem.FutabaTheme
import io.github.caffelatte23.futaba.core.model.Note
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class LinkRowClickTest {
    @get:Rule val compose = createComposeRule()

    private val url = "https://example.com/page"
    private val note =
        Note(
            id = "n1",
            text = "memo $url",
            labelIds = emptyList(),
            pinned = false,
            createdAt = Instant.parse("2026-01-01T00:00:00Z"),
            updatedAt = Instant.parse("2026-01-01T00:00:00Z"),
            deletedAt = null,
            linkUrl = url,
            linkTitle = "Title",
        )
    private val opened = mutableListOf<String>()
    private var cardClicks = 0
    private var cardLongClicks = 0

    private fun show(
        selecting: Boolean,
        handler: UriHandler =
            object : UriHandler {
                override fun openUri(uri: String) {
                    opened += uri
                }
            },
    ) {
        compose.setContent {
            FutabaTheme {
                CompositionLocalProvider(LocalUriHandler provides handler) {
                    NoteCard(
                        note,
                        LabelNames(emptyMap()),
                        onClick = { cardClicks++ },
                        selecting = selecting,
                        onLongClick = { cardLongClicks++ },
                    )
                }
            }
        }
    }

    @Test
    fun tapOpensUrlWithoutCardClick() {
        show(selecting = false)
        compose.onNodeWithText("Title").performClick()
        assertThat(opened).containsExactly(url)
        assertThat(cardClicks).isEqualTo(0)
    }

    @Test
    fun tapWhileSelectingTogglesCardAndOpensNothing() {
        show(selecting = true)
        compose.onNodeWithText("Title").performClick()
        assertThat(opened).isEmpty()
        assertThat(cardClicks).isEqualTo(1)
    }

    @Test
    fun longPressTriggersCardLongClick() {
        show(selecting = false)
        compose.onNodeWithText("Title").performTouchInput { longClick() }
        assertThat(cardLongClicks).isEqualTo(1)
        assertThat(opened).isEmpty()
    }

    @Test
    fun throwingHandlerDoesNotCrash() {
        show(
            selecting = false,
            handler =
                object : UriHandler {
                    override fun openUri(uri: String) {
                        opened += uri
                        throw IllegalArgumentException("no app")
                    }
                },
        )
        compose.onNodeWithText("Title").performClick()
        assertThat(opened).containsExactly(url)
        assertThat(cardClicks).isEqualTo(0)
    }

    @Test
    fun cardAndLinkRowKeepSeparateClickActions() {
        show(selecting = false)
        compose.onNodeWithText("memo", substring = true).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        compose.onNodeWithText("Title").assert(
            SemanticsMatcher("onClick label is リンクを開く") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "リンクを開く"
            },
        )
    }
}
