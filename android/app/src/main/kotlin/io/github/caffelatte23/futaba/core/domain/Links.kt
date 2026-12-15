package io.github.caffelatte23.futaba.core.domain

import io.github.caffelatte23.futaba.core.model.Note
import java.net.URI

private val urlPattern = Regex("""https://[^\s<>"]+""")
private val trailingPunctuation = Regex("""[.,;:!?)\]}'"、。，．！？）」』】]+$""")

/** The first https URL in [text], without trailing punctuation; the same rule as the Chrome extension. */
fun firstUrl(text: String): String? =
    urlPattern
        .find(text)
        ?.value
        ?.replace(trailingPunctuation, "")
        ?.takeIf { hostOf(it) != null }

private fun hostOf(url: String): String? = runCatching { URI(url).host }.getOrNull()?.takeIf { it.isNotEmpty() }

/** What a text edit means for the note's stored link. */
sealed interface LinkChange {
    data object Keep : LinkChange

    data object Clear : LinkChange

    data class Fetch(
        val url: String,
    ) : LinkChange
}

fun linkChange(
    text: String,
    currentUrl: String?,
    currentTitle: String? = null,
): LinkChange {
    val first = firstUrl(text)
    return when {
        first == null -> if (currentUrl != null || currentTitle != null) LinkChange.Clear else LinkChange.Keep
        first == currentUrl -> LinkChange.Keep
        else -> LinkChange.Fetch(first)
    }
}

data class LinkPreview(
    val title: String,
    val domain: String,
    val url: String,
)

/** The link row of a note: only when a title was stored for the URL the text still starts with. */
fun Note.linkPreview(): LinkPreview? {
    val url = linkUrl?.takeIf { it == firstUrl(text) } ?: return null
    val shownTitle = linkTitle?.trim()?.takeIf { it.isNotEmpty() }
    return shownTitle?.let { LinkPreview(it, hostOf(url)?.removePrefix("www.") ?: url, url) }
}
