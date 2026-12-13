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

/** Server menjawab status error (>= 400) untuk semua variasi header yang dicoba. */
class HttpStatusException(val code: Int, url: String) : java.io.IOException(
    if (code == 401 || code == 403)
        "Server menolak akses (HTTP $code). Link file langsung ini mungkin hanya bisa dibuka dari situs asalnya; coba tempel link halaman videonya."
    else
        "Server menjawab HTTP $code untuk $url"
)

private val BROWSER_LIKE_HEADERS = mapOf(
    "Accept" to "*/*",
    "Accept-Language" to "en-US,en;q=0.9",
    "Range" to "bytes=0-",
    "Sec-Fetch-Dest" to "video",
    "Sec-Fetch-Mode" to "no-cors",
    "Sec-Fetch-Site" to "cross-site"
)

/**
 * Buka & sambungkan koneksi. Bila server menjawab 401/403 (biasanya proteksi hotlink), coba lagi
 * dengan variasi: tanpa Referer (seperti membuka link langsung di browser), Referer = situs CDN-nya,
 * lalu header ala browser. Mengembalikan koneksi yang sudah tersambung dengan status < 400.
 */
fun connectWithFallbacks(
    url: String,
    referer: String?,
    cookie: String? = null,
    configure: (HttpURLConnection) -> Unit = {}
): HttpURLConnection {
    val first = referer?.takeIf { it.isNotBlank() }
    val origin = runCatching { URL(url).let { "${it.protocol}://${it.host}/" } }.getOrNull()
    val variants = listOf<Pair<String?, Boolean>>(first to false, null to false, origin to false, null to true).distinct()
    var lastCode = 0
    for ((ref, browserLike) in variants) {
        val c = openConnection(url, ref, cookie)
        if (browserLike) BROWSER_LIKE_HEADERS.forEach { (k, v) -> c.setRequestProperty(k, v) }
        configure(c)
        c.connect()
        val code = c.responseCode
        if (code < 400) return c
        c.disconnect()
        lastCode = code
        if (code != 401 && code != 403) break
    }
    throw HttpStatusException(lastCode, url)
}

fun httpGet(url: String, referer: String?, cookie: String? = null): String {
    val conn = connectWithFallbacks(url, referer, cookie) { it.readTimeout = 20_000 }
    return try {
        conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

fun httpGetBytes(url: String, referer: String?, cookie: String? = null): ByteArray {
    val conn = connectWithFallbacks(url, referer, cookie)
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

private val FALLBACK_NAME = Regex("""^video_\d+(\.\w+)?$""")

/** Nama cadangan hasil [sanitizeFileName] saat judul kosong (video_<angka>.mp4). */
fun isFallbackName(name: String): Boolean = FALLBACK_NAME.matches(name.trim())

/** Bersihkan nama file dan pastikan berekstensi [ext]. */
fun sanitizeFileName(raw: String, ext: String = "mp4"): String {
    val stripped = raw.trim()
        .replace(Regex("""\.(mp4|m3u8|ts|mkv|webm)$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        .trim('.', ' ')
    val base = stripped.ifBlank { "video_${System.currentTimeMillis()}" }
    return "$base.$ext"
}