package io.github.caffelatte23.futaba.core.link

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.testing.FakeNoteRepository
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL

class LinkTitleFetcherTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
    private val base = "http://127.0.0.1:${server.address.port}"

    // The loopback test server is plain http, so the production destination check is replaced here.
    private fun fetcher(
        timeoutMs: Int = 10_000,
        totalMs: Long = 15_000,
        validate: (URL) -> Boolean = { true },
    ) = LinkTitleFetcher(timeoutMs, totalMs, validate)

    @After
    fun tearDown() = server.stop(0)

    @Suppress("LongParameterList") // test helper with named defaults
    private fun serve(
        path: String,
        status: Int = 200,
        type: String? = "text/html; charset=utf-8",
        body: ByteArray = ByteArray(0),
        delayMs: Long = 0,
        location: String? = null,
    ) = server.createContext(path) { ex ->
        if (delayMs > 0) Thread.sleep(delayMs)
        type?.let { ex.responseHeaders.add("Content-Type", it) }
        location?.let { ex.responseHeaders.add("Location", it) }
        ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) ex.responseBody.write(body)
        ex.close()
    }

    private fun title(
        html: String,
        type: String? = "text/html",
    ) = parseTitle(html.toByteArray(), type)

    @Test
    fun parsesOgTitleBeforeTitle() {
        val html = """<html><head><title>Fallback</title>
            <meta content="OG &amp; Title" property="og:title"></head></html>"""
        assertThat(title(html)).isEqualTo("OG & Title")
        assertThat(title("<title>\n Only  Title </title>")).isEqualTo("Only Title")
        assertThat(title("<p>none</p>")).isNull()
    }

    @Test
    fun emptyOgContentFallsBackToTitle() {
        assertThat(title("""<meta property="og:title" content=""><title>Real</title>""")).isEqualTo("Real")
        assertThat(title("""<meta property='og:title' content=''><title>Real</title>""")).isEqualTo("Real")
    }

    @Test
    fun decodesShiftJisByMetaCharset() {
        val html = """<html><head><meta charset="Shift_JIS"><title>日本語のタイトル</title></head>"""
        assertThat(parseTitle(html.toByteArray(charset("Shift_JIS")), "text/html")).isEqualTo("日本語のタイトル")
        val byHeader = "<title>日本語</title>".toByteArray(charset("EUC-JP"))
        assertThat(parseTitle(byHeader, "text/html; charset=EUC-JP")).isEqualTo("日本語")
        val byHttpEquiv =
            """<meta http-equiv="Content-Type" content="text/html; charset=Shift_JIS"><title>日本語</title>"""
        assertThat(parseTitle(byHttpEquiv.toByteArray(charset("Shift_JIS")), "text/html")).isEqualTo("日本語")
    }

    @Test
    fun charsetInPageTextIsIgnored() {
        val html = "<title>日本語</title><p>use charset=Shift_JIS in your header</p>"
        assertThat(title(html)).isEqualTo("日本語")
    }

    @Test
    fun decodesNamedAndNumericEntities() {
        val html =
            "<title>&amp;&lt;&gt;&quot;&#39;&apos;&nbsp;&copy;&reg;&hellip;&mdash;&ndash;&#x3042;&#12354;</title>"
        assertThat(title(html)).isEqualTo("&<>\"'' ©®…—–ああ")
    }

    @Test
    fun fetchReadsTitleOverHttp() {
        serve("/ok", body = "<title>Hello</title>".toByteArray())
        assertThat(fetcher().fetch("$base/ok")).isEqualTo("Hello")
    }

    @Test
    fun fetchFailuresReturnNull() {
        serve("/missing", status = 404, body = "<title>Gone</title>".toByteArray())
        serve("/json", type = "application/json", body = "<title>x</title>".toByteArray())
        serve("/slow", body = "<title>late</title>".toByteArray(), delayMs = 1_500)
        val fetcher = fetcher(timeoutMs = 300)
        assertThat(fetcher.fetch("$base/missing")).isNull()
        assertThat(fetcher.fetch("$base/json")).isNull()
        assertThat(fetcher.fetch("$base/slow")).isNull()
        assertThat(fetcher.fetch("ftp://example.com/")).isNull()
        assertThat(fetcher.fetch("not a url")).isNull()
    }

    @Test
    fun followsRedirectsUpToThreeHopsAndChecksEachOne() {
        serve("/ok", body = "<title>Hello</title>".toByteArray())
        serve("/r3", status = 302, type = null, location = "$base/ok")
        serve("/r2", status = 302, type = null, location = "$base/r3")
        serve("/r1", status = 302, type = null, location = "$base/r2")
        serve("/r0", status = 302, type = null, location = "$base/r1")
        serve("/toPrivate", status = 302, type = null, location = "$base/private")
        serve("/private", body = "<title>Secret</title>".toByteArray())

        assertThat(fetcher().fetch("$base/r1")).isEqualTo("Hello")
        assertThat(fetcher().fetch("$base/r0")).isNull()
        assertThat(fetcher(validate = { !it.path.startsWith("/private") }).fetch("$base/toPrivate")).isNull()
    }

    @Test
    fun overallDeadlineStopsSlowDrip() {
        server.createContext("/drip") { ex ->
            ex.responseHeaders.add("Content-Type", "text/html")
            ex.sendResponseHeaders(200, 0)
            repeat(30) {
                runCatching {
                    ex.responseBody.write('a'.code)
                    ex.responseBody.flush()
                }
                Thread.sleep(100)
            }
            ex.close()
        }
        val started = System.nanoTime()
        assertThat(fetcher(timeoutMs = 5_000, totalMs = 600).fetch("$base/drip")).isNull()
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2_000)
    }

    @Test
    fun onlyPublicHttpsDestinationsAreAllowed() {
        assertThat(isPublicHttps(URL("https://93.184.216.34/"))).isTrue()
        assertThat(isPublicHttps(URL("http://93.184.216.34/"))).isFalse()
    }

    @Test
    fun nonGloballyRoutableAddressesAreRejected() {
        val blocked =
            listOf(
                "127.0.0.1",
                "0.0.0.0",
                "0.1.2.3",
                "10.0.0.5",
                "172.16.0.1",
                "192.168.1.1",
                "169.254.1.1",
                "100.64.0.1",
                "100.127.255.254",
                "192.0.0.8",
                "192.0.2.1",
                "198.18.0.1",
                "198.19.255.1",
                "198.51.100.7",
                "203.0.113.9",
                "224.0.0.1",
                "240.0.0.1",
                "255.255.255.255",
                "::1",
                "::",
                "fe80::1",
                "fd00::1",
                "fc00::1",
                "ff02::1",
                "2001:db8::1",
                "100::1",
                "3fff::1",
                "3fff:fff::1",
                "2001::1",
                "2001:1ff::1",
                "2002::1",
                "4000::1",
                "1fff::1",
                "::ffff:100.64.0.1",
                "::ffff:10.0.0.1",
                "::ffff:127.0.0.1",
                "::ffff:192.0.2.1",
            )
        blocked.forEach { assertThat(isPublicAddress(InetAddress.getByName(it))).isFalse() }
        listOf(
            "93.184.216.34",
            "8.8.8.8",
            "100.63.255.255",
            "100.128.0.1",
            "198.20.0.1",
            "2606:4700:4700::1111",
            "2001:200::1",
            "2a00:1450::1",
            "2000::1",
            "3ffe::1",
        ).forEach { assertThat(isPublicAddress(InetAddress.getByName(it))).isTrue() }
    }

    @Test
    fun delayedHeadersAreCutOffByTheOverallDeadline() {
        serve("/late", body = "<title>late</title>".toByteArray(), delayMs = 2_000)
        val started = System.nanoTime()
        assertThat(fetcher(timeoutMs = 10_000, totalMs = 300).fetch("$base/late")).isNull()
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(1_500)
    }

    @Test
    fun stalledBodyIsCutOffByTheOverallDeadline() {
        server.createContext("/stall") { ex ->
            ex.responseHeaders.add("Content-Type", "text/html")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write("<title>x".toByteArray())
            ex.responseBody.flush()
            Thread.sleep(2_500)
            ex.close()
        }
        val started = System.nanoTime()
        assertThat(fetcher(timeoutMs = 10_000, totalMs = 400).fetch("$base/stall")).isNull()
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(1_500)
    }

    @Test
    fun hangingServerCheckSkipsTheFetch() =
        runBlocking {
            var fetches = 0
            val fake = FakeNoteRepository()
            val hanging =
                object : NoteRepository by fake {
                    override suspend fun linkTarget(
                        uid: String,
                        id: String,
                    ): String? = awaitCancellation()
                }
            val id = fake.add("memo https://example.test/a")

            applyLinkTitle({ fetches++.let { "T" } }, hanging, fake.uid, id, "https://example.test/a", waitMs = 200)

            assertThat(fetches).isEqualTo(0)
        }

    @Test
    fun titleFetchFailureLeavesNoteUntouched() =
        runBlocking {
            serve("/missing", status = 404)
            val repo = FakeNoteRepository()
            val url = "https://example.test/missing"
            val id = repo.add("memo $url")
            val before = repo.noteById(id)

            applyLinkTitle({ fetcher().fetch("$base/missing") }, repo, repo.uid, id, url)

            assertThat(repo.noteById(id)).isEqualTo(before)
            assertThat(repo.setLinkTitleCalls).isEmpty()
        }

    @Test
    fun workIsSkippedWhenOwnerOrUrlNoLongerMatch() =
        runBlocking {
            var fetches = 0
            val counting: (String) -> String? = { fetches++.let { "T" } }
            val repo = FakeNoteRepository()
            val url = "https://example.test/a"
            val id = repo.add("memo $url")

            applyLinkTitle(counting, repo, "someone-else", id, url)
            applyLinkTitle(counting, repo, repo.uid, id, "https://example.test/other")
            assertThat(fetches).isEqualTo(0)

            repo.updateText(id, "no link")
            applyLinkTitle(counting, repo, repo.uid, id, url)
            assertThat(fetches).isEqualTo(0)

            repo.updateText(id, "again $url")
            applyLinkTitle(counting, repo, repo.uid, id, url)
            assertThat(repo.noteById(id)?.linkTitle).isEqualTo("T")
            assertThat(repo.noteById(id)?.linkUrl).isEqualTo(url)
        }
}
