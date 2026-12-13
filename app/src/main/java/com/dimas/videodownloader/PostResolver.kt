package com.dimas.videodownloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

val TWEET_REGEX = Regex(
    """https?://(?:www\.|mobile\.)?(?:x|twitter|fxtwitter|vxtwitter)\.com/(?:[^/\s]+)/status(?:es)?/(\d+)"""
)

private val ANY_URL = Regex("""https?://[^\s"'<>\\]+""")

private fun hostIs(host: String, domain: String) = host == domain || host.endsWith(".$domain")

/** Token untuk endpoint syndication (rumus yang sama dengan embed X). */
private fun syndicationToken(id: String): String {
    val v = id.toDouble() / 1e15 * Math.PI
    val intPart = v.toLong()
    var frac = v - intPart
    val sb = StringBuilder(java.lang.Long.toString(intPart, 36)).append('.')
    repeat(12) {
        frac *= 36
        val d = frac.toInt()
        sb.append(Character.forDigit(d, 36))
        frac -= d
    }
    return sb.toString().replace(Regex("(0+|\\.)"), "")
}

/** Ikuti redirect t.co secara manual (UA curl supaya dibalas 301 + Location). */
private fun resolveRedirects(url: String): String {
    var cur = url
    repeat(5) {
        val c = URL(cur).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "curl/8.4.0")
        try {
            val loc = c.getHeaderField("Location")
            if (c.responseCode in 300..399 && loc != null) cur = resolveUrl(cur, loc) else return cur
        } finally {
            c.disconnect()
        }
    }
    return cur
}

/**
 * Baca postingan X lewat API publik tanpa login (fxtwitter / vxtwitter / syndication),
 * lalu ambil link eksternal di dalamnya (mis. mie.skin/e/...). Jika tidak ada link eksternal,
 * pakai video native X (mp4 resolusi tertinggi).
 */
suspend fun extractLinksFromPost(postUrl: String): List<String> = withContext(Dispatchers.IO) {
    val id = TWEET_REGEX.find(postUrl)?.groupValues?.get(1) ?: return@withContext emptyList()
    val endpoints = listOf(
        "https://api.fxtwitter.com/status/$id",
        "https://api.vxtwitter.com/Twitter/status/$id",
        "https://cdn.syndication.twimg.com/tweet-result?id=$id&lang=en&token=${syndicationToken(id)}"
    )

    val external = LinkedHashSet<String>()
    val nativeVideos = mutableListOf<String>()

    for (ep in endpoints) {
        val body = try {
            httpGet(ep, referer = null)
        } catch (e: Exception) {
            continue
        }
        val text = body.replace("\\/", "/").replace("\\u0026", "&")
        for (m in ANY_URL.findAll(text)) {
            var u = m.value.trimEnd('.', ',', ')')
            var host = try { URL(u).host.lowercase() } catch (e: Exception) { continue }

            if (host == "t.co") {
                u = try { resolveRedirects(u) } catch (e: Exception) { continue }
                host = try { URL(u).host.lowercase() } catch (e: Exception) { continue }
            }
            when {
                host == "video.twimg.com" -> if (u.substringBefore('?').endsWith(".mp4")) nativeVideos.add(u)
                hostIs(host, "x.com") || hostIs(host, "twitter.com") || hostIs(host, "twimg.com") ||
                    hostIs(host, "fxtwitter.com") || hostIs(host, "vxtwitter.com") || host == "t.co" -> Unit
                else -> external.add(u)
            }
        }
        if (external.isNotEmpty()) break
    }

    if (external.isNotEmpty()) return@withContext external.toList()

    // Pilih mp4 native dengan resolusi terbesar (pola /1280x720/ pada path)
    val best = nativeVideos.distinct().maxByOrNull { u ->
        Regex("""/(\d+)x(\d+)/""").find(u)?.let { it.groupValues[1].toInt() * it.groupValues[2].toInt() } ?: 0
    }
    listOfNotNull(best)
}
