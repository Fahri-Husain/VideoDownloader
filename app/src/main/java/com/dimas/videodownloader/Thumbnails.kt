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

private const val MAX_THUMB_WIDTH = 720

class ThumbResult(val bitmap: ImageBitmap?, val note: String)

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
 * Cover sebelum unduh: hanya gambar poster dari halaman. Sengaja TIDAK menyentuh URL stream,
 * karena token stream bisa terpakai/rusak bila diakses berkali-kali sebelum unduhan.
 */
suspend fun loadThumbnail(stream: ExtractedStream): ThumbResult = withContext(Dispatchers.IO) {
    val poster = stream.thumbnailUrl
        ?: return@withContext ThumbResult(null, "halaman tidak menyediakan poster; cover muncul setelah diunduh")
    val bmp = runInterruptible { fetchPoster(poster, stream.referer) }
    if (bmp != null) ThumbResult(bmp.asImageBitmap(), "")
    else ThumbResult(null, "poster gagal dimuat; cover muncul setelah diunduh")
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
