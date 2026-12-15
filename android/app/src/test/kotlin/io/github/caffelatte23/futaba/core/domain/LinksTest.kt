package io.github.caffelatte23.futaba.core.domain

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.model.Note
import org.junit.Test
import java.time.Instant

class LinksTest {
    @Test
    fun firstUrlIsHttpsOnlyWithoutTrailingPunctuation() {
        assertThat(firstUrl("見て（https://example.com/a?b=1）。 https://x.test")).isEqualTo("https://example.com/a?b=1")
        assertThat(firstUrl("http://plain.test then https://secure.test")).isEqualTo("https://secure.test")
        assertThat(firstUrl("http://plain.test only")).isNull()
        assertThat(firstUrl("ftp://example.com and https://")).isNull()
        assertThat(firstUrl("no link")).isNull()
    }

    @Test
    fun linkChangeFetchesKeepsOrClears() {
        assertThat(linkChange("see https://a.test/x", null)).isEqualTo(LinkChange.Fetch("https://a.test/x"))
        assertThat(linkChange("https://b.test", "https://a.test/x")).isEqualTo(LinkChange.Fetch("https://b.test"))
        assertThat(linkChange("edited https://a.test/x", "https://a.test/x")).isEqualTo(LinkChange.Keep)
        assertThat(linkChange("plain", null)).isEqualTo(LinkChange.Keep)
    }

    @Test
    fun urlRemovedClearsLinkFields() {
        assertThat(linkChange("plain text", "https://a.test/x")).isEqualTo(LinkChange.Clear)
        // A leftover title without a URL is cleared too.
        assertThat(linkChange("plain text", null, "Orphan title")).isEqualTo(LinkChange.Clear)
        assertThat(linkChange("http://plain.test", "https://a.test/x", "T")).isEqualTo(LinkChange.Clear)
    }

    @Test
    fun previewNeedsTitleAndMatchingFirstUrl() {
        val note = note("memo https://www.example.com/p", "https://www.example.com/p", " Title ")
        assertThat(note.linkPreview()).isEqualTo(LinkPreview("Title", "example.com", "https://www.example.com/p"))
        assertThat(note.copy(linkTitle = null).linkPreview()).isNull()
        assertThat(note.copy(text = "memo https://other.test").linkPreview()).isNull()
        assertThat(note.copy(linkUrl = null).linkPreview()).isNull()
    }

    private fun note(
        text: String,
        url: String?,
        title: String?,
    ) = Note("id", text, emptyList(), false, Instant.EPOCH, Instant.EPOCH, null, url, title)
}
