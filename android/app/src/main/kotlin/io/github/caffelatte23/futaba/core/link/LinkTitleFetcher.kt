package io.github.caffelatte23.futaba.core.link

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset

private const val MAX_BYTES = 64 * 1024
private const val TIMEOUT_MS = 10_000
private const val BUFFER_BYTES = 8 * 1024
private const val HEX_RADIX = 16
private const val HEX_PREFIX = 2
private const val HTTP_OK = 200
private const val HTTP_MULTIPLE_CHOICES = 300
private const val MAX_TITLE_LENGTH = 300
private const val USER_AGENT = "Futaba/1.2 (Android)"

private val metaTag = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
private val attribute = Regex("""([a-zA-Z:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+))""")
private val titleTag =
    Regex("""<title\b[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val charsetInMeta = Regex("""charset\s*=\s*["']?([\w:.-]+)""", RegexOption.IGNORE_CASE)
private val charsetInHeader = Regex("""charset\s*=\s*"?([\w:.-]+)""", RegexOption.IGNORE_CASE)
private val entity = Regex("""&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos|nbsp);""")
private val whitespace = Regex("""\s+""")

/**
 * Reads the page title of an http(s) URL: the first 64KB of the body, `og:title` before `<title>`.
 * Any failure (non-2xx, timeout, non-HTML, unreadable) returns null; nothing is retried.
 */
class LinkTitleFetcher(
    private val timeoutMs: Int = TIMEOUT_MS,
) {
    @Suppress("TooGenericExceptionCaught") // HttpURLConnection fails with varied runtime exceptions
    fun fetch(url: String): String? =
        try {
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                null
            } else {
                read(URL(url))
            }
        } catch (_: Exception) {
            null
        }

    private fun read(url: URL): String? {
        val connection = url.openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            val type = connection.contentType
            if (connection.responseCode !in HTTP_OK until HTTP_MULTIPLE_CHOICES || type == null ||
                "html" !in type.lowercase()
            ) {
                return null
            }
            parseTitle(connection.inputStream.use(::readHead), type)
        } finally {
            connection.disconnect()
        }
    }
}

private fun readHead(input: InputStream): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(BUFFER_BYTES)
    while (out.size() < MAX_BYTES) {
        val n = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

private fun charsetOf(
    bytes: ByteArray,
    contentType: String?,
): Charset {
    // Meta tags are ASCII, so a Latin-1 view of the head is enough to find the declared charset.
    val name =
        contentType?.let { charsetInHeader.find(it)?.groupValues?.get(1) }
            ?: charsetInMeta.find(String(bytes, Charsets.ISO_8859_1))?.groupValues?.get(1)
    return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
}

/** `og:title` if present, else `<title>`; entities decoded, whitespace collapsed; null when empty. */
fun parseTitle(
    bytes: ByteArray,
    contentType: String?,
): String? {
    val html = String(bytes, charsetOf(bytes, contentType))
    val og =
        metaTag.findAll(html).firstNotNullOfOrNull { tag ->
            val attrs =
                attribute
                    .findAll(tag.value)
                    .associate { m -> m.groupValues[1].lowercase() to m.groupValues.drop(2).first { it.isNotEmpty() } }
            attrs["content"].takeIf { attrs["property"].equals("og:title", ignoreCase = true) }
        }
    val raw = og?.takeIf { it.isNotBlank() } ?: titleTag.find(html)?.groupValues?.get(1)
    return raw
        ?.let(::decodeEntities)
        ?.replace(whitespace, " ")
        ?.trim()
        ?.take(MAX_TITLE_LENGTH)
        ?.ifEmpty { null }
}

private fun decodeEntities(text: String) =
    entity.replace(text) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> {
                "&"
            }

            "lt" -> {
                "<"
            }

            "gt" -> {
                ">"
            }

            "quot" -> {
                "\""
            }

            "apos" -> {
                "'"
            }

            "nbsp" -> {
                " "
            }

            else -> {
                val code = if (e[1] == 'x') e.drop(HEX_PREFIX).toIntOrNull(HEX_RADIX) else e.drop(1).toIntOrNull()
                code?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
    }
