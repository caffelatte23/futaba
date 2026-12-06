package io.github.caffelatte23.futaba.core.link

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import io.github.caffelatte23.futaba.core.model.Note
import io.github.caffelatte23.futaba.testing.FakeNoteRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import java.net.InetSocketAddress

class LinkTitleFetcherTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
    private val base = "http://127.0.0.1:${server.address.port}"

    @After
    fun tearDown() = server.stop(0)

    private fun serve(
        path: String,
        status: Int = 200,
        type: String? = "text/html; charset=utf-8",
        body: ByteArray = ByteArray(0),
        delayMs: Long = 0,
    ) = server.createContext(path) { ex ->
        if (delayMs > 0) Thread.sleep(delayMs)
        type?.let { ex.responseHeaders.add("Content-Type", it) }
        ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) ex.responseBody.write(body)
        ex.close()
    }

    @Test
    fun parsesOgTitleBeforeTitle() {
        val html = """<html><head><title>Fallback</title>
            <meta content="OG &amp; Title" property="og:title"></head></html>"""
        assertThat(parseTitle(html.toByteArray(), "text/html")).isEqualTo("OG & Title")
        assertThat(parseTitle("<title>\n Only  Title </title>".toByteArray(), "text/html")).isEqualTo("Only Title")
        assertThat(parseTitle("<p>none</p>".toByteArray(), "text/html")).isNull()
    }

    @Test
    fun decodesShiftJisByMetaCharset() {
        val html = """<html><head><meta charset="Shift_JIS"><title>日本語のタイトル</title></head>"""
        assertThat(parseTitle(html.toByteArray(charset("Shift_JIS")), "text/html")).isEqualTo("日本語のタイトル")
        val byHeader = "<title>日本語</title>".toByteArray(charset("EUC-JP"))
        assertThat(parseTitle(byHeader, "text/html; charset=EUC-JP")).isEqualTo("日本語")
    }

    @Test
    fun fetchReadsTitleOverHttp() {
        serve("/ok", body = "<title>Hello</title>".toByteArray())
        assertThat(LinkTitleFetcher().fetch("$base/ok")).isEqualTo("Hello")
    }

    @Test
    fun fetchFailuresReturnNull() {
        serve("/missing", status = 404, body = "<title>Gone</title>".toByteArray())
        serve("/json", type = "application/json", body = "<title>x</title>".toByteArray())
        serve("/slow", body = "<title>late</title>".toByteArray(), delayMs = 1_500)
        val fetcher = LinkTitleFetcher(timeoutMs = 300)
        assertThat(fetcher.fetch("$base/missing")).isNull()
        assertThat(fetcher.fetch("$base/json")).isNull()
        assertThat(fetcher.fetch("$base/slow")).isNull()
        assertThat(fetcher.fetch("ftp://example.com/")).isNull()
        assertThat(fetcher.fetch("not a url")).isNull()
    }

    @Test
    fun titleFetchFailureLeavesNoteUntouched() =
        runBlocking {
            serve("/missing", status = 404)
            val repo = FakeNoteRepository()
            val url = "$base/missing"
            val id = repo.add("memo $url")
            val before = repo.noteById(id)

            applyLinkTitle(LinkTitleFetcher(), repo, id, url)

            assertThat(repo.noteById(id)).isEqualTo(before)
            assertThat(repo.setLinkTitleCalls).isEmpty()
        }

    @Test
    fun fetchedTitleIsWrittenOnlyWhileFirstUrlStillMatches() =
        runBlocking {
            serve("/ok", body = "<title>Hello</title>".toByteArray())
            val repo = FakeNoteRepository()
            val url = "$base/ok"
            val id = repo.add("memo $url")

            repo.updateText(id, "changed https://elsewhere.test")
            applyLinkTitle(LinkTitleFetcher(), repo, id, url)
            assertThat(repo.noteById(id)?.linkTitle).isNull()

            repo.updateText(id, "back $url")
            applyLinkTitle(LinkTitleFetcher(), repo, id, url)
            val note: Note = repo.noteById(id)!!
            assertThat(note.linkUrl).isEqualTo(url)
            assertThat(note.linkTitle).isEqualTo("Hello")
        }
}
