package com.dimas.videodownloader

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Alur: tempel link -> "Cari Video" (tampil cover) -> tekan "Unduh Video" per item. */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    var input by mutableStateOf("")
    var showWebsite by mutableStateOf(false)
    val items = mutableStateListOf<QueueItem>()
    var resolving by mutableStateOf(false)
        private set

    val busy: Boolean get() = resolving || items.any { it.status == ItemStatus.DOWNLOADING }

    private var resolveJob: Job? = null
    private val downloadJobs = mutableMapOf<Int, Job>()
    private val downloadMutex = Mutex()   // unduhan berjalan satu per satu
    private var nextId = 0

    init {
        java.net.CookieHandler.setDefault(java.net.CookieManager())
    }

    // ---------- Cari video ----------

    fun search() {
        val existing = items.map { it.sourceUrl }.toSet()
        val urls = parseUrlsFromInput(input).filter { it !in existing }
        if (urls.isEmpty()) return
        urls.forEach { items.add(QueueItem(id = nextId++, sourceUrl = it)) }
        input = ""
        startResolver()
    }

    private fun startResolver() {
        if (resolveJob?.isActive == true) return
        resolving = true
        resolveJob = viewModelScope.launch {
            try {
                while (true) {
                    val id = items.firstOrNull { it.status == ItemStatus.QUEUED }?.id ?: break
                    resolveItem(id)
                }
            } finally {
                resolving = false
            }
        }
    }

    fun stopResolve() {
        resolveJob?.cancel()
        items.indices.forEach { i ->
            if (items[i].status == ItemStatus.QUEUED) items[i] = items[i].copy(status = ItemStatus.FAILED, message = "Dibatalkan")
        }
    }

    private fun update(id: Int, f: (QueueItem) -> QueueItem) {
        val i = items.indexOfFirst { it.id == id }
        if (i >= 0) items[i] = f(items[i])
    }

    private fun fail(id: Int, msg: String) =
        update(id) { it.copy(status = ItemStatus.FAILED, progress = 0f, message = msg) }

    private suspend fun resolveItem(id: Int) {
        val ctx = getApplication<Application>()
        val src = items.firstOrNull { it.id == id }?.sourceUrl ?: return
        try {
            update(id) { it.copy(status = ItemStatus.RESOLVING, progress = -1f, message = "Mencari video…") }

            // Link postingan X -> ganti dengan link video di dalamnya
            if (TWEET_REGEX.containsMatchIn(src)) {
                update(id) { it.copy(message = "Membaca postingan…") }
                val links = try {
                    extractLinksFromPost(src)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    emptyList()
                }
                val existing = items.map { it.sourceUrl }.toSet()
                val fresh = links.filter { it !in existing }
                if (fresh.isEmpty()) {
                    fail(id, "Tidak menemukan link video di postingan (dihapus/privat/tanpa video).")
                    return
                }
                val idx = items.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    items.removeAt(idx)
                    items.addAll(idx, fresh.map { QueueItem(id = nextId++, sourceUrl = it) })
                }
                return
            }

            val stream = resolveAnyAdLink(ctx, src)
            if (stream == null) {
                fail(id, "Video tidak ditemukan. Pastikan VPN/WARP mati lalu coba lagi.")
                return
            }
            update(id) {
                it.copy(
                    status = ItemStatus.READY, fileName = stream.fileName, thumbnailUrl = stream.thumbnailUrl,
                    stream = stream, resolvedAt = System.currentTimeMillis(), progress = 0f, message = ""
                )
            }
            loadThumb(id, stream)
        } catch (e: CancellationException) {
            fail(id, "Dibatalkan")
            throw e
        }
    }

    /** Capture frame pertama video di latar belakang; kartu langsung tampil, cover menyusul. */
    private fun loadThumb(id: Int, stream: ExtractedStream) {
        update(id) { it.copy(thumbLoading = true) }
        viewModelScope.launch {
            val res = loadThumbnail(getApplication<Application>(), stream)
            update(id) {
                it.copy(
                    thumb = res.bitmap, thumbLoading = false, thumbNote = res.note,
                    // Stream (bertoken) sudah disentuh untuk cover: paksa link dicari ulang saat unduh
                    resolvedAt = if (res.touchedStream && stream.streamUrl.contains('?')) 0L else it.resolvedAt
                )
            }
        }
    }

    // ---------- Unduh ----------

    fun download(id: Int) {
        val item = items.firstOrNull { it.id == id } ?: return
        if (item.stream == null || item.status == ItemStatus.DOWNLOADING || item.status == ItemStatus.RESOLVING) return
        update(id) { it.copy(status = ItemStatus.DOWNLOADING, progress = -1f, message = "Menunggu antrean…") }
        downloadJobs[id] = viewModelScope.launch { downloadMutex.withLock { doDownload(id) } }
    }

    fun downloadAll() {
        items.filter { it.status == ItemStatus.READY }.forEach { download(it.id) }
    }

    fun cancel(id: Int) {
        downloadJobs[id]?.cancel()
    }

    fun retry(id: Int) {
        val item = items.firstOrNull { it.id == id } ?: return
        if (item.stream != null) {
            download(id)
        } else {
            update(id) { it.copy(status = ItemStatus.QUEUED, message = "") }
            startResolver()
        }
    }

    fun remove(id: Int) {
        val item = items.firstOrNull { it.id == id } ?: return
        if (item.status == ItemStatus.DOWNLOADING || item.status == ItemStatus.RESOLVING) return
        items.removeAll { it.id == id }
    }

    fun clearAll() {
        if (!busy) items.clear()
    }

    private suspend fun doDownload(id: Int) {
        val ctx = getApplication<Application>()
        val item = items.firstOrNull { it.id == id } ?: return
        var stream = item.stream ?: return
        try {
            // Token stream cepat kedaluwarsa: cari ulang bila link sudah lama
            if (System.currentTimeMillis() - item.resolvedAt > REFRESH_AFTER_MS) {
                update(id) { it.copy(progress = -1f, message = "Menyegarkan link…") }
                resolveAnyAdLink(ctx, item.sourceUrl)?.let { fresh ->
                    // Jangan timpa nama yang sudah bagus dengan nama cadangan (video_<angka>)
                    val keepName = !isFallbackName(stream.fileName) || isFallbackName(fresh.fileName)
                    stream = fresh.copy(
                        fileName = if (keepName) stream.fileName else fresh.fileName,
                        thumbnailUrl = fresh.thumbnailUrl ?: stream.thumbnailUrl
                    )
                    update(id) { it.copy(stream = stream, resolvedAt = System.currentTimeMillis()) }
                }
            }

            update(id) { it.copy(progress = 0f, message = "Mengunduh…") }
            val onProgress: (Float) -> Unit = { p ->
                viewModelScope.launch(Dispatchers.Main) { update(id) { it.copy(progress = p) } }
            }
            var result = downloadToGallery(ctx, stream, onProgress)

            val failure = result.exceptionOrNull()
            // Server menolak (401/403) permintaan biasa -> buka lewat browser tersembunyi
            val blocked = failure is HttpStatusException && (failure.code == 401 || failure.code == 403)
            if (failure is NeedsBrowserException || blocked) {
                update(id) { it.copy(progress = -1f, message = "Memakai browser tersembunyi…") }
                val sniffed = sniffVideoWithWebView(
                    ctx, item.sourceUrl, ignoreStreamPhp = true, ignoreMainFrame = blocked
                )
                if (sniffed != null) {
                    update(id) { it.copy(progress = 0f, message = "Mengunduh…") }
                    result = downloadToGallery(
                        ctx,
                        sniffed.copy(
                            fileName = if (sniffed.fileName.isBlank() || (isFallbackName(sniffed.fileName) && !isFallbackName(stream.fileName)))
                                stream.fileName else sniffed.fileName,
                            thumbnailUrl = sniffed.thumbnailUrl ?: stream.thumbnailUrl
                        ),
                        onProgress
                    )
                }
            }

            result.fold(
                onSuccess = { saved ->
                    update(id) {
                        it.copy(
                            status = ItemStatus.DONE, fileName = saved.name, progress = 1f,
                            message = "Tersimpan di Movies/Downloader • ${formatSize(saved.sizeBytes)}"
                        )
                    }
                    // Cover dari file hasil unduhan hanya dipakai bila sebelumnya belum ada cover,
                    // supaya gambar tidak berubah setelah diunduh.
                    if (items.firstOrNull { it.id == id }?.thumb == null) {
                        viewModelScope.launch {
                            thumbnailFromSavedFile(ctx, saved.uri)?.let { bmp ->
                                update(id) { if (it.thumb == null) it.copy(thumb = bmp, thumbNote = "") else it }
                            }
                        }
                    }
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    fail(id, e.message ?: "Gagal mengunduh")
                }
            )
        } catch (e: CancellationException) {
            update(id) { it.copy(status = ItemStatus.READY, progress = 0f, message = "Dibatalkan") }
            throw e
        } finally {
            downloadJobs.remove(id)
        }
    }

    private companion object {
        const val REFRESH_AFTER_MS = 3 * 60 * 1000L
    }
}