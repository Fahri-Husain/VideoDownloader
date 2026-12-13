package com.dimas.videodownloader

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/** Hasil unduhan yang tersimpan di Galeri. */
class SavedFile(val name: String, val uri: android.net.Uri, val sizeBytes: Long)

private const val MIN_VALID_BYTES = 20_000L

private val MEDIA_LINK = Regex("""https?://[^\s"'<>\\]+\.(?:mp4|m3u8)[^\s"'<>\\]*""")

/** Halaman stream tidak memuat link video langsung -> perlu browser tersembunyi. */
class NeedsBrowserException(message: String) : Exception(message)

private val SKIP_EXT = Regex("""\.(?:jpe?g|png|gif|webp|svg|css|js|ico|woff2?)(?:\?|$)""", RegexOption.IGNORE_CASE)

private val MEDIA_PATTERNS = listOf(
    MEDIA_LINK,
    Regex("""<source[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
    Regex("""<video[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
    Regex("""["']?(?:file|src|source|video_url|videoUrl|hls|url)["']?\s*[:=]\s*["']((?:https?:)?//[^"']+|/[^"']+)["']""", RegexOption.IGNORE_CASE)
)

private fun findMediaLink(body: String, base: String): String? {
    for (p in MEDIA_PATTERNS) for (m in p.findAll(body)) {
        val raw = m.groupValues.getOrNull(1).takeUnless { it.isNullOrEmpty() } ?: m.value
        val cand = try { resolveUrl(base, raw) } catch (e: Exception) { continue }
        if (cand != base && !SKIP_EXT.containsMatchIn(cand)) return cand
    }
    return null
}

private fun snippetOf(raw: String): String {
    val stripped = raw.replace(Regex("(?s)<(script|style).*?</\\1>"), " ")
        .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
    return (stripped.ifBlank { raw.replace(Regex("\\s+"), " ").trim() }).take(160)
}

/**
 * Unduh stream ke Galeri (Movies/Downloader). Mengembalikan nama file yang tersimpan.
 * Menangani: respons langsung (mp4), respons HTML yang membungkus link media, dan HLS (.m3u8).
 */
suspend fun downloadToGallery(
    context: Context,
    stream: ExtractedStream,
    onProgress: (Float) -> Unit
): Result<SavedFile> = withContext(Dispatchers.IO) {
    runCatching {
        var url = stream.streamUrl
        var referer = stream.referer
        var hops = 0

        while (hops++ < 4) {
            currentCoroutineContext().ensureActive()
            if (url.substringBefore('?').lowercase().endsWith(".m3u8")) {
                return@runCatching downloadHls(context, url, referer, stream, onProgress)
            }

            val conn = connectWithFallbacks(url, referer, stream.cookie)
            val type = (conn.contentType ?: "").lowercase()

            when {
                type.contains("mpegurl") -> {
                    conn.disconnect()
                    return@runCatching downloadHls(context, url, referer, stream, onProgress)
                }
                type.startsWith("image/") -> {
                    conn.disconnect()
                    error("Server mengembalikan gambar, bukan video")
                }
                type.startsWith("text/") || type.contains("json") -> {
                    val raw = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    val next = findMediaLink(unescapeUnicodeAndHtml(raw), url)
                        ?: throw NeedsBrowserException(
                            "Halaman stream tanpa link video langsung (cek VPN/WARP & token). Isi: " + snippetOf(raw)
                        )
                    referer = url
                    url = next
                }
                else -> {
                    val name = sanitizeFileName(stream.fileName, "mp4")
                    val total = conn.contentLengthLong
                    val saved = try {
                        saveToMediaStore(context, name, "video/mp4") { out ->
                            conn.inputStream.use { copyWithProgress(it, out, total, onProgress) }
                        }
                    } finally {
                        conn.disconnect()
                    }
                    return@runCatching saved
                }
            }
        }
        error("Terlalu banyak pengalihan saat mencari file video")
    }
}

private suspend fun copyWithProgress(
    input: InputStream,
    out: OutputStream,
    total: Long,
    onProgress: (Float) -> Unit
) {
    val buffer = ByteArray(64 * 1024)
    var copied = 0L
    var lastReported = -1f
    if (total <= 0) onProgress(-1f)
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = input.read(buffer)
        if (read == -1) break
        out.write(buffer, 0, read)
        copied += read
        if (total > 0) {
            val p = copied.toFloat() / total
            if (p - lastReported >= 0.01f) {
                lastReported = p
                onProgress(p)
            }
        }
    }
    out.flush()
}

private suspend fun downloadHls(
    context: Context,
    playlistUrl: String,
    referer: String,
    stream: ExtractedStream,
    onProgress: (Float) -> Unit
): SavedFile {
    var pUrl = playlistUrl
    var text = httpGet(pUrl, referer, stream.cookie)

    // Master playlist -> pilih varian bitrate tertinggi
    if (text.contains("#EXT-X-STREAM-INF")) {
        val lines = text.lines()
        var bestBw = -1L
        var bestUri: String? = null
        for (i in lines.indices) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
            val bw = Regex("""BANDWIDTH=(\d+)""").find(lines[i])?.groupValues?.get(1)?.toLong() ?: 0L
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()
            if (uri != null && bw > bestBw) {
                bestBw = bw
                bestUri = uri
            }
        }
        pUrl = resolveUrl(pUrl, bestUri ?: error("Master playlist tanpa varian"))
        text = httpGet(pUrl, referer, stream.cookie)
    }

    if (text.lines().any { it.startsWith("#EXT-X-KEY") && !it.contains("METHOD=NONE") }) {
        error("Stream HLS terenkripsi (AES/DRM) belum didukung")
    }

    val mapUri = Regex("""#EXT-X-MAP:.*URI=["']([^"']+)["']""").find(text)?.groupValues?.get(1)
    val segments = text.lines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { resolveUrl(pUrl, it) }
    if (segments.isEmpty()) error("Playlist HLS kosong")

    val fmp4 = mapUri != null
    val name = sanitizeFileName(stream.fileName, if (fmp4) "mp4" else "ts")
    val mime = if (fmp4) "video/mp4" else "video/mp2t"

    return saveToMediaStore(context, name, mime) { out ->
        if (mapUri != null) out.write(fetchWithRetry(resolveUrl(pUrl, mapUri), referer, stream.cookie))
        segments.forEachIndexed { i, seg ->
            currentCoroutineContext().ensureActive()
            out.write(fetchWithRetry(seg, referer, stream.cookie))
            onProgress((i + 1f) / segments.size)
        }
        out.flush()
    }
}

private suspend fun fetchWithRetry(url: String, referer: String, cookie: String?): ByteArray {
    var last: Throwable? = null
    repeat(3) {
        currentCoroutineContext().ensureActive()
        try {
            return httpGetBytes(url, referer, cookie)
        } catch (e: java.io.IOException) {
            last = e
        }
    }
    throw last ?: java.io.IOException("Gagal mengunduh segmen")
}

/** Pembungkus OutputStream yang mencatat jumlah byte yang ditulis. */
private class CountingOutputStream(private val inner: OutputStream) : OutputStream() {
    var count = 0L
        private set

    override fun write(b: Int) {
        inner.write(b)
        count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        inner.write(b, off, len)
        count += len
    }

    override fun flush() = inner.flush()

    override fun close() = inner.close()
}

/** Simpan ke Movies/Downloader lewat MediaStore (IS_PENDING) agar langsung muncul di Galeri. */
private suspend fun saveToMediaStore(
    context: Context,
    fileName: String,
    mime: String,
    write: suspend (OutputStream) -> Unit
): SavedFile {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Video.Media.MIME_TYPE, mime)
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Downloader")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val uri = resolver.insert(collection, values) ?: error("Gagal membuat entri MediaStore")
    return try {
        val out = resolver.openOutputStream(uri) ?: error("Gagal membuka OutputStream")
        // Hitung byte yang benar-benar tertulis. Kolom MediaStore.SIZE tidak bisa dipercaya selama
        // IS_PENDING = 1 (di banyak HP nilainya masih 0 walau file sudah penuh tertulis).
        val counter = CountingOutputStream(out)
        counter.use { write(it) }
        val size = counter.count
        if (size < MIN_VALID_BYTES) {
            error("File hasil unduhan terlalu kecil (${formatSize(size)}): server tidak memberi video. Coba lagi dengan VPN/WARP mati.")
        }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        SavedFile(fileName, uri, size)
    } catch (e: Throwable) {
        resolver.delete(uri, null, null)
        throw e
    }
}