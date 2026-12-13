package com.dimas.videodownloader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_THUMB_WIDTH = 720
private const val HEAD_BYTES = 4 * 1024 * 1024
private const val MIN_HEAD_BYTES = 20_000

/** [touchedStream] true bila URL stream ikut diakses (token-nya mungkin sudah terpakai). */
class ThumbResult(val bitmap: ImageBitmap?, val note: String, val touchedStream: Boolean = false)

private class FrameAttempt(val bitmap: Bitmap?, val reason: String)

private fun Bitmap.limited(): Bitmap =
    if (width <= MAX_THUMB_WIDTH) this
    else Bitmap.createScaledBitmap(this, MAX_THUMB_WIDTH, (height * MAX_THUMB_WIDTH.toFloat() / width).toInt(), true)

/** Frame yang (hampir) seluruhnya hitam dianggap tidak layak jadi cover. */
private fun isMostlyBlack(b: Bitmap): Boolean {
    val s = Bitmap.createScaledBitmap(b, 16, 16, true)
    var sum = 0L
    for (y in 0 until 16) for (x in 0 until 16) {
        val p = s.getPixel(x, y)
        sum += (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
    }
    return sum / 256 < 12
}

/** Coba frame di 0s, 1s, 3s; ambil yang pertama tidak hitam. */
private fun bestFrame(r: MediaMetadataRetriever): Bitmap? {
    for (t in longArrayOf(0L, 1_000_000L, 3_000_000L)) {
        val f = try {
            r.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (e: Exception) {
            null
        } ?: continue
        if (!isMostlyBlack(f)) return f.limited()
    }
    return null
}

private fun fetchPoster(url: String, referer: String): Bitmap? {
    for (ref in listOf<String?>(referer, null)) {
        try {
            val c = openConnection(url, ref, null, 15_000)
            try {
                val bmp = c.inputStream.use { BitmapFactory.decodeStream(it) }
                if (bmp != null) return bmp.limited()
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            // coba tanpa Referer
        }
    }
    return null
}

/**
 * Cadangan bila tidak ada poster: ambil ~4 MB pertama stream (header Range) ke file sementara,
 * lalu ambil frame dari sana. Hanya berhasil bila stream langsung berupa video (bukan HTML/HLS)
 * dan metadata MP4 (moov) ada di awal file.
 */
private fun frameFromStreamHead(context: Context, stream: ExtractedStream): FrameAttempt {
    val tmp = File.createTempFile("cover_", ".mp4", context.cacheDir)
    try {
        var written = 0L
        val conn = try {
            connectWithFallbacks(stream.streamUrl, stream.referer, stream.cookie) {
                it.setRequestProperty("Range", "bytes=0-${HEAD_BYTES - 1}")
            }
        } catch (e: HttpStatusException) {
            return FrameAttempt(null, "HTTP ${e.code}")
        }
        try {
            val type = (conn.contentType ?: "").lowercase()
            if (type.startsWith("text/") || type.startsWith("image/") ||
                type.contains("json") || type.contains("mpegurl")
            ) return FrameAttempt(null, "tipe $type")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (written < HEAD_BYTES) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), HEAD_BYTES - written).toInt())
                        if (n == -1) break
                        out.write(buf, 0, n)
                        written += n
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (written < MIN_HEAD_BYTES) return FrameAttempt(null, "data hanya $written B")

        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(tmp.absolutePath)
            val f = bestFrame(r)
            return FrameAttempt(f, if (f == null) "frame tak terbaca/hitam" else "")
        } finally {
            try { r.release() } catch (ignored: Exception) {}
        }
    } catch (e: Exception) {
        return FrameAttempt(null, e.javaClass.simpleName)
    } finally {
        tmp.delete()
    }
}

/**
 * Cadangan kedua: biarkan MediaMetadataRetriever membaca URL stream sendiri (bisa loncat ke
 * metadata di akhir file, dan mengerti HLS). Header Referer/Cookie disertakan.
 */
private fun frameFromRemote(stream: ExtractedStream): FrameAttempt {
    val r = MediaMetadataRetriever()
    return try {
        val headers = HashMap<String, String>()
        headers["User-Agent"] = USER_AGENT
        if (stream.referer.isNotBlank()) headers["Referer"] = stream.referer
        if (!stream.cookie.isNullOrBlank()) headers["Cookie"] = stream.cookie
        r.setDataSource(stream.streamUrl, headers)
        val f = bestFrame(r)
        FrameAttempt(f, if (f == null) "frame tak terbaca/hitam" else "")
    } catch (e: Exception) {
        FrameAttempt(null, e.javaClass.simpleName)
    } finally {
        try { r.release() } catch (ignored: Exception) {}
    }
}

/**
 * Cover sebelum unduh: pakai poster dari halaman bila ada. Bila tidak ada (atau gagal dimuat),
 * coba ambil frame dari potongan awal stream. Cadangan itu menyentuh URL stream, jadi hasilnya
 * ditandai [ThumbResult.touchedStream] agar pemanggil bisa menyegarkan link sebelum unduh.
 */
suspend fun loadThumbnail(context: Context, stream: ExtractedStream): ThumbResult = withContext(Dispatchers.IO) {
    val poster = stream.thumbnailUrl
    if (poster != null) {
        val bmp = runInterruptible { fetchPoster(poster, stream.referer) }
        if (bmp != null) return@withContext ThumbResult(bmp.asImageBitmap(), "")
    }
    val head = runInterruptible { frameFromStreamHead(context, stream) }
    head.bitmap?.let { return@withContext ThumbResult(it.asImageBitmap(), "", touchedStream = true) }
    val remote = runInterruptible { frameFromRemote(stream) }
    remote.bitmap?.let { return@withContext ThumbResult(it.asImageBitmap(), "", touchedStream = true) }

    val why = if (poster == null) "halaman tidak menyediakan poster" else "poster gagal dimuat"
    ThumbResult(
        null,
        "$why; frame stream gagal (potongan awal: ${head.reason}; langsung: ${remote.reason}); cover muncul setelah diunduh",
        touchedStream = true
    )
}

/** Cover dari file hasil unduhan (lokal, andal): frame pertama yang tidak hitam. */
suspend fun thumbnailFromSavedFile(context: Context, uri: Uri): ImageBitmap? = withContext(Dispatchers.IO) {
    val frame = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            bestFrame(r)
        } finally {
            try { r.release() } catch (ignored: Exception) {}
        }
    } catch (e: Exception) {
        null
    }
    val bmp = frame ?: try {
        context.contentResolver.loadThumbnail(uri, Size(MAX_THUMB_WIDTH, MAX_THUMB_WIDTH), null)
    } catch (e: Exception) {
        null
    }
    bmp?.asImageBitmap()
}