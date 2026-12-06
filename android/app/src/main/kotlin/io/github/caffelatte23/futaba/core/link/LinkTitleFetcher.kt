package io.github.caffelatte23.futaba.core.link

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.Charset
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.timerTask

private const val MAX_BYTES = 64 * 1024
private const val TIMEOUT_MS = 10_000
private const val TOTAL_MS = 15_000L
private const val MAX_REDIRECTS = 3
private const val BUFFER_BYTES = 8 * 1024
private const val HEX_RADIX = 16
private const val HEX_PREFIX = 2
private const val HTTP_MULTIPLE_CHOICES = 300
private const val HTTP_MOVED = 301
private const val HTTP_FOUND = 302
private const val HTTP_SEE_OTHER = 303
private const val HTTP_TEMP_REDIRECT = 307
private const val HTTP_PERM_REDIRECT = 308
private val REDIRECTS = setOf(HTTP_MOVED, HTTP_FOUND, HTTP_SEE_OTHER, HTTP_TEMP_REDIRECT, HTTP_PERM_REDIRECT)
private const val MAX_TITLE_LENGTH = 300
private const val BYTE_MASK = 0xFF
private const val IPV6_BYTES = 16
private const val IPV4_BYTES = 4
private const val MAPPED_ZERO_BYTES = 10
private const val HTTP_OK = 200
private const val USER_AGENT = "Futaba/1.2 (Android)"

private val metaTag = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
private val attribute = Regex("""([a-zA-Z:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+))""")
private val titleTag =
    Regex("""<title\b[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val charsetInHeader = Regex("""charset\s*=\s*"?([\w:.-]+)""", RegexOption.IGNORE_CASE)
private val entity = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")
private val whitespace = Regex("""\s+""")
private val namedEntities =
    mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "copy" to "©",
        "reg" to "®",
        "hellip" to "…",
        "mdash" to "—",
        "ndash" to "–",
    )

// IPv4 ranges that are not globally routable (IANA special-purpose registry), as "address/prefix-bits".
private val blockedV4 =
    cidrs(
        "0.0.0.0/8",
        "10.0.0.0/8",
        "100.64.0.0/10",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "172.16.0.0/12",
        "192.0.0.0/24",
        "192.0.2.0/24",
        "192.168.0.0/16",
        "198.18.0.0/15",
        "198.51.100.0/24",
        "203.0.113.0/24",
        "224.0.0.0/4",
        "240.0.0.0/4",
    )

// IPv6 is an allowlist: global unicast 2000::/3 minus the special-purpose blocks inside it.
private val allowedV6 = cidrs("2000::/3")
private val blockedV6 = cidrs("2001::/23", "2001:db8::/32", "3fff::/20", "2002::/16")

private fun cidrs(vararg ranges: String) =
    ranges.map { range ->
        val (address, bits) = range.split('/')
        InetAddress.getByName(address).address to bits.toInt()
    }

private fun inRange(
    address: ByteArray,
    range: Pair<ByteArray, Int>,
): Boolean {
    val (base, bits) = range
    if (base.size != address.size) return false
    val whole = bits / Byte.SIZE_BITS
    val rest = bits % Byte.SIZE_BITS
    val partial =
        rest == 0 || (address[whole].toInt() xor base[whole].toInt()) shr (Byte.SIZE_BITS - rest) and BYTE_MASK == 0
    return (0 until whole).all { address[it] == base[it] } && partial
}

/** True for globally routable addresses only; IPv4-mapped IPv6 forms are judged as their IPv4 address. */
fun isPublicAddress(address: InetAddress): Boolean {
    val bytes = address.address
    val mapped =
        bytes.size == IPV6_BYTES && bytes.take(MAPPED_ZERO_BYTES).all { it == 0.toByte() } &&
            bytes[MAPPED_ZERO_BYTES] == (-1).toByte() && bytes[MAPPED_ZERO_BYTES + 1] == (-1).toByte()
    val effective = if (mapped) bytes.copyOfRange(IPV6_BYTES - IPV4_BYTES, IPV6_BYTES) else bytes
    return if (effective.size == IPV4_BYTES) {
        blockedV4.none { inRange(effective, it) }
    } else {
        allowedV6.any { inRange(effective, it) } && blockedV6.none { inRange(effective, it) }
    }
}

/** Only https, and only to hosts whose addresses are all globally routable. */
fun isPublicHttps(url: URL): Boolean =
    url.protocol == "https" &&
        runCatching { InetAddress.getAllByName(url.host) }.getOrNull()?.all(::isPublicAddress) == true

/**
 * Reads the page title of an https URL: the first 64KB of the body, `og:title` before `<title>`. Redirects are
 * followed by hand (at most 3) and every hop must pass [validate]; [totalMs] bounds the whole fetch. Any failure
 * (non-2xx, timeout, non-HTML, unreadable) returns null; nothing is retried.
 */
class LinkTitleFetcher(
    private val timeoutMs: Int = TIMEOUT_MS,
    private val totalMs: Long = TOTAL_MS,
    private val validate: (URL) -> Boolean = ::isPublicHttps,
) {
    @Suppress("TooGenericExceptionCaught") // HttpURLConnection fails with varied runtime exceptions
    fun fetch(url: String): String? =
        try {
            val deadline = System.nanoTime() + totalMs * NANOS_PER_MS
            val inFlight = AtomicReference<HttpURLConnection?>()
            val expired = AtomicBoolean(false)
            // The watchdog cancels a blocked connect/header/body read, which per-read timeouts cannot bound.
            val watchdog = Timer(true)
            watchdog.schedule(
                timerTask {
                    expired.set(true)
                    inFlight.get()?.disconnect()
                },
                totalMs,
            )
            try {
                follow(URL(url), deadline, inFlight, expired).takeIf { !expired.get() && System.nanoTime() < deadline }
            } finally {
                watchdog.cancel()
            }
        } catch (_: Exception) {
            null
        }

    private fun follow(
        start: URL,
        deadline: Long,
        inFlight: AtomicReference<HttpURLConnection?>,
        expired: AtomicBoolean,
    ): String? {
        var next: URL? = start
        var result: String? = null
        var hops = 0
        while (next != null && hops <= MAX_REDIRECTS) {
            // The address lookup cannot be interrupted, so the budget is checked before and after it.
            val allowed = !expired.get() && validate(next) && !expired.get() && System.nanoTime() < deadline
            val step = if (allowed) hop(next, deadline, inFlight, expired) else Hop.Done(null)
            next = (step as? Hop.Redirect)?.to
            result = (step as? Hop.Done)?.title
            hops++
        }
        return result
    }

    private sealed interface Hop {
        data class Redirect(
            val to: URL,
        ) : Hop

        data class Done(
            val title: String?,
        ) : Hop
    }

    private fun hop(
        url: URL,
        deadline: Long,
        inFlight: AtomicReference<HttpURLConnection?>,
        expired: AtomicBoolean,
    ): Hop {
        val left = ((deadline - System.nanoTime()) / NANOS_PER_MS).toInt().coerceAtMost(timeoutMs)
        if (left <= 0) return Hop.Done(null)
        val connection = url.openConnection() as HttpURLConnection
        inFlight.set(connection)
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = left
            connection.readTimeout = left
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            val code = connection.responseCode
            val location = connection.getHeaderField("Location")
            when {
                expired.get() -> Hop.Done(null)
                location != null && code in REDIRECTS -> Hop.Redirect(URL(url, location))
                else -> Hop.Done(readTitle(connection, code, deadline))
            }
        } finally {
            inFlight.set(null)
            connection.disconnect()
        }
    }

    private fun readTitle(
        connection: HttpURLConnection,
        code: Int,
        deadline: Long,
    ): String? {
        val type = connection.contentType
        if (code !in HTTP_OK until HTTP_MULTIPLE_CHOICES || type == null || "html" !in type.lowercase()) return null
        return connection.inputStream.use { readHead(it, deadline) }?.let { parseTitle(it, type) }
    }
}

private const val NANOS_PER_MS = 1_000_000L

private fun readHead(
    input: InputStream,
    deadline: Long,
): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(BUFFER_BYTES)
    while (out.size() < MAX_BYTES) {
        if (System.nanoTime() > deadline) return null
        val n = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

private fun attributes(tag: String) =
    attribute.findAll(tag).associate { m ->
        m.groupValues[1].lowercase() to
            m.groups
                .drop(1)
                .drop(1)
                .firstNotNullOfOrNull { it }
                ?.value
                .orEmpty()
    }

/** The charset from the Content-Type header, else `<meta charset>` or `<meta http-equiv=content-type>`. */
private fun charsetOf(
    bytes: ByteArray,
    contentType: String?,
): Charset {
    // Meta tags are ASCII, so a Latin-1 view of the head is enough to find the declared charset.
    val name =
        contentType?.let { charsetInHeader.find(it)?.groupValues?.get(1) }
            ?: metaTag.findAll(String(bytes, Charsets.ISO_8859_1)).firstNotNullOfOrNull { tag ->
                val attrs = attributes(tag.value)
                attrs["charset"]?.takeIf { it.isNotBlank() }
                    ?: attrs["content"]
                        ?.takeIf { attrs["http-equiv"].equals("content-type", ignoreCase = true) }
                        ?.let { charsetInHeader.find(it)?.groupValues?.get(1) }
            }
    return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
}

/** `og:title` if present and non-empty, else `<title>`; entities decoded, whitespace collapsed; null when empty. */
fun parseTitle(
    bytes: ByteArray,
    contentType: String?,
): String? {
    val html = String(bytes, charsetOf(bytes, contentType))
    val og =
        metaTag.findAll(html).firstNotNullOfOrNull { tag ->
            val attrs = attributes(tag.value)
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
        val e = m.groupValues[1]
        if (e[0] != '#') {
            namedEntities[e] ?: m.value
        } else {
            val code = if (e[1] == 'x') e.drop(HEX_PREFIX).toIntOrNull(HEX_RADIX) else e.drop(1).toIntOrNull()
            code?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
        }
    }
