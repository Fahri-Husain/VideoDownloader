package com.dimas.videodownloader

import java.net.HttpURLConnection
import java.net.URL

const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Mobile Safari/537.36"

private val URL_REGEX = Regex("""https?://[^\s"'<>]+""")

/** Ambil semua URL unik dari teks yang ditempel (daftar link atau postingan panjang). */
fun parseUrlsFromInput(raw: String): List<String> =
    URL_REGEX.findAll(raw)
        .map { it.value.trimEnd('.', ',', ')', ']', ';') }
        .distinct()
        .toList()

fun openConnection(
    url: String,
    referer: String?,
    cookie: String? = null,
    readTimeoutMs: Int = 30_000
): HttpURLConnection =
    (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        instanceFollowRedirects = true
        connectTimeout = 15_000
        readTimeout = readTimeoutMs
        setRequestProperty("User-Agent", USER_AGENT)
        if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
        if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
    }

fun httpGet(url: String, referer: String?, cookie: String? = null): String {
    val conn = openConnection(url, referer, cookie, readTimeoutMs = 20_000)
    return try {
        conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

fun httpGetBytes(url: String, referer: String?, cookie: String? = null): ByteArray {
    val conn = openConnection(url, referer, cookie)
    return try {
        conn.inputStream.use { it.readBytes() }
    } finally {
        conn.disconnect()
    }
}

fun resolveUrl(baseUrl: String, target: String): String =
    URL(URL(baseUrl), target).toString()

fun unescapeHtml(text: String): String =
    text.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")

fun unescapeUnicodeAndHtml(text: String): String =
    unescapeHtml(text).replace("\\u0026", "&").replace("\\/", "/")

fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

/** Bersihkan nama file dan pastikan berekstensi [ext]. */
fun sanitizeFileName(raw: String, ext: String = "mp4"): String {
    val stripped = raw.trim()
        .replace(Regex("""\.(mp4|m3u8|ts|mkv|webm)$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        .trim('.', ' ')
    val base = stripped.ifBlank { "video_${System.currentTimeMillis()}" }
    return "$base.$ext"
}
